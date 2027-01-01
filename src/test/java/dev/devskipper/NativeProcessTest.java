package dev.devskipper;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.nio.file.*;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(35)
class NativeProcessTest {
    @TempDir Path tmp;

    private Path state() { return tmp.resolve("owned service"); }

    private List<String> command(String mode) throws Exception {
        var classes = Path.of(NativeTestApp.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        String exe = NativeCommand.WINDOWS ? "java.exe" : "java";
        return List.of(Path.of(System.getProperty("java.home"), "bin", exe).toString(),
                "-cp", classes.toString(), NativeTestApp.class.getName(), mode, "space $x & value");
    }

    private String logs() throws IOException {
        var lines = new ArrayList<String>();
        NativeProcess.logs(state(), 50, false, lines::add);
        return String.join("\n", lines);
    }

    private void waitForLog(String marker) throws IOException {
        for (int i = 0; i < 100; i++) {
            if (logs().contains(marker)) return;
            NativeProcess.pause();
        }
        fail("Missing fixture output " + marker + " from " + logs());
    }

    @Test void portCheckRejectsLiveListenersAndAllowsLinuxHttpRebind() throws Exception {
        int port;
        try (var listener = new java.net.ServerSocket()) {
            var loopback = java.net.InetAddress.getByName("127.0.0.1");
            listener.setReuseAddress("Linux".equals(System.getProperty("os.name")));
            listener.bind(new java.net.InetSocketAddress(loopback, 0));
            port = listener.getLocalPort();
            assertThrows(Problem.class, () -> ProcessProvider.checkPort(port));
            try (var client = new java.net.Socket(loopback, port)) {
                client.setSoTimeout(2000);
                // The server closes first, leaving the local endpoint in TIME_WAIT.
                try (var accepted = listener.accept()) { accepted.shutdownOutput(); }
                assertEquals(-1, client.getInputStream().read());
            }
        }
        if ("Linux".equals(System.getProperty("os.name"))) ProcessProvider.checkPort(port);
    }

    @Test void launchesOnceWithExactArgsAndPrivateEnvironmentAndStopsOnEof() throws Exception {
        String secret = "fake-secret[1].*";
        assertEquals("stopped", NativeProcess.status(state()).state());
        try {
            NativeProcess.start(state(), command("read"), tmp, Map.of("FIXTURE_KEY", secret));
            waitForLog("ready");
            var current = NativeProcess.status(state());
            assertEquals("running", current.state());
            NativeProcess.start(state(), command("read"), tmp, Map.of());
            assertEquals(current.pid(), NativeProcess.status(state()).pid());
            assertTrue(logs().contains("space $x & value"));
            assertTrue(logs().contains("stderr [redacted]"));
            assertTrue(logs().contains(tmp.getFileName().toString()));
            assertFalse(logs().contains("credential inherited"));
            assertFalse(logs().contains("leaky"));
            try (var files = Files.list(state())) {
                for (Path file : files.toList()) {
                    if (file.endsWith("supervisor.lock")) continue;
                    assertFalse(Files.readString(file).contains(secret));
                }
            }
            NativeProcess.stop(state(), 3, false);
            assertEquals("stopped", NativeProcess.status(state()).state());
            assertTrue(ProcessHandle.of(current.pid()).isEmpty());
            NativeProcess.stop(state(), 0, false);
        } finally {
            NativeProcess.stop(state(), 0, true);
        }
    }

    @Test void survivesLaunchingJvmAndMasksEmbeddedEnvironmentReferences() throws Exception {
        var service = command("fragment");
        var main = Path.of(NativeProcess.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var invocation = new ArrayList<>(List.of(service.getFirst(), "-cp", main + File.pathSeparator + service.get(2),
                NativeInvocation.class.getName(), state().toString(), tmp.toString()));
        invocation.addAll(service);
        var cli = new ProcessBuilder(invocation).redirectErrorStream(true);
        cli.environment().put("FIXTURE_PRIVATE", "fragment-private");
        cli.environment().put("DEPRUDDER_SYNC_KEY", "test-sync-key");
        cli.environment().put("DEVSKIPPER_BASELINE_KEY", "test-baseline-key");
        try {
            var start = cli.start();
            assertEquals(0, start.waitFor(), "The launching JVM should exit while its service remains up");
            waitForLog("ready");
            assertEquals("running", NativeProcess.status(state()).state());
            assertTrue(logs().contains("fragment [redacted]"));
            assertFalse(logs().contains("fragment-private"));
            assertFalse(logs().contains("credential inherited"));
            NativeProcess.stop(state(), 2, false);
        } finally {
            NativeProcess.stop(state(), 0, true);
        }
    }

    @Test void exitRecordSurvivesAReaderTemporarilyHoldingThePreviousState() throws Exception {
        Path dir = Files.createDirectory(state());
        var id = UUID.randomUUID();
        new NativeProcess.Run(id, 123, 456, "running", -1).save(dir);
        var exit = new NativeProcess.Run(id, 123, 456, "exited", 7);
        var options = new HashSet<OpenOption>();
        options.add(StandardOpenOption.READ);
        if (NativeCommand.WINDOWS) options.add(com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE);
        try (var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            java.util.concurrent.Future<?> write;
            try (var reader = Files.newByteChannel(dir.resolve("state"), options)) {
                var started = new java.util.concurrent.CountDownLatch(1);
                write = executor.submit(() -> {
                    started.countDown();
                    exit.save(dir);
                    return null;
                });
                assertTrue(started.await(3, java.util.concurrent.TimeUnit.SECONDS));
                Thread.sleep(150);
                assertTrue(reader.size() > 0);
            }
            write.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(exit, NativeProcess.Run.read(dir));
        }
    }

    @Test void statusPreservesExitCodeAcrossSupervisorUnlock() throws Exception {
        for (int i=0;i<3;i++) {
            NativeProcess.start(state(), command("crash"), tmp, Map.of("FIXTURE_KEY","private"));
            NativeProcess.Status last;
            do {
                Thread.sleep(5);
                last = NativeProcess.status(state());
            } while (last.state().equals("running"));
            assertEquals("exited",last.state());
            assertEquals(7,last.exitCode());
            while (NativeProcess.managed(state())) Thread.sleep(10);
        }
    }

    @Test void followsBothStreamsThroughExitAndSupportsRestart() throws Exception {
        for (int i = 0; i < 2; i++) {
            NativeProcess.start(state(), command("crash"), tmp, Map.of("FIXTURE_KEY", "private"));
            var output = new ArrayList<String>();
            NativeProcess.logs(state(), 100, true, output::add);
            assertTrue(output.contains("ready"));
            assertEquals("done", output.getLast());
            assertEquals("exited", NativeProcess.status(state()).state());
            assertEquals(7, NativeProcess.status(state()).exitCode());
        }
    }

    @Test void shutsDownObservedChildrenOnlyAfterExplicitForceWhenRequired() throws Exception {
        try {
            NativeProcess.start(state(), command("tree"), tmp, Map.of());
            waitForLog("spawned");
            long child = Long.parseLong(Files.readString(tmp.resolve("child")));
            Thread.sleep(450);
            var error = assertThrows(Problem.class, () -> NativeProcess.stop(state(), 0, false));
            assertTrue(error.getMessage().contains("timed out after 0s"));
            assertTrue(error.getMessage().contains("--force"));
            if (NativeCommand.WINDOWS) assertTrue(ProcessHandle.of(child).orElseThrow().isAlive());
            NativeProcess.stop(state(), 0, true);
            assertFalse(ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false));
            assertEquals("stopped", NativeProcess.status(state()).state());
        } finally {
            NativeProcess.stop(state(), 0, true);
        }
    }

    @Test void interruptedShutdownStillAllowsExplicitRecovery() throws Exception {
        try {
            NativeProcess.start(state(), command("slow"), tmp, Map.of());
            waitForLog("waiting");
            var request = NativeProcess.Run.read(state()).request(state());
            var result = new java.util.concurrent.FutureTask<Problem>(() ->
                    assertThrows(Problem.class, () -> NativeProcess.stop(state(), 2, false)));
            Thread client = Thread.startVirtualThread(result);
            for (int i = 0; i < 50 && !Files.exists(request); i++) NativeProcess.pause();
            assertTrue(Files.exists(request));
            client.interrupt();
            assertTrue(result.get(5, java.util.concurrent.TimeUnit.SECONDS).getMessage().contains("interrupted"));
            // Allow the existing grace period to finish before requesting a forced stop.
            for (int i = 0; i < 100 && Files.exists(request); i++) NativeProcess.pause();
            assertFalse(Files.exists(request));
            assertTrue(NativeProcess.managed(state()));
            NativeProcess.stop(state(), 0, true);
            assertEquals("stopped", NativeProcess.status(state()).state());
        } finally {
            NativeProcess.stop(state(), 0, true);
        }
    }

    @Test void supervisorReservesOwnershipBeforeAcceptingLaunchAndAbortsOnLauncherLoss() throws Exception {
        var classes = Path.of(NativeSupervisor.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        var dir = Files.createDirectory(state());
        Process supervisor = new ProcessBuilder(command("read").getFirst(), "-cp", classes.toString(),
                NativeSupervisor.class.getName(), UUID.randomUUID().toString()).start();
        try {
            try (var pipe = new DataOutputStream(supervisor.getOutputStream())) {
                pipe.writeUTF(dir.toString());
                pipe.flush();
                // The launcher has not sent any command yet. A concurrent release must fail closed.
                for (int i = 0; i < 50 && !NativeProcess.managed(dir); i++) NativeProcess.pause();
                assertTrue(NativeProcess.managed(dir));
                assertEquals("unknown", NativeProcess.status(dir).state());
                assertThrows(Problem.class, () -> NativeProcess.stop(dir, 0, true));
                // EOF between reservation and configuration simulates the launcher disappearing.
            }
            assertTrue(supervisor.waitFor(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals("stopped", NativeProcess.status(dir).state());
            assertNull(NativeProcess.Run.read(dir));
            NativeProcess.stop(dir, 0, true);
        } finally {
            if (supervisor.isAlive()) supervisor.destroyForcibly().waitFor();
        }
    }

    @Test void refusesToReleaseAfterSupervisorLossUntilOriginalApplicationCloses() throws Exception {
        var provider = new ProcessProvider(tmp, true);
        var local = new RuntimeProject.Local(command("survive"), tmp, Map.of());
        var service = new RuntimeProject.Service("orders", local, Map.of(), List.of(), null, 5, 1);
        var dir = Files.createDirectory(tmp.resolve(RuntimeState.key(service.name())));
        var classes = Path.of(NativeSupervisor.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        // Keep our own Process handle so the test can interrupt only the supervisor it created.
        Process supervisor = new ProcessBuilder(local.command().getFirst(), "-cp", classes.toString(),
                NativeSupervisor.class.getName(), UUID.randomUUID().toString()).start();
        try {
            NativeProcess.configure(supervisor, dir, NativeCommand.prepare(local.command(), tmp, Map.of()),
                    System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10));
            for (int i = 0; i < 100 && !Files.exists(tmp.resolve("started")); i++) NativeProcess.pause();
            assertTrue(Files.exists(tmp.resolve("started")));
            for (int i = 0; i < 50 && NativeProcess.Run.read(dir) == null; i++) NativeProcess.pause();
            assertEquals("running", provider.status(service).state());
            supervisor.destroyForcibly().waitFor();

            var lost = provider.status(service);
            assertEquals("unknown", lost.state());
            assertFalse(lost.managed());
            assertTrue(lost.detail().contains("supervisor"));
            assertEquals(lost.detail(), assertThrows(Problem.class, () -> provider.validate(service, false)).getMessage());
            assertEquals(lost.detail(), assertThrows(Problem.class, () -> provider.stop(service)).getMessage());
            assertEquals(lost.detail(), assertThrows(Problem.class, () -> provider.start(service, 5, false)).getMessage());
            assertEquals("unknown", provider.status(service).state());
        } finally {
            Files.writeString(tmp.resolve("close"), "ok");
            if (supervisor.isAlive()) supervisor.destroyForcibly().waitFor();
        }
        for (int i = 0; i < 100 && !"stopped".equals(provider.status(service).state()); i++) NativeProcess.pause();
        assertTrue(Files.exists(tmp.resolve("closed")));
        assertEquals("stopped", provider.status(service).state());
        provider.stop(service);
        try {
            NativeProcess.start(dir, command("read"), tmp, Map.of());
            assertTrue(provider.status(service).managed());
        } finally {
            provider.stop(service);
        }
    }

    @Test void rejectsTamperedIdentityEvenWithLiveSupervisor() throws Exception {
        NativeProcess.start(state(), command("read"), tmp, Map.of());
        var saved = NativeProcess.Run.read(state());
        try {
            waitForLog("ready");
            new NativeProcess.Run(saved.id(), saved.pid(), saved.born() + 1, "running", -1).save(state());
            assertThrows(Problem.class, () -> NativeProcess.stop(state(), 0, true));
            assertTrue(ProcessHandle.of(saved.pid()).orElseThrow().isAlive());
        } finally {
            saved.save(state());
            NativeProcess.stop(state(), 1, true);
        }
    }

    @Test void rejectsInvalidCommandsAndDoesNotAdoptAStalePid() throws Exception {
        assertThrows(Problem.class, () -> NativeProcess.validate(List.of("absent-executable-abc"), tmp));
        assertThrows(Problem.class, () -> NativeProcess.start(state(), command("read"), tmp,
                Map.of("deprudder_sync_key", "forbidden")));
        assertThrows(Problem.class, () -> NativeProcess.validate(command("read"), tmp.resolve("missing")));
        var me = ProcessHandle.current();
        Files.createDirectories(state());
        long birth = me.info().startInstant().orElseThrow().toEpochMilli();
        new NativeProcess.Run(UUID.randomUUID(), me.pid(), birth, "running", -1).save(state());
        assertEquals("unknown", NativeProcess.status(state()).state());
        assertThrows(Problem.class, () -> NativeProcess.stop(state(), 0, true));
        assertThrows(Problem.class, () -> NativeProcess.start(state(), command("read"), tmp, Map.of()));
        new NativeProcess.Run(UUID.randomUUID(), me.pid(), birth - 100, "running", -1).save(state());
        assertEquals("stopped", NativeProcess.status(state()).state());
        NativeProcess.stop(state(), 0, true);
        assertTrue(me.isAlive());
        Files.writeString(state().resolve("state"), "malformed");
        assertThrows(Problem.class, () -> NativeProcess.stop(state(), 0, true));
    }

    @Test void rotatesBoundedLogsAndRedactsPartialAndOversizeLines() throws Exception {
        var writer = new NativeLogs(tmp, List.of("foo.bar", "foo"));
        var input = ("x".repeat(7000) + "\n").repeat(360) + "x".repeat(9000)
                + "\nfoo.bar\r\nAuthorization: Bearer leaky\n\u001b[0mhello foo";
        writer.capture(new ByteArrayInputStream(input.getBytes(UTF_8)));
        var lines = new ArrayList<String>();
        NativeProcess.logs(tmp, 4, false, lines::add);
        assertEquals(List.of("[oversize line omitted]", "[redacted]", "[redacted]", "[0mhello [redacted]"), lines);
        for (var file : List.of("output.log", "output.1.log"))
            assertTrue(Files.size(tmp.resolve(file)) <= NativeLogs.LIMIT);
    }
}

final class NativeInvocation {
    public static void main(String[] args) throws Exception {
        NativeProcess.start(Path.of(args[0]), Arrays.asList(args).subList(2, args.length), Path.of(args[1]),
                Map.of("FIXTURE_KEY", "prefix=" + System.getenv("FIXTURE_PRIVATE")),
                Map.of("FIXTURE_KEY", "prefix=${FIXTURE_PRIVATE}"));
    }
}

/** Uses the test JVM's own java binary. No installed runtimes, shell or network are required. */
final class NativeTestApp {
    public static void main(String[] args) throws Exception {
        if (args[0].equals("survive")) {
            Files.writeString(Path.of("started"), "ok");
            for (int i = 0; i < 400 && !Files.exists(Path.of("close")); i++) Thread.sleep(50);
            Files.writeString(Path.of("closed"), "ok");
            return;
        }
        if (args[0].equals("hang")) { Thread.sleep(30_000); return; }
        if (args[0].equals("slow")) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try { Thread.sleep(12_000); }
                catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            }));
            System.out.println("waiting");
            Thread.sleep(30_000);
            return;
        }
        System.out.println(args[1]);
        System.out.println(Path.of("").toAbsolutePath().getFileName());
        System.err.println("stderr " + System.getenv("FIXTURE_KEY"));
        System.out.println("password=leaky");
        if (System.getenv("DEPRUDDER_SYNC_KEY") != null || System.getenv("DEVSKIPPER_BASELINE_KEY") != null)
            System.out.println("credential inherited");
        if (args[0].equals("fragment")) System.out.println("fragment " + System.getenv("FIXTURE_KEY").substring(7));
        System.out.println("ready");
        if (args[0].equals("crash")) {
            Thread.sleep(250);
            System.out.print("done");
            System.exit(7);
        }
        if (args[0].equals("tree")) {
            var child = new ProcessBuilder(ProcessHandle.current().info().command().orElseThrow(),
                    "-cp", System.getProperty("java.class.path"), NativeTestApp.class.getName(), "hang").start();
            Files.writeString(Path.of("child"), String.valueOf(child.pid()));
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try { Thread.sleep(4000); }
                catch (InterruptedException ignored) { }
            }));
            System.out.println("spawned");
            Thread.sleep(30_000);
        }
        System.in.read();
    }
}
