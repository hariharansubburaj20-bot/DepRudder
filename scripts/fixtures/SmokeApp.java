import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.file.Files;
import java.nio.file.Path;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Tiny native HTTP service. In web mode the page depends on a live backend. */
public class SmokeApp {
    public static void main(String[] args) throws Exception {
        String role = args[0];
        if (role.equals("crash")) System.exit(17);
        if (!Files.exists(Path.of(role + ".jar"))) throw new IllegalStateException("Wrong working directory");
        if (System.getenv("DEPRUDDER_SYNC_KEY") != null || System.getenv("UNRELATED_CREDENTIAL") != null)
            throw new IllegalStateException("Inherited an unrelated credential");
        if (role.equals("app")) {
            String value = System.getenv("APP_SECRET");
            if (value == null || value.isBlank()) throw new IllegalStateException("Missing secret");
            System.out.println("Injected value " + value); // Synthetic canary for the log redactor.
            for (int i = 2; i < args.length; i++)
                try (var socket = new Socket()) {
                    socket.connect(new InetSocketAddress("127.0.0.1", Integer.parseInt(args[i])), 2000);
                }
        }
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", Integer.parseInt(args[1])), 16);
        server.createContext("/", exchange -> {
            String page = "backend ready";
            int code = 200;
            if (role.equals("web")) {
                var upstream = (HttpURLConnection) URI.create("http://127.0.0.1:" + args[2] + "/health").toURL().openConnection();
                upstream.setConnectTimeout(1000);
                upstream.setReadTimeout(1000);
                try (var in = upstream.getInputStream()) {
                    page = "<h1>" + new String(in.readAllBytes(), UTF_8) + "</h1>";
                } catch (Exception failure) {
                    code = 503;
                    page = "backend unavailable";
                } finally {
                    upstream.disconnect();
                }
            }
            byte[] bytes = page.getBytes(UTF_8);
            exchange.sendResponseHeaders(code, bytes.length);
            try (var out = exchange.getResponseBody()) { out.write(bytes); }
        });
        System.out.println("Ready " + role + " pid=" + ProcessHandle.current().pid());
        server.start();
        // The supervisor can request a cooperative stop on Windows through EOF.
        System.in.readAllBytes();
        server.stop(0);
    }
}
