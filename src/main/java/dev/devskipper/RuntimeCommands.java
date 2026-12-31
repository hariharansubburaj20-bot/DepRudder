package dev.devskipper;

import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import static dev.devskipper.RuntimeProvider.*;
import static dev.devskipper.RuntimeProject.Service;

/** CLI projections are explicit allowlists. Never serialize a binding, command or probe. */
record RuntimeCommands(RuntimeProject project, Registry registry, RuntimeState state, ConsoleView view,
                       PrintWriter output) {
    private void json(Object data) throws IOException {
        output.println(YamlDocument.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(data));
    }

    ServiceWorkflow workflow() { return new ServiceWorkflow(project,registry,state,view::line); }

    int describe(String target, boolean machine, boolean details) throws IOException {
        var order = project.plan(target);
        var services = new LinkedHashMap<String,Object>();
        for (String name : order) {
            var s = project.service(name);
            var caps = registry.forService(s).capabilities();
            services.put(name,Map.of("name",name,"runtime",s.runtime(),"kind","Application",
                    "dependencies",s.dependencies(),"healthcheck",s.probe()!=null,"ports",s.ports(),
                    "issues",List.of(),"missing",s.missing(),"capabilities",caps));
            if (!machine) {
                view.line("  " + name + "  " + s.runtime() + "  " + (s.probe()==null?"runtime status":s.probe().type()) +
                        (s.dependencies().isEmpty()?"":"  needs " + s.dependencies()));
                if (details) view.line("    " + caps + "  TCP ports " + s.ports());
            }
        }
        if (machine) json(target == null
                ? Map.of("project",Map.of("name",project.name(),"services",services),"order",order,"issues",List.of())
                : Map.of("target",target,"services",services.values(),"order",order,"issues",List.of()));
        else view.line("  Preview only. Declared dependencies from deprudder.yaml. Run doctor to check prerequisites.");
        return 0;
    }

    private Map<String,Status> snapshot(String target, boolean capture) {
        var order = project.plan(target);
        var result = new LinkedHashMap<String,Status>();
        try (var pool = Executors.newFixedThreadPool(4)) {
            var tasks = new LinkedHashMap<String,CompletableFuture<Status>>();
            for (var key : order) {
                var s = project.service(key);
                tasks.put(key,CompletableFuture.supplyAsync(() -> {
                    try {
                        var state = registry.forService(s).status(s);
                        // Background sync must never launch a project command, even if an old --trust flag is present.
                        if (capture && s.probe()!=null && s.probe().type().equals("command")) return state;
                        try { return registry.probe(s,state,Long.MAX_VALUE); }
                        catch (Problem e) {
                            return new Status(s.runtime(),state.state(),"unknown",state.managed(),state.exitCode(),e.getMessage());
                        }
                    }
                    catch (Exception e) { return new Status(s.runtime(),"unknown","unknown",false,-1,ServiceWorkflow.message(e)); }
                },pool));
            }
            tasks.forEach((key,future) -> {
                var status = future.join();
                if (Set.of("running","observed").contains(status.state()) && !status.failed()
                        && project.service(key).dependencies().keySet().stream()
                        .map(result::get).anyMatch(dep -> dep.failed() || Set.of("stopped","absent").contains(dep.state()) ||
                                dep.health().equals("degraded"))) status = status.health("degraded");
                result.put(key,status);
            });
        }
        return result;
    }

    int status(String target, boolean machine) throws IOException {
        var statuses = snapshot(target,false);
        if (machine) json(statuses);
        else statuses.forEach((key,s) -> view.line("  " + key + "  " + s.runtime() + "  " + s.state() + "  " + s.health()
                + (s.managed()?"  managed":"") + (s.state().equals("exited")?"  exit " + s.exitCode():"") + "  " + s.detail()));
        return 0;
    }

    Doctor.Result doctor(String target, boolean offline) {
        Doctor doctor = new Doctor();
        var required = project.required(target);
        for (String name : project.plan(target)) {
            var service = project.service(name);
            service.dependencies().keySet().stream().filter(service::required).forEach(dep -> doctor.dependency(name,dep));
        }
        for (String key : project.plan(target)) {
            Service s = project.service(key);
            String severity = required.contains(key) ? "error" : "warning";
            try {
                if (registry.forService(s) instanceof Managed provider) provider.validate(s,offline);
                if (offline) {
                    doctor.add("runtime.config","info",key,s.runtime(),"Configuration checked offline. Live status unverified.","");
                    continue;
                }
                registry.policy().authorize(s.probe());
                Status status = registry.observe(s,Long.MAX_VALUE);
                boolean stopped = Set.of("stopped","absent").contains(status.state());
                String fix = s.binding() instanceof RuntimeProject.External ?
                        "Check the endpoint and contact the service owner." : "Review the endpoint and local service logs.";
                doctor.add("runtime.status",status.failed()?severity:stopped?"warning":"ok",key,s.runtime(),
                        status.state()+" / "+status.health()+(status.exitCode()>=0?" / exit "+status.exitCode():""),
                        status.failed()?fix:stopped?"Start the selected workflow after reviewing its configuration.":"");
            } catch (Exception e) {
                doctor.add("runtime.prerequisite",severity,key,s.runtime(),ServiceWorkflow.message(e),
                        "Review deprudder.yaml / services." + key + " and the local environment.");
            }
        }
        return doctor.result(target,offline,null);
    }

    int logs(String target, int tail, boolean follow) throws IOException {
        if (target == null && follow) throw new Problem("To follow mixed-runtime logs select one managed service.");
        for (var s : project.services().values()) {
            if (target!=null && !target.equals(s.name())) continue;
            if (target==null && !registry.forService(s).capabilities().contains(Capability.LOG_STREAM)) {
                view.line("  " + s.name() + "  external logs unavailable");
                continue;
            }
            try {
                registry.managed(s,Capability.LOG_STREAM).logs(s,tail,follow,
                        line -> view.line(target==null?s.name()+"  "+line:line));
            } catch (Problem | IOException e) {
                if (target!=null) throw e;
                view.line("  " + s.name() + "  " + ServiceWorkflow.message(e));
            }
        }
        if (target!=null) project.service(target);
        return 0;
    }

    CloudSync.Capture capture(boolean offline, boolean versions, Map<String,String> env) {
        if (project.services().size()>120) throw new Problem("Sync supports up to 120 services.");
        var nodes = new ArrayList<CloudSync.Node>();
        var states = offline ? Map.<String,Status>of() : snapshot(null,true);
        for (var s : project.services().values()) {
            if (s.ports().size()>20 || s.dependencies().size()>100)
                throw new Problem("Sync supports up to 20 ports and 100 dependencies per service.");
            var deps = List.copyOf(s.dependencies().keySet());
            int missing = s.missing();
            if (missing>1000) throw new Problem("Sync supports up to 1000 missing settings per service.");
            nodes.add(new CloudSync.Node(s.name(),"Application","",s.ports().stream().map(Object::toString).toList(),
                    deps,s.probe()!=null,offline?"unknown":states.get(s.name()).summary(),missing,s.runtime(),
                    deps.stream().filter(dep -> !s.required(dep)).toList()));
        }
        var details = new LinkedHashMap<String,String>();
        if (versions) {
            var tools = new Toolchains(project.root(),env,new Doctor());
            for (var key : List.of("java","node","python")) {
                var value = tools.installed(key);
                if (value != null && value.matches(Versions.NUMBER)) details.put(key,value);
            }
        }
        return new CloudSync.Capture(nodes,details);
    }
}
