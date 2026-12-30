import com.sun.net.httpserver.*;
import javax.net.ssl.*;
import java.net.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Local-only mutual TLS exercise. Ephemeral test identities, no machine configuration. */
public class TlsSmoke {
    private final Path work;
    private final String password = UUID.randomUUID().toString();
    private final String bin = Path.of(System.getProperty("java.home"),"bin").toString();

    private TlsSmoke() throws Exception {
        work = Files.createTempDirectory(Files.createDirectories(Path.of("tmp")),"tls-").toRealPath();
    }

    private String exec(boolean success, List<String> args) throws Exception {
        var log = work.resolve("result.txt");
        var child = new ProcessBuilder(args).directory(work.toFile()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!child.waitFor(25,TimeUnit.SECONDS)) { child.destroyForcibly(); throw new Exception("Timeout"); }
        String result = Files.readString(log);
        if ((child.exitValue()==0)!=success) throw new Exception("Unexpected outcome. "+result.replace(password,"[redacted]"));
        return result;
    }

    private void identity(String role) throws Exception {
        exec(true,List.of(bin+"/keytool","-genkeypair","-alias",role,"-keystore",role+".p12",
                "-storetype","PKCS12","-storepass",password,"-keyalg","EC","-groupname","secp256r1",
                "-dname","CN="+role,"-validity","1","-ext","SAN=IP:127.0.0.1"));
        exec(true,List.of(bin+"/keytool","-exportcert","-alias",role,"-keystore",role+".p12",
                "-storepass",password,"-file",role+".cer"));
        exec(true,List.of(bin+"/keytool","-importcert","-noprompt","-alias",role,"-keystore",role+"-trust.p12",
                "-storetype","PKCS12","-storepass",password,"-file",role+".cer"));
    }

    private void run(String jar) throws Exception {
        identity("server");
        identity("client");
        var km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        km.init(KeyStore.getInstance(work.resolve("server.p12").toFile(),password.toCharArray()),password.toCharArray());
        var tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tm.init(KeyStore.getInstance(work.resolve("client-trust.p12").toFile(),password.toCharArray()));
        var context = SSLContext.getInstance("TLS");
        context.init(km.getKeyManagers(),tm.getTrustManagers(),null);
        var server = HttpsServer.create(new InetSocketAddress("127.0.0.1",0),8);
        server.setHttpsConfigurator(new HttpsConfigurator(context) {
            @Override public void configure(HttpsParameters p) {
                var params = context.getDefaultSSLParameters();
                params.setNeedClientAuth(true);
                p.setSSLParameters(params);
            }
        });
        server.createContext("/health",e -> { e.sendResponseHeaders(200,-1); e.close(); });
        server.start();
        try {
            Files.writeString(work.resolve("deprudder.yaml"),"""
                    version: '1.0'
                    project: {name: tls}
                    services:
                      directory:
                        runtime: external
                        health-check: {type: https, url: 'https://127.0.0.1:%d/health', timeout: 8}
                    """.formatted(server.getAddress().getPort()));
            for (int mode=0;mode<=2;mode++) {
                var args = new ArrayList<>(List.of(bin+"/java"));
                if (mode>0) args.addAll(List.of("-Djavax.net.ssl.trustStore=server-trust.p12","-Djavax.net.ssl.trustStorePassword="+password));
                if (mode>1) args.addAll(List.of("-Djavax.net.ssl.keyStore=client.p12","-Djavax.net.ssl.keyStorePassword="+password));
                args.addAll(List.of("-jar",jar,"doctor","--json"));
                var result = exec(mode==2,args);
                if (result.contains(password) || result.contains("observed / ready")!=(mode==2))
                    throw new AssertionError("Unexpected TLS health");
                System.out.println("PASS "+List.of("untrusted server rejected","missing client identity rejected","mutual TLS ready").get(mode));
            }
        } finally { server.stop(0); }
    }

    public static void main(String[] args) throws Exception {
        var test = new TlsSmoke();
        try { test.run(Path.of(args[0]).toRealPath().toString()); }
        finally {
            for (var name : List.of("server","client")) for (var suffix : List.of(".p12","-trust.p12",".cer"))
                Files.deleteIfExists(test.work.resolve(name+suffix));
        }
    }
}
