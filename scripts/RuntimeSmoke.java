import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.util.concurrent.TimeUnit;
import javax.tools.ToolProvider;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Black-box acceptance test. The CLI and each service run in separate OS processes. */
public class RuntimeSmoke {
    private static final Path FIXTURES = Path.of("scripts/fixtures").toAbsolutePath();
    private static final String CANARY = "synthetic-secret-" + UUID.randomUUID();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final boolean WINDOWS = java.io.File.separatorChar == '\\';
    private static final String JAVA = Path.of(System.getProperty("java.home"), "bin", WINDOWS ? "java.exe" : "java").toString();
    private final String id = "smoke" + UUID.randomUUID().toString().substring(0, 12);
    private final Path work, project, home, config;
    private final List<String> launcher;
    private final boolean hybrid;

    private RuntimeSmoke(String[] args) throws Exception {
        if (args.length < 1 || args.length > 2 || (args.length == 2 && !"--hybrid".equals(args[1])))
            throw new IllegalArgumentException("Specify a CLI JAR or installed launcher and optional --hybrid");
        String cli = Path.of(args[0]).toRealPath().toString();
        launcher = cli.endsWith(".jar") ? List.of(JAVA, "-jar", cli) : List.of(cli);
        hybrid = args.length == 2;
        work = Files.createTempDirectory(Files.createDirectories(Path.of("tmp").toAbsolutePath()), "runtime-").toRealPath();
        project = Files.createDirectory(work.resolve("project with spaces"));
        home = Files.createDirectory(work.resolve("home"));
        config = project.resolve("deprudder.yaml");
        System.out.println("Testing " + cli + " in " + work + " hybrid=" + hybrid);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private ProcessBuilder launcher(String... args) {
        var command = new ArrayList<>(launcher);
        command.addAll(List.of("-C", project.toString()));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(project.toFile());
        var env = builder.environment();
        env.put("JAVA_TOOL_OPTIONS", "-Duser.home=\"" + home + "\"");
        env.put("DEPRUDDER_SYNC_KEY", CANARY);
        env.put("UNRELATED_CREDENTIAL", CANARY);
        env.put("SMOKE_APP_SECRET", CANARY);
        if (!hybrid) {
            String tools = WINDOWS ? System.getenv("SystemRoot") + "\\System32" : "/usr/bin:/bin";
            env.put("PATH", Path.of(JAVA).getParent() + java.io.File.pathSeparator + tools);
            env.put("DOCKER_HOST", "tcp://127.0.0.1:1");
        }
        return builder;
    }

    private String cli(boolean success, String... args) throws Exception {
        return invoke(launcher(args), success, String.join(" ", args));
    }

    private String docker(String... args) throws Exception {
        var command = new ArrayList<>(List.of("docker"));
        command.addAll(List.of(args));
        return invoke(new ProcessBuilder(command).directory(project.toFile()), true, "docker " + args[0]);
    }

    private String invoke(ProcessBuilder builder, boolean success, String label) throws Exception {
        Path stdout = work.resolve("output"), stderr = work.resolve("error");
        long start = System.nanoTime();
        Process child = builder.redirectOutput(stdout.toFile()).redirectError(stderr.toFile()).start();
        if (!child.waitFor(hybrid ? 180 : 40, TimeUnit.SECONDS)) {
            child.destroyForcibly();
            throw new AssertionError("Timed out " + label);
        }
        System.out.printf("%5d ms  exit=%d  %s%n", (System.nanoTime() - start) / 1_000_000, child.exitValue(), label);
        String out = Files.readString(stdout), err = Files.readString(stderr);
        check(!out.contains(CANARY) && !err.contains(CANARY), "Unmasked synthetic secret in " + label);
        check((child.exitValue() == 0) == success, "Unexpected exit for " + label + "\n" + out + "\n" + err);
        return success ? out.trim() : out + err;
    }

    private JsonNode json(String... args) throws Exception {
        String text = cli(true, args);
        JsonNode node = JSON.readTree(text);
        check(node != null && node.isContainerNode(), "Expected JSON output");
        return node;
    }

    private void packageApps() throws Exception {
        Path dir = Files.createDirectory(project.resolve("native apps"));
        int result = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", dir.toString(),
                FIXTURES.resolve("SmokeApp.java").toString());
        check(result == 0, "Failed to compile fixture");
        var manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Main-Class", "SmokeApp");
        for (String app : List.of("app", "web")) {
            try (var jar = new JarOutputStream(Files.newOutputStream(dir.resolve(app + ".jar")), manifest)) {
                jar.putNextEntry(new JarEntry("SmokeApp.class"));
                Files.copy(dir.resolve("SmokeApp.class"), jar);
            }
        }
    }

    private static ServerSocket listen() throws Exception {
        return new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
    }

