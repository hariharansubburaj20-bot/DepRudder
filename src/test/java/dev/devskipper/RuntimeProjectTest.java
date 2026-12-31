package dev.devskipper;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static dev.devskipper.RuntimeProject.*;
import static dev.devskipper.RuntimeProvider.*;
import static org.junit.jupiter.api.Assertions.*;

class RuntimeProjectTest {
    @TempDir Path dir;

    private String run(int expected, String... args) {
        var cli = DevSkipper.cli();
        var text = new StringWriter();
        cli.setOut(new PrintWriter(text,true)).setErr(new PrintWriter(text,true));
        var command = new ArrayList<>(List.of("-C",dir.toString()));
        command.addAll(Arrays.asList(args));
        assertEquals(expected,cli.execute(command.toArray(String[]::new)),text.toString());
        return text.toString();
    }

    private void manifest(String services) throws IOException {
        Files.writeString(dir.resolve("deprudder.yaml"),"version: '1.0'\nproject: {name: shop}\nservices:\n"+services.indent(2));
    }

    @Test void chainLimitIncludesPreviouslyVisitedDependencies() throws Exception {
        var services = new StringBuilder("s0: {runtime: process, command: [java]}\n");
        for (int i = 1; i < 256; i++)
            services.append("s" + i + ": {runtime: process, command: [java], depends-on: [s" + (i-1) + "]}\n");
        manifest(services.toString());
        assertEquals(256, RuntimeManifest.select(dir, List.of()).plan(null).size());
        // The first dependency has already been visited when the deeper branch is reached.
        manifest(services + "top: {runtime: process, command: [java], depends-on: [s0, s255]}\n");
        assertTrue(run(1, "init").contains("chain exceeds 256"));
    }

    @Test void optionalEdgeChangesFailCheckAndOlderBaselinesStayUnknown() throws Exception {
        String stack = """
                cache: {runtime: external, health-check: {type: tcp, host: 127.0.0.1, port: 6379}}
                orders: {runtime: process, command: [java], depends-on: [cache]}
                """;
        manifest(stack);
        var path = dir.resolve("baseline.json");
        String baseline = run(0,"sync","--offline","--dry-run");
        Files.writeString(path,baseline);
        manifest(stack.replace("depends-on","optional-depends-on"));
        String[] args = {"compare","--against","baseline.json","--offline","--json","--check"};
        assertTrue(run(1,args).contains("Optional dependencies"));
        var legacy = YamlDocument.JSON.readTree(baseline);
        for (var node:legacy.get("services"))
            ((com.fasterxml.jackson.databind.node.ObjectNode)node).remove("optionalDeps");
        Files.writeString(path,legacy.toString());
        String unknown = run(0,args);
        assertTrue(unknown.contains("orders dependency types"));
        assertTrue(unknown.contains("orders missing variables"));
        var service = (com.fasterxml.jackson.databind.node.ObjectNode)legacy.at("/services/1");
        service.putArray("optionalDeps").add("invalid");
        assertThrows(Problem.class, () -> Comparison.parse(legacy.toString().getBytes()));
        service.putArray("optionalDeps").add("cache").add("cache");
        assertThrows(Problem.class, () -> Comparison.parse(legacy.toString().getBytes()));
    }

    @Test void missingSettingsAreCountedOnceWithoutNamesOrValues() throws Exception {
        String ref = "DR_TEST_MISSING_" + UUID.randomUUID().toString().replace("-","");
        manifest("""
                orders:
                  runtime: process
                  command: [java, -version]
                  environment:
                    ONE: {secret: %s}
                    TWO: 'private-value-${%s}-${%s}-${%s_EXTRA}'
                    PRESENT: {secret: PATH}
                """.formatted(ref,ref,ref,ref));
        assertTrue(run(1,"doctor","orders","--offline","--json").contains(ref));
        String init = run(0,"init","--json");
        String sync = run(0,"sync","--offline","--dry-run");
        assertFalse((init+sync).contains(ref) || (init+sync).contains("private-value"));
        assertEquals(2,YamlDocument.JSON.readTree(init).at("/project/services/orders/missing").asInt(-1));
        assertEquals(2,Comparison.parse(sync.getBytes()).services().getFirst().missing());
    }

    @Test void explicitSourcesAndProfilesKeepMetadataPrivate() throws Exception {
        manifest("""
                db: {runtime: external, health-check: {type: tcp, host: db.invalid, port: 5432}}
                web:
                  runtime: process
                  command: [java, -jar, canary.jar]
                  environment: {SECRET: canary-plaintext, HOST: example}
                  depends-on: [db]
                """);
        Files.writeString(dir.resolve("deprudder.yaml"),"""
                profiles:
                  ci:
                    services:
                      web:
                        environment: {HOST: ci}
                        startup-timeout: 12
                """,StandardOpenOption.APPEND);
        var service = RuntimeManifest.select(dir,List.of("ci")).service("web");
        assertEquals(12,service.startup());
        assertEquals(Map.of("SECRET","canary-plaintext","HOST","ci"),((Local)service.binding()).resolve());
        String init = run(0,"init","--json");
        assertFalse(init.contains("canary"));
        assertTrue(init.contains("HEALTH_CHECK"));
        String payload = run(0,"sync","--dry-run","--offline");
        assertFalse(payload.contains("canary") || payload.contains("invalid"));
        assertEquals("external",Comparison.parse(payload.getBytes()).services().getFirst().runtime());
        Files.writeString(dir.resolve("baseline.json"),payload);
        run(0,"compare","--against","baseline.json","--offline","--check");
        String report = run(1,"doctor","web","--json");
        assertTrue(report.contains("--allow-host"));
        assertEquals("web",YamlDocument.JSON.readTree(report).at("/checks/0/affected/0").asText());
        assertTrue(run(1,"up","web").contains("--trust"));
        Files.writeString(dir.resolve("compose.yaml"),"services: {different: {image: demo}}");
        assertTrue(run(0,"-f","compose.yaml","init","--json").contains("different"));
    }

