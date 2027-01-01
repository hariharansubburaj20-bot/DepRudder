package dev.devskipper;

import java.io.*;
import java.net.URISyntaxException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.*;
import java.util.function.Consumer;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;
import static java.util.concurrent.TimeUnit.SECONDS;

/** Each foreground service has one lock-holding supervisor. CLI calls never signal a stored PID. */
final class NativeProcess {
    record Status(String state, long pid, long exitCode, boolean managed) {
        String detail() {
            if (!state.equals("unknown")) return "";
            if (managed) return "The supervisor has not confirmed startup. Recheck status before retrying.";
            return "Lost contact with the supervisor. Check ownership using OS tools. " +
                    "If the original application is still running, close it through its own controls and recheck status. " +
                    "Even --force requires a live supervisor.";
        }

        void requireKnown() {
            if (state.equals("unknown")) throw new Problem(detail());
        }
    }
    private static final Status ABSENT = new Status("stopped", 0, -1, false);
    private static final String LOCK = "supervisor.lock";

    record Run(UUID id, long pid, long born, String state, long code) {
        Path request(Path dir) { return dir.resolve(id + ".stop"); }

        void save(Path dir) throws IOException {
            write(dir.resolve("state"), id + " " + pid + " " + born + " " + state + " " + code);
        }

