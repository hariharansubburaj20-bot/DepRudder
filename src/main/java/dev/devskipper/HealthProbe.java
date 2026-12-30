package dev.devskipper;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** TCP is connectivity only. HTTP requires 2xx. Command probes run exclusively on trusted local services. */
record HealthProbe(String type, String host, int port, URI uri, List<String> command,
                   int timeout, int interval, int retries) {
    record Policy(boolean trust, Set<String> hosts, Path grpcProbe) {
        private Path helper() {
            if (grpcProbe==null || !grpcProbe.isAbsolute() || !Files.isRegularFile(grpcProbe) ||
                    !Files.isExecutable(grpcProbe) || NativeCommand.WINDOWS && !grpcProbe.toString().toLowerCase(Locale.ROOT).endsWith(".exe"))
                throw new Problem("Supply --grpc-probe with the absolute path of a trusted grpc_health_probe executable.");
            return grpcProbe;
        }
        void authorize(HealthProbe check) {
            if (check == null) return;
            if (check.type.equals("grpc")) helper();
            if (check.type.equals("command")) {
                if (!trust) throw new Problem("Review the probe and use --trust to run command checks.");
            } else if (!Set.of("127.0.0.1","::1").contains(check.host) &&
                    hosts.stream().noneMatch(check.host::equalsIgnoreCase)) {
                throw new Problem("Network check blocked. Review the endpoint and pass --allow-host " + check.host + ".");
            }
        }
    }

    private static class Web {
        static final HttpClient CLIENT = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    }

    private String execute(ProcessBuilder builder, int millis) throws IOException, InterruptedException {
        var process = builder.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            process.getOutputStream().close();
            return process.waitFor(millis,TimeUnit.MILLISECONDS) && process.exitValue()==0 ? "ready" : "unhealthy";
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
            }
        }
    }

    String check(RuntimeProject.Service service, Policy policy, long remainingMillis) {
        policy.authorize(this);
        int millis = (int)Math.min(timeout * 1000L, Math.max(1,remainingMillis));
        try {
            if (type.equals("tcp")) {
                try (var socket = new Socket()) {
                    socket.connect(new InetSocketAddress(host,port),millis);
                    return "reachable";
                }
            }
            if (type.equals("grpc")) {
                Path helper = policy.helper();
                String address = (host.contains(":") ? "["+host+"]" : host) + ":" + port;
                var builder = new ProcessBuilder(helper.toString(),"-addr="+address,"-tls",
                        "-connect-timeout="+millis+"ms","-rpc-timeout="+millis+"ms").directory(helper.getParent().toFile());
                NativeCommand.restrict(builder,helper.getParent());
                return execute(builder,millis);
            }
            if (type.equals("command")) {
                var local = (RuntimeProject.Local)service.binding();
                var exec = NativeCommand.prepare(command,local.cwd(),local.resolve());
                var builder = new ProcessBuilder(exec.argv()).directory(exec.cwd().toFile());
                NativeCommand.restrict(builder,exec.cwd());
                builder.environment().putAll(exec.environment());
                return execute(builder,millis);
            }
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofMillis(millis)).GET().build();
            var response = Web.CLIENT.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try (var body = response.body()) {
                return response.statusCode()/100==2 ? "ready" : "unhealthy";
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Problem("Health check interrupted.");
        } catch (javax.net.ssl.SSLException e) {
            throw new Problem("TLS verification or handshake failed. Check the hostname, trust store and client certificate.");
        } catch (IOException e) {
            return type.equals("command") ? "unhealthy" : "unreachable";
        }
    }
}
