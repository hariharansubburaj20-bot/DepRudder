package dev.devskipper;

import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CloudSyncTest {
    @TempDir Path dir;

    @Test void onlySelectedFieldsLeaveTheProject() throws Exception {
        var p = Files.writeString(dir.resolve("compose.yaml"), """
            services:
              db:
                image: private.example/secret-name/postgres:16.3-alpine
                container_name: secret-container
                ports: ["127.0.0.1:15432:5432"]
                environment: {TOKEN: secret-value}
                healthcheck: {test: ["CMD", "secret-command"]}
              api:
                image: nginx
                depends_on: [db]
                environment: [MISSING_KEY]
            """);
        var model = ComposeReader.offline(new ProjectFile(p),"demo",Map.of());
        var state = new Engine.Instance("private-id","running","healthy","start",0);
        var capture = CloudSync.metadata(model,Map.of("db",state));
        var node = capture.services().getFirst();
        assertEquals("PostgreSQL",node.kind());
        assertEquals("16.3",node.version());
        assertEquals("healthy",node.state());
        assertEquals(List.of("15432:5432"),node.ports());
        assertTrue(node.check());
        assertEquals(List.of("db"),capture.services().getLast().deps());
        assertEquals(1,capture.services().getLast().missing());
        var json=YamlDocument.JSON.writeValueAsString(capture);
        for(String value : List.of("private","secret","TOKEN","MISSING_KEY","127.0.0.1","compose.yaml"))
            assertFalse(json.contains(value),value);
    }

    @Test void onlySendToAnExplicitOriginWithoutCredentials() {
        for (String url : List.of("http://example.org","https://x:y@host","http://localhost.evil.test",
                "https://example.org/upload","https://example.org?key=secret","ftp://127.0.0.1","not a URL"))
            assertThrows(Problem.class,()->CloudSync.endpoint(url));
        assertEquals("https://example.org/api/ingest",CloudSync.endpoint("https://example.org/").toString());
    }

    @Test void runtimeSyncChecksCompatibilityBeforeSendingCredentialsOrMetadata() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var requests=new java.util.concurrent.CopyOnWriteArrayList<String>();
        server.createContext("/",exchange->{
            requests.add(exchange.getRequestMethod()+" "+exchange.getRequestURI()+" "+
                    exchange.getRequestHeaders().containsKey("Authorization")+" "+exchange.getRequestBody().readAllBytes().length);
            exchange.sendResponseHeaders(404,-1);
            exchange.close();
        });
        server.start();
        try (var client=java.net.http.HttpClient.newHttpClient()) {
            var endpoint=CloudSync.endpoint("http://127.0.0.1:"+server.getAddress().getPort());
            var node=new CloudSync.Node("app","Application","",List.of(),List.of(),false,"unknown",0,"process",List.of());
            var capture=new CloudSync.Capture(List.of(node));
            var error=assertThrows(Problem.class,()->CloudSync.send(client,endpoint,"secret",capture,null,false));
            assertTrue(error.getMessage().contains("Update the server"));
            assertEquals(List.of("GET /api/capabilities false 0"),requests);
        } finally { server.stop(0); }
    }

    @Test void capabilityResponsesAreBoundedBeforeAnySync() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var uploads=new AtomicInteger();
        var replies=List.of("{\"runtimeSnapshots\":2}"+" ".repeat(2048),
                "{\"runtimeSnapshots\":2} {}", "{\"runtimeSnapshots\":\"2\"}").iterator();
        server.createContext("/api/capabilities",ex->{
            try(ex) {
                var data=replies.next().getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200,0);
                ex.getResponseBody().write(data);
            }
        });
        server.createContext("/api/ingest",ex->{
            try(ex) { uploads.incrementAndGet(); ex.sendResponseHeaders(403,-1); }
        });
        server.start();
        try(var client=HttpClient.newHttpClient()) {
            var endpoint=CloudSync.endpoint("http://127.0.0.1:"+server.getAddress().getPort());
            var node=new CloudSync.Node("api","Application","",List.of(),List.of(),false,"unknown",0,"process",List.of());
            for(int i=0;i<3;i++)
                assertThrows(Problem.class,()->CloudSync.send(client,endpoint,"test-key",new CloudSync.Capture(List.of(node)),null,false));
            assertEquals(0,uploads.get());
        } finally { server.stop(0); }
    }

    @Test void stalledResponseBodyRespectsRequestDeadline() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var release=new java.util.concurrent.CountDownLatch(1);
        var headerSent=new java.util.concurrent.CountDownLatch(1);
        server.createContext("/api/capabilities",ex->{
            try(ex) {
                ex.sendResponseHeaders(200,0);
                ex.getResponseBody().write('{');
                ex.getResponseBody().flush();
                headerSent.countDown();
                try { release.await(12, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                ex.getResponseBody().write("\"runtimeSnapshots\":2}".getBytes(StandardCharsets.UTF_8));
            }
        });
        server.createContext("/api/ingest",ex->{
            try(ex) { ex.sendResponseHeaders(403,-1); }
        });
        server.start();
        try(var client=HttpClient.newHttpClient()) {
            var endpoint=CloudSync.endpoint("http://127.0.0.1:"+server.getAddress().getPort());
            var node=new CloudSync.Node("api","Application","",List.of(),List.of(),false,"unknown",0,"process",List.of());
            assertTimeout(java.time.Duration.ofSeconds(10), ()-> {
                try {
                    assertThrows(Problem.class,()->CloudSync.send(client,endpoint,"test-key",new CloudSync.Capture(List.of(node)),null,false));
                    assertEquals(0,headerSent.getCount());
                } finally { release.countDown(); }
            });
        } finally { server.stop(0); }
    }

    @Test void onlyOneCanonicalSnapshotAcknowledgementIsAccepted() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var id=UUID.randomUUID().toString();
        var good="{\"snapshot\":\""+id+"\"}";
        var replies=List.of("{\"snapshot\":\""+"-".repeat(36)+"\"}",good+" {}",
                good+" ".repeat(2048),"{\"snapshot\":0,\"snapshot\":\""+id+"\"}",good).iterator();
        server.createContext("/api/ingest",ex->{
            try(ex) {
                ex.getRequestBody().readAllBytes();
                var bytes=replies.next().getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(200,bytes.length);
                ex.getResponseBody().write(bytes);
            }
        });
        server.start();
        try(var client=HttpClient.newHttpClient()) {
            var endpoint=CloudSync.endpoint("http://127.0.0.1:"+server.getAddress().getPort());
            var capture=new CloudSync.Capture(List.of());
            for(int i=0;i<4;i++)
                assertThrows(Problem.class,()->CloudSync.send(client,endpoint,"test-key",capture,null,false));
            assertEquals(id,CloudSync.send(client,endpoint,"test-key",capture,null,false));
        } finally { server.stop(0); }
    }

    @Test void staleHeartbeatResendsAndRevocationStopsWithoutRetry() throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var count=new AtomicInteger();
        var received=new java.util.concurrent.CopyOnWriteArrayList<String>();
        var id=UUID.randomUUID().toString();
        server.createContext("/api/ingest", exchange -> {
            try (exchange) {
                received.add(exchange.getRequestHeaders().getFirst("Authorization")+" "+
                        new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8));
                var code=switch(count.incrementAndGet()) { case 1 -> 409; case 2 -> 200; default -> 401; };
                byte[] bytes=("{\"snapshot\":\""+id+"\"}").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(code,bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        var uri=CloudSync.endpoint("http://127.0.0.1:"+server.getAddress().getPort());
        var data=new CloudSync.Capture(List.of());
        try (var client=HttpClient.newHttpClient()) {
            assertEquals(id,CloudSync.send(client,uri,"test-key",data,"previous",true));
            assertEquals("Bearer test-key {\"heartbeat\":\"previous\"}",received.getFirst());
            assertEquals("Bearer test-key {\"services\":[]}",received.getLast());
            var error=assertThrows(Problem.class,()->CloudSync.send(client,uri,"test-key",data,null,true));
            assertFalse(error.getMessage().contains("test-key"));
            assertEquals(3,count.get());
        } finally { server.stop(0); }
    }
}