        static Run read(Path dir) throws IOException {
            if (Files.exists(dir, NOFOLLOW_LINKS) && !Files.isDirectory(dir, NOFOLLOW_LINKS)) throw unsafe();
            Path file = dir.resolve("state");
            if (Files.notExists(file, NOFOLLOW_LINKS)) return null;
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 256) throw unsafe();
            try {
                var fields = Files.readString(file).split(" ");
                if (fields.length != 5 || !Set.of("running", "stopped", "exited").contains(fields[3]))
                    throw unsafe();
                long pid = Long.parseLong(fields[1]);
                if (pid <= 0) throw unsafe();
                return new Run(UUID.fromString(fields[0]), pid, Long.parseLong(fields[2]),
                        fields[3], Long.parseLong(fields[4]));
            } catch (IllegalArgumentException e) {
                throw unsafe();
            }
        }
    }

    static void validate(List<String> command, Path cwd) throws IOException {
        NativeCommand.prepare(command, cwd, Map.of());
    }

    static void start(Path dir, List<String> command, Path cwd, Map<String,String> environment) throws IOException {
        start(dir, command, cwd, environment, Map.of());
    }

    static void start(Path dir, List<String> command, Path cwd, Map<String,String> environment,
                      Map<String,String> templates) throws IOException {
        var spec = NativeCommand.prepare(command, cwd, environment).withReferences(templates);
        if (NativeCommand.WINDOWS) Files.createDirectories(dir);
        else Files.createDirectories(dir, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        if (!Files.isDirectory(dir, NOFOLLOW_LINKS)) throw unsafe();
        if (!NativeCommand.WINDOWS) Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwx------"));
        var before = status(dir);
        if (before.state.equals("running")) return;
        before.requireKnown();
        if (before.managed || managed(dir)) throw unsafe();

        var id = UUID.randomUUID();
        var java = Path.of(System.getProperty("java.home"), "bin", NativeCommand.WINDOWS ? "java.exe" : "java");
        var builder = new ProcessBuilder(java.toString(), "-Xms8m", "-Xmx48m", "-XX:+UseSerialGC",
                "-cp", classPath(), NativeSupervisor.class.getName(), id.toString())
                // Windows holds the JVM's working directory open past release of the service lock.
                .directory(java.getParent().toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        NativeCommand.restrict(builder, spec.cwd());
        Process worker;
        long end = System.nanoTime() + SECONDS.toNanos(12);
        try {
            worker = builder.start();
            configure(worker, dir, spec, end);
        } catch (IOException e) {
            throw new Problem("Could not launch the native supervisor. Check the Java runtime and command size.");
        }

        while (System.nanoTime() < end) {
            boolean alive = worker.isAlive();
            Run run = Run.read(dir);
            if (run != null && run.id.equals(id)) return;
            if (!alive) throw new Problem("Native startup failed. Check executable permissions and local state access.");
            pause();
        }
        // The supervisor checks this run-specific request before launching and throughout execution.
        write(dir.resolve(id + ".stop"), "1 false");
        throw new Problem("Native startup timed out. A stop was requested. Inspect status before retrying.");
    }

    static void configure(Process worker, Path dir, NativeCommand spec, long deadline) throws IOException {
        // A killed launcher releases its workflow lock. Do not send a runnable command until the
        // supervisor owns the service lock, otherwise down could release the lease before startup.
        try (var in = worker.getInputStream(); var out = new DataOutputStream(worker.getOutputStream())) {
            out.writeUTF(dir.toAbsolutePath().toString());
            out.flush();
            while (in.available() == 0) {
                if (!worker.isAlive()) throw new Problem("Native supervisor could not reserve ownership. Check status.");
                if (System.nanoTime() >= deadline) throw new Problem("Native supervisor startup timed out. Check status.");
                pause();
            }
            if (in.read() != NativeSupervisor.RESERVED) throw unsafe();
            spec.send(out);
        }
    }

    private static String classPath() {
        try {
            String path = Path.of(NativeSupervisor.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
            if (path.contains(File.pathSeparator)) throw new Problem("Move the CLI out of a classpath separator path.");
            return path;
        } catch (URISyntaxException e) {
            throw new Problem("Cannot locate the native supervisor.");
        }
    }

    static Status status(Path dir) throws IOException {
        // The supervisor commits the exit code before releasing its lock. Read in
        // this order so a fast exit cannot look like a stale PID with no result.
        boolean supervised = managed(dir);
        Run run = Run.read(dir);
        if (run == null) return supervised ? new Status("unknown", 0, -1, true) : ABSENT;
        if (run.state.equals("running") && !supervised) {
            var current = ProcessHandle.of(run.pid);
            if (current.isEmpty()) return ABSENT;
            long birth = current.get().info().startInstant().map(Instant::toEpochMilli).orElse(0L);
            if (birth > 0 && run.born > 0 && birth != run.born) return ABSENT;
            return new Status("unknown", run.pid, -1, false);
        }
        return new Status(run.state, run.pid, run.code, supervised);
    }

    static void stop(Path dir, int timeoutSeconds, boolean force) throws IOException {
        Run run = Run.read(dir);
        // A second, independent lock check could mistake supervisor loss for successful shutdown.
        var current = status(dir);
        current.requireKnown();
        if (!current.managed) return;
        if (run == null) throw unsafe();
        Path request = run.request(dir);
        write(request, Math.max(0, timeoutSeconds) + " " + force);
        long end = System.nanoTime() + SECONDS.toNanos(Math.max(0L, timeoutSeconds) + 5L);
        while (System.nanoTime() < end) {
            if (!managed(dir)) {
                Files.deleteIfExists(request);
                status(dir).requireKnown();
                return;
            }
            if (Files.notExists(request)) break;
            pause();
        }
        throw new Problem(force ? "Native shutdown could not be confirmed. Check status and permissions."
                : "Native shutdown timed out after " + timeoutSeconds +
                "s. The service or a child is still running. Review it before retrying with --force.");
    }

    static void logs(Path dir, int tail, boolean follow, Consumer<String> output) throws IOException {
        if (Files.exists(dir, NOFOLLOW_LINKS) && !Files.isDirectory(dir, NOFOLLOW_LINKS)) throw unsafe();
        NativeLogs.show(dir, tail, follow, output);
    }

    static FileChannel lockChannel(Path dir) throws IOException {
        return FileChannel.open(dir.resolve(LOCK), CREATE, WRITE, NOFOLLOW_LINKS);
    }

    static boolean managed(Path dir) throws IOException {
        if (Files.notExists(dir.resolve(LOCK), NOFOLLOW_LINKS)) return false;
        try (var channel = lockChannel(dir); var lock = channel.tryLock()) {
            return lock == null;
        } catch (java.nio.channels.OverlappingFileLockException e) {
            return true;
        }
    }

    private static void write(Path target, String text) throws IOException {
        Path tmp = Files.createTempFile(target.getParent(), "update", ".tmp");
        try {
            Files.writeString(tmp, text, WRITE, NOFOLLOW_LINKS);
            // On Windows a reader can briefly deny replacement while we commit the exit code.
            // Retain the lock and the complete previous record until the atomic move succeeds.
            for (int attempt = 0; ; attempt++) {
                try {
                    Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    break;
                } catch (AccessDeniedException blocked) {
                    if (!NativeCommand.WINDOWS || attempt >= 12 || !Files.isRegularFile(target, NOFOLLOW_LINKS))
                        throw blocked;
                    pause();
                }
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static Problem unsafe() {
        return new Problem("Native ownership is uncertain. Check the process and private state before retrying.");
    }

    static void pause() {
        try { Thread.sleep(80); }
        catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Problem("Native operation interrupted. Check service status.");
        }
    }
}
