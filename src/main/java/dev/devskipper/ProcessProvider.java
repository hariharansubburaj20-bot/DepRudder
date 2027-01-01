package dev.devskipper;

import java.io.IOException;
import java.net.*;
import java.nio.file.Path;
import java.util.function.Consumer;
import static dev.devskipper.RuntimeProject.*;

record ProcessProvider(Path root, boolean force) implements RuntimeProvider.Managed {
    private Path directory(Service s) { return root.resolve(RuntimeState.key(s.name())); }

    public Status status(Service s) throws IOException {
        var current = NativeProcess.status(directory(s));
        return new Status(s.runtime(),current.state(),"unknown",current.managed(),current.exitCode(),current.detail());
    }

    public void validate(Service s, boolean offline) throws IOException {
        var local = (Local)s.binding();
        local.resolve();
        NativeProcess.validate(local.command(),local.cwd());
        var command = local.command();
        if (command.size()>=2 && command.get(1).equals("-jar") &&
                Path.of(command.getFirst()).getFileName().toString().matches("(?i)java(\\.exe)?")) {
            if (command.size()<3 || !java.nio.file.Files.isRegularFile(local.cwd().resolve(command.get(2))))
                throw new Problem("Java archive unavailable. Check the JAR path relative to working-directory.");
        }
        if (s.probe()!=null && s.probe().type().equals("command"))
            NativeProcess.validate(s.probe().command(),local.cwd());
        if (offline) return;
        var current = status(s);
        if (current.state().equals("unknown")) throw new Problem(current.detail());
        if (!current.managed()) for (int port : s.ports()) checkPort(port);
    }

    static void checkPort(int port) {
        try (ServerSocket socket = new ServerSocket()) {
            // A stopped Linux HTTP server can leave accepted sockets in TIME_WAIT.
            // Permit normal address reuse on Linux only. Do not enable SO_REUSEPORT.
            socket.setReuseAddress("Linux".equals(System.getProperty("os.name")));
            socket.bind(new InetSocketAddress(port));
        } catch (IOException e) { throw new Problem("TCP port " + port + " is occupied or unavailable."); }
    }

    public void start(Service s, int seconds, boolean restart) throws IOException {
        var local = (Local)s.binding();
        var state = status(s);
        if (state.state().equals("unknown")) throw new Problem(state.detail());
        if (restart && (!state.managed() || !state.state().equals("running"))) throw new Problem("Restart requires a running, supervised process.");
        if (restart) stop(s);
        if (restart || !state.managed()) NativeProcess.start(directory(s),local.command(),local.cwd(),local.resolve(),local.environment());
    }

    public void stop(Service s) throws IOException { NativeProcess.stop(directory(s),s.shutdown(),force); }
    public void logs(Service s, int tail, boolean follow, Consumer<String> out) throws IOException {
        NativeProcess.logs(directory(s),tail,follow,out);
    }
}
