package dev.devskipper;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static dev.devskipper.RuntimeProject.Service;
import static dev.devskipper.RuntimeProvider.*;
import static dev.devskipper.RuntimeProvider.Capability.*;
import static java.util.concurrent.TimeUnit.*;

/** Only managed nodes acquire leases. No implicit rollback of a dependency shared with another workflow. */
record ServiceWorkflow(RuntimeProject project, Registry registry, RuntimeState state, Consumer<String> out) {
    private void trust() {
        if (!registry.policy().trust()) throw new Problem("Review deprudder.yaml and referenced commands first. Use --trust for this operation.");
    }

    void up(String target, int seconds, boolean restart) throws IOException {
        var requested = project.service(target);
        registry.managed(requested,restart ? RESTART : START);
        trust();
        var order = project.plan(target);
        var required = project.required(target);
        try (var lock = state.lock()) {
            var active = lock.state.workflows();
            for (var leases : active.values()) for (String entry : leases) RuntimeState.check(project,entry);
            var mine = active.getOrDefault(target,List.of());
            if (mine.stream().map(RuntimeState::serviceName).anyMatch(key -> !order.contains(key)))
                throw new Problem("Dependencies changed. Release the workflow before starting again.");
            if (restart && (!mine.contains(RuntimeState.lease(requested)) || shared(active,target,requested)))
                throw new Problem("Restart requires an active, unshared workflow for " + target + ".");

            var failures = new ConcurrentHashMap<String,String>();
            var ports = new HashMap<Integer,String>();
            var validationOrder = new ArrayList<>(order);
            validationOrder.sort(Comparator.comparing(name -> !required.contains(name)));
            for (var key : validationOrder) {
                var service = project.service(key);
                try {
                    registry.policy().authorize(service.probe());
                    if (registry.forService(service) instanceof Managed provider) provider.validate(service,false);
                    for (int port : service.ports()) {
                        String other = ports.putIfAbsent(port,key);
                        if (other != null) throw new Problem("Port " + port + " is also declared by " + other + ".");
                    }
                } catch (Exception e) {
                    if (required.contains(key)) throw new Problem(key + " / " + message(e));
                    failures.put(key,message(e));
                }
            }

            try (var pool = Executors.newFixedThreadPool(4)) {
                var tasks = new HashMap<String,CompletableFuture<Void>>();
                for (String key : order) {
                    var service = project.service(key);
                    var dependencies = service.dependencies().keySet().stream().map(tasks::get).toArray(CompletableFuture[]::new);
                    tasks.put(key,CompletableFuture.allOf(dependencies).thenRunAsync(() -> {
                        try {
                            if (failures.containsKey(key)) return;
                            for (String dep : service.dependencies().keySet()) if (failures.containsKey(dep) && service.required(dep))
                                throw new Problem("Blocked by " + dep + ".");
                            int limit = service.startup()==0 ? seconds : Math.min(service.startup(),seconds);
                            if (registry.forService(service) instanceof Managed provider) {
                                boolean restarting = restart && key.equals(target);
                                synchronized (lock) {
                                    var leases = new ArrayList<>(active.getOrDefault(target,List.of()));
                                    if (!leases.contains(RuntimeState.lease(service))) leases.add(RuntimeState.lease(service));
                                    // A retry may add a previously unavailable optional dependency.
                                    leases.sort(Comparator.comparingInt(entry -> order.indexOf(RuntimeState.serviceName(entry))));
                                    active.put(target,leases);
                                    lock.save();
                                    state.audit(restarting?"restart":"up",service);
                                }
                                provider.start(service,limit,restarting);
                            }
                            var observed = await(service,limit);
                            boolean degraded = service.dependencies().keySet().stream().anyMatch(failures::containsKey);
                            out.accept("  " + key + "  " + service.runtime() + "  " +
                                    (degraded ? "degraded (optional dependency unavailable)" : observed));
                        } catch (Exception e) { failures.put(key,message(e)); }
                    },pool));
                }
                tasks.get(target).join();
            }
            var errors = new ArrayList<String>();
            for (String key : order) if (failures.containsKey(key)) {
                String detail = key + " / " + failures.get(key);
                if (required.contains(key)) errors.add(detail); else out.accept("  Optional  " + detail);
            }
            if (!errors.isEmpty()) throw new Problem(String.join("\n",errors) +
                    "\nInspect status and logs. Release any partial startup with down " + target + " --trust.");
        }
    }

    static String message(Exception e) {
        if (e instanceof Problem) return e.getMessage();
        return "Runtime unavailable. Check permissions, prerequisites and local state.";
    }

    private String await(Service service, int seconds) throws IOException {
        long end = System.nanoTime()+SECONDS.toNanos(seconds);
        var probe = service.probe();
        int failures = 0;
        boolean seen = false;
        while (true) {
            Status status = registry.observe(service,MILLISECONDS.convert(end-System.nanoTime(),NANOSECONDS));
            if (Set.of("unknown","exited","dead","absent","stopped","paused").contains(status.state()))
                throw new Problem("Service " + status.state() + (status.exitCode()>=0?" (exit " + status.exitCode() + ")":"") + ". Check logs.");
            if (Set.of("healthy","reachable","ready").contains(status.health())) return status.health();
            if (probe == null && status.state().equals("running") && status.health().equals("unknown")) {
                if (seen) return "running (readiness unverified)";
                seen = true;
            }
            long remaining = NANOSECONDS.toMillis(end-System.nanoTime());
            if (remaining <= 0 || probe!=null && failures++ >= probe.retries())
                throw new Problem("Startup timed out or retries exhausted. Last check " + status.health() + ".");
            try { Thread.sleep(Math.min(remaining,probe == null ? 250 : probe.interval())); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new Problem("Startup interrupted."); }
        }
    }

    private boolean shared(Map<String,List<String>> active, String target, Service service) {
        return active.entrySet().stream().anyMatch(e -> !e.getKey().equals(target) && e.getValue().contains(RuntimeState.lease(service)));
    }

    void down(String target) throws IOException {
        registry.managed(project.service(target),STOP);
        trust();
        try (var lock = state.lock()) {
            var active = lock.state.workflows();
            var leases = active.get(target);
            if (leases==null) { out.accept("No active workflow for " + target + ". Nothing stopped."); return; }
            var services = leases.stream().map(entry -> RuntimeState.check(project,entry)).toList();
            for (var service : services.reversed()) {
                if (shared(active,target,service)) { out.accept("Keeping shared service " + service.name()); continue; }
                state.audit("down",service);
                registry.managed(service,STOP).stop(service);
                out.accept("Released  " + service.name());
            }
            active.remove(target);
            lock.save();
        }
    }
}
