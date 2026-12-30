package dev.devskipper;

import java.io.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

import static java.util.concurrent.TimeUnit.SECONDS;

/** Separate JVM, no listening port. The caller supplies a fresh generation and a private state directory. */
final class NativeSupervisor {
    private final Process root;
    private final Map<ProcessHandle,Instant> children = new LinkedHashMap<>();

    private NativeSupervisor(Process root) { this.root = root; }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of("").toAbsolutePath();
        UUID id = UUID.fromString(args[0]);
        NativeCommand command = NativeCommand.receive(System.in);
        try (var channel = NativeProcess.lockChannel(dir); var lock = channel.tryLock()) {
            if (lock == null || Files.exists(dir.resolve(id + ".stop"))) return;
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
        long born = root.info().startInstant().map(Instant::toEpochMilli).orElse(0L);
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
        children.keySet().removeIf(child -> !child.isAlive());
        if (root.isAlive()) root.descendants().forEach(this::remember);
        else for (var child : List.copyOf(children.keySet())) child.descendants().forEach(this::remember);
        return root.isAlive() || !children.isEmpty();
    }

    private void remember(ProcessHandle child) {
        if (!children.containsKey(child)) child.info().startInstant().ifPresent(birth -> children.put(child, birth));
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
            if (child.isAlive() && child.info().startInstant().filter(entry.getValue()::equals).isPresent())
                signal(child, force);
        }
        if (root.isAlive()) signal(root.toHandle(), force);
    }

    private static void signal(ProcessHandle process, boolean force) {
        if (force) process.destroyForcibly();
        else if (process.supportsNormalTermination()) process.destroy();
    }
}
