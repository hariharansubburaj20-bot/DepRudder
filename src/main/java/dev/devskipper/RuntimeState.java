package dev.devskipper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import static dev.devskipper.RuntimeProject.*;

/** One lock per checkout. Save the intended lease before each mutation so down can recover a partial launch. */
record RuntimeState(Path home, String scope) {
    static String key(String name) { return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString(); }
    static RuntimeState of(RuntimeProject p) {
        String scope = key(p.root().toString());
        var dir = Path.of(System.getProperty("user.home"),".deprudder","runtime",scope).toAbsolutePath().normalize();
        if (dir.startsWith(p.root())) throw new Problem("Use a project directory outside DepRudder's private state directory.");
        for (Path path=dir; path!=null; path=path.getParent())
            if (Files.isSymbolicLink(path)) throw new Problem("Check for symbolic links in the private state path.");
        return new RuntimeState(dir,scope);
    }

    WorkflowStore lock() throws IOException { return new WorkflowStore(home,"leases"); }

    void audit(String action, Service service) throws IOException {
        var file = home.resolve("events.log");
        if (Files.isSymbolicLink(file)) throw new Problem("Unsafe event log.");
        if (Files.exists(file) && Files.size(file)>1_000_000)
            Files.move(file,home.resolve("previous.log"),StandardCopyOption.REPLACE_EXISTING);
        Files.writeString(file,Instant.now()+" "+action+" "+service.name()+" "+service.runtime()+"\n",
                StandardOpenOption.CREATE,StandardOpenOption.APPEND);
    }

    // Never store commands, arguments, environment values or endpoint data in the workflow file.
    static String lease(Service s) {
        return s.name()+":"+s.runtime()+":"+(s.binding() instanceof Local ? "" : key(s.binding().toString()));
    }
    static String serviceName(String lease) { return lease.split(":",2)[0]; }

    static Service check(RuntimeProject p, String lease) {
        var s = p.services().get(serviceName(lease));
        if (s == null || !lease(s).equals(lease)) throw new Problem("Restore the previous binding for " +
                serviceName(lease) + " and release the active workflow first.");
        return s;
    }
}