    @Test void invalidBindingsFailClosedWithSourceAndNoSecret() throws Exception {
        for (String bad : List.of("command: canary","command: [java], working-directory: ../outside",
                "command: [java], environment: {X: '$"+"{DEPRUDDER_SYNC_KEY}'}",
                "command: [java], health-check: {type: http, url: 'http://user:canary@localhost/'}",
                "command: [java], health-check: {type: tcp, host: localhost, port: 65536}",
                "command: [java], startup-timeout: -1", "command: [java], unknown: true")) {
            manifest("web: {runtime: process, "+bad+"}");
            String error = run(1,"init");
            assertTrue(error.contains("deprudder.yaml / services.web"),error);
            assertFalse(error.contains("canary"));
        }
        manifest("web: {runtime: external, command: [java]}");
        assertTrue(run(1,"init").contains("Unknown service field"));
        manifest("web: {runtime: process, command: [java], optional-depends-on: [web]}");
        assertTrue(run(1,"init").contains("Circular"));
    }

    @Test void externalIsObservationOnlyAndDoesNotFollowRedirects() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/redirect",e -> {
            e.getResponseHeaders().set("Location","/ready");
            e.sendResponseHeaders(302,-1); e.close();
        });
        server.createContext("/ready",e -> { e.sendResponseHeaders(204,-1); e.close(); });
        server.start();
        try {
            String base = "api: {runtime: external, health-check: {type: http, url: 'http://127.0.0.1:"+server.getAddress().getPort();
            manifest(base+"/redirect'}}");
            assertTrue(run(0,"status").contains("unhealthy"));
            manifest(base+"/ready'}}");
            assertTrue(run(0,"status").contains("ready"));
            for (String command : List.of("up","down","restart","logs"))
                assertTrue(run(1,command,"api","--trust","--force").contains("externally managed"));
            assertTrue(run(0,"status").contains("ready"));
            manifest("rpc: {runtime: external, health-check: {type: grpc, host: 127.0.0.1, port: 443}}");
            assertTrue(run(1,"doctor").contains("--grpc-probe"));
        } finally { server.stop(0); }
    }

    @Test void discoveryIsOnlyEvidenceAndSupportsNestedAndSiblingBuilds() throws Exception {
        var module = Files.createDirectories(dir.resolve("modules/app"));
        Files.writeString(module.resolve("build.gradle.kts"),"error(\"Never run\")");
        Files.writeString(dir.resolve("run.sh"),"touch unexpected");
        Files.writeString(Files.createDirectories(dir.resolve("node_modules")).resolve("package.json"),"{}");
        var report = run(0,"init","--json");
        assertTrue(report.contains("Gradle") && report.contains("Script"));
        assertFalse(report.contains("node_modules"));
        assertFalse(Files.exists(dir.resolve("unexpected")));
        assertTrue(run(0,"discover","--root","modules","--json").contains("\"root\" : 2"));
    }

    @Test void commandProbeRequiresTrustAndChecksExitCode() throws Exception {
        manifest("web: {runtime: process, command: [java], health-check: {type: command, command: [java, -version]}}");
        var web = RuntimeManifest.select(dir,List.of()).service("web");
        assertThrows(Problem.class,() -> web.probe().check(web,new HealthProbe.Policy(false,Set.of(),null),5000));
        assertEquals("ready",web.probe().check(web,new HealthProbe.Policy(true,Set.of(),null),5000));
    }

    private static class Fake implements Managed {
        final Set<String> active = ConcurrentHashMap.newKeySet();
        final CyclicBarrier barrier = new CyclicBarrier(2);
        public Status status(Service s) { return new Status("process","running","ready",true,-1,""); }
        public void validate(Service s, boolean offline) {
            if (s.name().equals("broken")) throw new Problem("missing");
        }
        public void start(Service s, int seconds, boolean restart) {
            if (Set.of("a","b").contains(s.name()) && !active.contains(s.name())) {
                try { barrier.await(5,TimeUnit.SECONDS); }
                catch (Exception e) { throw new Problem("Independent services failed to start concurrently"); }
            }
            active.add(s.name());
        }
        public void stop(Service s) { active.remove(s.name()); }
        public void logs(Service s,int tail,boolean follow,Consumer<String> out) {}
    }

    @Test void sharedLeasesSurviveReopeningAndOptionalFailureDoesNotBlock() throws Exception {
        manifest("""
                a: &app {runtime: process, command: [java]}
                b: *app
                broken: *app
                one: {<<: *app, depends-on: [a,b], optional-depends-on: [broken]}
                two: {<<: *app, depends-on: [a]}
                """);
        var project = RuntimeManifest.select(dir,List.of());
        var provider = new Fake();
        var registry = new Registry(Map.of("process",provider),new HealthProbe.Policy(true,Set.of(),null));
        var state = new RuntimeState(dir.resolve("state"),"test");
        var output = new CopyOnWriteArrayList<String>();
        var engine = new ServiceWorkflow(project,registry,state,output::add);
        engine.up("one",10,false);
        assertTrue(output.toString().contains("degraded"));
        engine.up("two",10,false);
        engine.up("a",10,false);
        assertThrows(Problem.class,() -> engine.up("a",10,true));
        engine.down("a");
        engine.down("one");
        assertEquals(Set.of("two","a"),provider.active);
        engine.down("two");
        assertTrue(provider.active.isEmpty());
        assertTrue(Files.readString(state.home().resolve("events.log")).contains("down two"));
    }
}
