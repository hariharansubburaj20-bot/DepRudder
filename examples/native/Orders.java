import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

class Orders {
    public static void main(String[] args) throws Exception {
        var http = HttpServer.create(new InetSocketAddress("127.0.0.1",18743),8);
        http.createContext("/health", exchange -> {
            exchange.sendResponseHeaders(204,-1);
            exchange.close();
        });
        http.createContext("/orders/42", exchange -> {
            byte[] data = "{\"order\":42,\"status\":\"accepted\"}\n".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,data.length);
            try (var out = exchange.getResponseBody()) { out.write(data); }
            System.out.println("Read example order 42");
        });
        http.start();
        System.out.println("Orders available at http://127.0.0.1:18743/orders/42");
        System.in.readAllBytes();
        http.stop(0);
    }
}