    private static boolean reachable(int port) {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 1000);
            return true;
        } catch (java.io.IOException ignored) { return false; }
    }

    private static String process(String role, int port, String dependencies, String arguments) {
        return """
                  %s:
                    runtime: process
                    command: [java, -jar, %s.jar, %s, '%d', %s]
                    working-directory: native apps
                    depends-on: [%s]
                    ports: [%d]
                    startup-timeout: 12
                    health-check: {type: http, url: 'http://127.0.0.1:%d/health'}
                """.formatted(role, role, role, port, arguments, dependencies, port, port);
    }

    private void exercise(int database) throws Exception {
        int app, web, broker;
        try (var a = listen(); var w = listen(); var k = listen()) {
            app = a.getLocalPort();
            web = w.getLocalPort();
            broker = k.getLocalPort();
        }
        packageApps();
        cli(true, "--version");
        if (!hybrid) {
            check(json("init", "--json").toString().contains("app.jar"), "Init missed a JAR");
            check(json("discover", "--json").toString().contains("app.jar"), "JAR discovery failed");
        }
        String manifest = """
                version: '1.0'
                project: {name: %s}
                services:
                  db:
                    runtime: external
                    startup-timeout: 2
                    health-check: {type: tcp, host: 127.0.0.1, port: %d}
                """.formatted(id, database);
        if (hybrid) {
            String kafka = Files.readString(FIXTURES.resolve("kafka.yaml"))
                    .replace("smokeproject", id).replace("brokerport", "" + broker);
            Files.writeString(project.resolve("compose.yaml"), kafka);
            manifest += """
                      kafka:
                        runtime: docker-compose
                        compose-file: ./compose.yaml
                        service: kafka
                        startup-timeout: 120
                    """;
        }
        manifest += process("app", app, hybrid ? "db, kafka" : "db",
                "'" + database + "'" + (hybrid ? ", '" + broker + "'" : ""))
                + "    environment: {APP_SECRET: {secret: SMOKE_APP_SECRET}}\n"
                + process("web", web, "app", "'" + app + "'");
        Files.writeString(config, manifest);
        json("init", "--json");
        JsonNode plan = json("plan", "web", "--json").path("order");
        check(plan.get(0).asText().equals("db") && plan.get(plan.size() - 1).asText().equals("web"),
                "Incorrect dependency order " + plan);
        json("doctor", "web", "--json");
        check(cli(false, "up", "web").contains("--trust"), "Untrusted startup allowed");
        check(cli(false, "up", "db", "--trust").contains("externally managed"), "Expected unmanaged service");
        check(cli(false, "down", "db", "--trust").contains("externally managed"), "External stop allowed");
        check(!reachable(app) && !reachable(web), "Read-only commands launched a service");
        try {
            cli(true, "up", "web", "--trust");
            JsonNode status = json("status", "--json");
            for (String role : List.of("app", "web")) {
                JsonNode service = status.path(role);
                check(service.path("managed").asBoolean() && "ready".equals(service.path("health").asText()),
                        "Expected managed, ready " + role + " in " + status);
            }
            check("reachable".equals(status.path("db").path("health").asText()) &&
                    status.path("db").path("managed").isBoolean() && !status.path("db").path("managed").asBoolean(),
                    "External endpoint not identified " + status);
            if (hybrid) check(status.path("kafka").path("managed").asBoolean() && reachable(broker),
                    "Kafka is unavailable " + status);
            try (var in = URI.create("http://127.0.0.1:" + web + "/").toURL().openStream()) {
                check(new String(in.readAllBytes(), UTF_8).equals("<h1>backend ready</h1>"), "Frontend failed");
            }
            String logs = cli(true, "logs", "app", "--tail", "5");
            check(logs.contains("Ready app") && logs.contains("[redacted]"), "Missing logs or redaction " + logs);
            String before = cli(true, "logs", "web", "--tail", "1");
            cli(true, "restart", "web", "--trust");
            String after = cli(true, "logs", "web", "--tail", "1");
            check(before.contains("Ready web") && after.contains("Ready web") && !before.equals(after), "Restart failed");
        } finally {
            cli(true, "down", "web", "--trust");
        }
        check(!reachable(app) && !reachable(web) && (!hybrid || !reachable(broker)), "Owned ports still listening");
        check(reachable(database), "External endpoint was stopped");
        check(Files.isDirectory(home.resolve(".deprudder")), "State must stay in isolated user home");
        try (var paths = Files.walk(home)) {
            for (Path p : paths.filter(Files::isRegularFile).toList())
                check(!new String(Files.readAllBytes(p), UTF_8).contains(CANARY), "Secret persisted in " + p);
        }
        if (!hybrid) {
            interruptSharedStartup(manifest, app, web, database, broker);
            failures(manifest, app, database, broker);
        }
    }

    private void interruptSharedStartup(String manifest, int app, int web, int database, int free) throws Exception {
        // Delay only web readiness. Its process must be running before interrupting the launcher.
        Files.writeString(config, manifest.replace("startup-timeout: 12", "startup-timeout: 90")
                .replace(":" + web + "/health", ":" + free + "/health"));
        try {
            cli(true, "up", "app", "--trust");
            String before = cli(true, "logs", "app", "--tail", "1");
            check(before.contains("Ready app"), "No original service identity");
            Path launchLog = work.resolve("interrupted-up.log");
            Process start = launcher("up", "web", "--trust").redirectErrorStream(true)
                    .redirectOutput(launchLog.toFile()).start();
            try {
                long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
                while (start.isAlive() && !reachable(web) && System.nanoTime() < end) Thread.sleep(100);
                if (!reachable(web) || !start.isAlive()) {
                    String output = Files.readString(launchLog);
                    check(!output.contains(CANARY), "Unexpected secret in startup log");
                    throw new AssertionError("Expected a partially started web service. " + output);
                }
                check(cli(false, "down", "web", "--trust").contains("Another DepRudder command"),
                        "Concurrent release did not respect the project lock");
                check(start.isAlive(), "Expected launcher to still be waiting");
            } finally {
                start.destroyForcibly();
                check(start.waitFor(10, TimeUnit.SECONDS), "Launcher failed to exit");
                cli(true, "down", "web", "--trust");
            }
            check(!reachable(web) && reachable(app), "Failed to release only the interrupted workflow");
            check(before.equals(cli(true, "logs", "app", "--tail", "1")), "Shared process was replaced");
        } finally {
            cli(true, "down", "app", "--trust");
        }
        check(!reachable(app) && reachable(database), "Final release affected the wrong services");
        System.out.println("Interrupted startup and shared dependency recovery passed.");
    }

    private void failures(String original, int app, int database, int free) throws Exception {
        for (String broken : List.of(
                original.replace("[java,", "[missing-deprudder-executable,"),
                original.replace("native apps", "missing directory"),
                original.replace("SMOKE_APP_SECRET", "MISSING_SMOKE_VALUE"),
                original.replace("ports: [" + app + "]", "ports: [" + database + "]"),
                original.replace("port: " + database, "port: " + free),
                original.replace("host: 127.0.0.1", "host: blocked.invalid"),
                original.replace("depends-on: [db]", "depends-on: [web]"))) {
            Files.writeString(config, broken);
            cli(false, "up", "app", "--trust");
            check(!reachable(app) && reachable(database), "Unsafe startup on invalid input");
        }
        for (String partial : List.of(
                original.replace("app.jar, app,", "app.jar, crash,"),
                original.replace("startup-timeout: 12", "startup-timeout: 2")
                        .replace(":" + app + "/health", ":" + free + "/health"))) {
            Files.writeString(config, partial);
            try {
                String failure = cli(false, "up", "app", "--trust");
                check(failure.contains("exit 17") || failure.contains("timed out"), "Unexpected failure " + failure);
            } finally { cli(true, "down", "app", "--trust"); }
            check(!reachable(app), "Leaked a partially started service");
        }
        // A declared but unrelated Compose service must not affect native commands.
        Files.writeString(project.resolve("compose.yaml"), "services: {cache: {image: redis:7.4-alpine}}\n");
        Files.writeString(config, original + """
                  cache: {runtime: docker-compose, compose-file: compose.yaml, service: cache}
                """);
        json("doctor", "app", "--json");
        cli(false, "doctor", "cache", "--json");
        String large = "version: '1.0'\nproject: {name: large}\nservices:\n";
        var graph = new StringBuilder(large);
        for (int i = 0; i < 512; i++)
            graph.append("  n").append(i).append(": {runtime: process, command: [java, -version], depends-on: [")
                    .append(i == 0 ? "" : "n" + (i - 1) / 2).append("]}\n");
        Files.writeString(config, graph);
        check(json("init", "--json").path("order").size() == 512, "Incomplete 512-service plan");
        check(json("status", "--json").size() == 512, "Incomplete 512-service status");
        Files.writeString(config, graph.append("  excess: {runtime: process, command: [java]}\n"));
        check(cli(false, "init", "--json").contains("1 to 512"), "Accepted more than 512 services");
    }

    private void run() throws Exception {
        if (hybrid) {
            String db = docker("run", "--rm", "-d", "--publish", "127.0.0.1::5432", "-e",
                    "POSTGRES_PASSWORD=" + UUID.randomUUID(),
                    "postgres@sha256:721873c34ceb9f8d8fc265984940dc982404c105f19ad51be9fdc5970a6080ea");
            try {
                String mapping = docker("port", db, "5432/tcp");
                exercise(Integer.parseInt(mapping.substring(mapping.lastIndexOf(':') + 1)));
                docker("exec", db, "pg_isready", "-U", "postgres");
            } finally {
                try {
                    if (Files.exists(project.resolve("compose.yaml")))
                        docker("compose", "-p", id, "-f", "compose.yaml", "down", "--volumes");
                } finally { docker("stop", db); }
            }
        } else {
            try (var db = listen()) {
                Thread.startVirtualThread(() -> {
                    while (!db.isClosed()) {
                        try { db.accept().close(); } catch (java.io.IOException closed) { return; }
                    }
                });
                exercise(db.getLocalPort());
            }
        }
        System.out.println("Runtime acceptance passed.");
    }

    public static void main(String[] args) throws Exception {
        new RuntimeSmoke(args).run();
    }
}
