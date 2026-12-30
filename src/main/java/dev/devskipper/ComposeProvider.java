package dev.devskipper;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.function.Consumer;
import static dev.devskipper.RuntimeProject.*;

/** One explicit Compose mapping owns a namespaced lease in the existing Compose workflow store.
 * Inner dependencies, container ownership, creation and readiness remain Compose concerns. */
record ComposeProvider(String scope, Consumer<String> out) implements RuntimeProvider.Managed {
    record Mapping(Path file, String service) implements Binding {
        public String runtime() { return "docker-compose"; }
    }

    private record Source(ProjectFile file, Project model, String key) {
        ComposeCli client() { return new ComposeCli(file,model.name()); }
        DockerEngine engine(ComposeCli cli) { return new DockerEngine(cli,file,model.name()); }
        WorkflowStore store(ComposeCli cli) throws IOException { return WorkflowStore.open(file,model.name(),cli.host()); }
    }

    private Source source(Service service) throws IOException {
        Mapping map = (Mapping)service.binding();
        if (!Files.isRegularFile(map.file())) throw new Problem("Check compose-file. The file is unavailable.");
        var file = new ProjectFile(map.file().toRealPath());
        var env = new HashMap<>(System.getenv());
        CloudSettings.removeKeys(env);
        var model = ComposeReader.offline(file,null,env);
        model.service(map.service());
        return new Source(file,model,map.service());
    }

    private String owner(Service s) { return "runtime:" + scope + ":" + s.name(); }

    @Override public void validate(Service service, boolean offline) throws IOException {
        var src = source(service);
        var issues = src.model.issues(src.model.plan(src.key));
        if (!issues.isEmpty()) throw new Problem(String.join(" ",issues));
        if (!offline) {
            var cli = src.client();
            try (var engine = src.engine(cli)) { engine.snapshot(); }
        }
    }

    @Override public Status status(Service service) throws IOException {
        var src = source(service);
        var cli = src.client();
        try (var engine = src.engine(cli)) {
            var instance = engine.snapshot().get(src.key);
            if (instance == null) return new Status(service.runtime(),"absent","unknown",false,-1,"");
            var state = WorkflowStore.snapshot(src.file,src.model.name(),cli.host());
            String health = instance.active() && !Set.of("","none").contains(instance.health()) ? instance.health() : "unknown";
            return new Status(service.runtime(),instance.state(),health,
                    instance.active() && instance.sameRun(state.owned().get(src.key)),instance.exitCode(),"");
        }
    }

    @Override public synchronized void start(Service service, int seconds, boolean restart) throws IOException {
        var src = source(service);
        var cli = src.client();
        var resolved = cli.resolve().inDeclarationOrder(src.model);
        try (var engine = src.engine(cli); var store = src.store(cli)) {
            new Workflow(resolved,engine,store,out).up(src.key,Duration.ofSeconds(seconds),restart,false,owner(service));
        }
    }

    @Override public void stop(Service service) throws IOException {
        var src = source(service);
        var cli = src.client();
        try (var engine = src.engine(cli); var store = src.store(cli)) {
            new Workflow(src.model,engine,store,out).down(owner(service));
        }
    }

    @Override public void logs(Service service, int tail, boolean follow, Consumer<String> output) throws IOException {
        var src = source(service);
        var cli = src.client();
        try (var engine = src.engine(cli)) {
            var instance = engine.snapshot().get(src.key);
            if (instance == null) throw new Problem("No container for " + service.name() + ".");
            engine.logs(Map.of(src.key,instance),tail,follow,output);
        }
    }
}
