package dev.devskipper;

import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static java.util.concurrent.TimeUnit.SECONDS;

/** Separate JVM, no listening port. The caller supplies a fresh generation and a private state directory. */
final class NativeSupervisor {
    static final int RESERVED = 1;
    private final Process root;
    private final Instant rootBirth;
    private final Map<ProcessHandle,Instant> children = new LinkedHashMap<>();

    private NativeSupervisor(Process root) {
        this.root = root;
        this.rootBirth = root.info().startInstant().orElse(null);
    }

    public static void main(String[] args) throws Exception {
        var input = new DataInputStream(System.in);
        Path dir = Path.of(input.readUTF());
        UUID id = UUID.fromString(args[0]);
        try (var channel = NativeProcess.lockChannel(dir); var lock = channel.tryLock()) {
            if (lock == null || Files.exists(dir.resolve(id + ".stop"))) return;
            System.out.write(RESERVED);
            System.out.flush();
            NativeCommand command;
            try { command = NativeCommand.receive(input); }
            catch (EOFException launcherGone) { return; }
            var output = new NativeLogs(dir, command.masks());
            var tree = new NativeSupervisor(command.launch());
            try {
                tree.watch(dir, id, output);
            } finally {
                if (tree.alive()) tree.shutdown(0, false);
            }
        }
    }

    private void watch(Path dir, UUID id, NativeLogs output) throws IOException, InterruptedException {
        var capture = Thread.ofPlatform().daemon().name("native-output").start(() -> output.capture(root.getInputStream()));
        long born = rootBirth == null ? 0L : rootBirth.toEpochMilli();
        var run = new NativeProcess.Run(id, root.pid(), born, "running", -1);
        Path request = run.request(dir);
        run.save(dir);
        boolean stopping = false;
        boolean rootExited = false;
        long firstSecond = System.nanoTime() + SECONDS.toNanos(1);
        // On Windows descendants() snapshots the machine process table. Keep checking
        // stop requests frequently, but back off tree scans after initial startup.
        long nextScan = firstSecond;
        while (true) {
            long now = System.nanoTime();
            if (!root.isAlive() || now < firstSecond || now >= nextScan) {
                if (!alive()) break;
                if (now >= firstSecond) nextScan = now + SECONDS.toNanos(2);
            }
            if (!rootExited && !root.isAlive()) {
                rootExited = true;
                new NativeProcess.Run(id, root.pid(), born, "exited", root.exitValue()).save(dir);
            }
            if (Files.isRegularFile(request, LinkOption.NOFOLLOW_LINKS) && Files.size(request) <= 32) {
                String[] parts = Files.readString(request).split(" ");
                if (parts.length == 2 && parts[0].matches("[0-9]{1,9}") && owns(dir, run)) {
                    stopping = true;
                    shutdown(Integer.parseInt(parts[0]), "true".equals(parts[1]));
                }
                if (alive()) Files.deleteIfExists(request);
            }
            Thread.sleep(System.nanoTime() < firstSecond ? 80 : 250);
        }
        capture.join(1500);
        new NativeProcess.Run(id, root.pid(), born, stopping ? "stopped" : "exited", root.waitFor()).save(dir);
    }

    private boolean owns(Path dir, NativeProcess.Run expected) {
        try {
            var saved = NativeProcess.Run.read(dir);
            return saved != null && saved.id().equals(expected.id()) && saved.pid() == root.pid()
                    && saved.born() == expected.born();
        } catch (IOException | Problem e) {
            return false;
        }
    }

    /** Remember observed descendants across reparenting. Never look up a process by an on-disk PID. */
    private boolean alive() {
        children.entrySet().removeIf(entry -> !sameProcess(entry.getKey(), entry.getValue()));
        if (root.isAlive() && rootBirth != null) observeChildren(root.toHandle(), rootBirth);
        for (var entry : List.copyOf(children.entrySet())) observeChildren(entry.getKey(), entry.getValue());
        return root.isAlive() || !children.isEmpty();
    }

    private static boolean sameProcess(ProcessHandle handle, Instant birth) {
        return handle.isAlive() && handle.info().startInstant().filter(birth::equals).isPresent();
    }

    private void observeChildren(ProcessHandle parent, Instant parentBirth) {
        // A Windows parent PID can outlive the original parent in a process table entry.
        // Check each generation before following it, including after reparenting.
        parent.children().forEach(child -> {
            if (children.containsKey(child) || !sameProcess(parent, parentBirth)) return;
            child.info().startInstant().filter(birth -> !birth.isBefore(parentBirth))
                    .ifPresent(birth -> children.put(child, birth));
        });
    }

    private void shutdown(int timeout, boolean force) throws IOException {
        alive(); // Capture children before closing the parent's stdin.
        root.getOutputStream().close(); // Cooperative EOF for Windows and stdin-aware tools.
        signal(false);
        long end = System.nanoTime() + SECONDS.toNanos(timeout);
        while (alive() && System.nanoTime() < end) NativeProcess.pause();
        if (force && alive()) {
            end = System.nanoTime() + SECONDS.toNanos(2);
            do {
                signal(true);
                NativeProcess.pause();
            } while (alive() && System.nanoTime() < end);
        }
    }

    private void signal(boolean force) {
        for (var entry : children.entrySet()) {
            var child = entry.getKey();
            if (sameProcess(child, entry.getValue())) signal(child, force);
        }
        if (root.isAlive()) signal(root.toHandle(), force);
    }

    private static void signal(ProcessHandle process, boolean force) {
        if (force) process.destroyForcibly();
        else if (process.supportsNormalTermination()) process.destroy();
    }
}
