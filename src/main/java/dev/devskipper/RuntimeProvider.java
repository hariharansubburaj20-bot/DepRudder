package dev.devskipper;

import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;
import static dev.devskipper.RuntimeProject.Service;

interface RuntimeProvider {
    enum Capability { STATUS, HEALTH_CHECK, START, STOP, RESTART, LOG_STREAM }
    record Status(String runtime, String state, String health, boolean managed, long exitCode, String detail) {
        Status health(String value) { return new Status(runtime,state,value,managed,exitCode,detail); }
        boolean failed() {
            return Set.of("unreachable","unhealthy").contains(health) || Set.of("unknown","dead","exited").contains(state);
        }
        String summary() {
            if (!health.equals("unknown")) return health;
            return switch (state) {
                case "exited","absent","dead","paused","stopped" -> "stopped";
                case "running" -> "running";
                default -> "unknown";
            };
        }
    }

    default Set<Capability> capabilities() { return EnumSet.of(Capability.STATUS,Capability.HEALTH_CHECK); }
    Status status(Service service) throws IOException;

    interface Managed extends RuntimeProvider {
        @Override default Set<Capability> capabilities() { return EnumSet.allOf(Capability.class); }
        void validate(Service service, boolean offline) throws IOException;
        void start(Service service, int seconds, boolean restart) throws IOException;
        void stop(Service service) throws IOException;
        void logs(Service service, int tail, boolean follow, Consumer<String> out) throws IOException;
    }

    record Registry(Map<String,RuntimeProvider> providers, HealthProbe.Policy policy) {
        RuntimeProvider forService(Service service) {
            var provider = providers.get(service.runtime());
            if (provider == null) throw new Problem("Runtime unavailable for " + service.name() + ".");
            return provider;
        }
        Managed managed(Service service, Capability operation) {
            if (forService(service) instanceof Managed managed && managed.capabilities().contains(operation)) return managed;
            throw new Problem(service.name() + " is externally managed. " + operation +
                    " is unavailable. Use status or doctor and contact the service owner.");
        }
        Status observe(Service service, long remaining) throws IOException {
            return probe(service,forService(service).status(service),remaining);
        }
        Status probe(Service service, Status state, long remaining) {
            var probe = service.probe();
            if (probe != null && (state.state.equals("running") || state.state.equals("observed"))
                    && !Set.of("unhealthy","starting").contains(state.health))
                return state.health(probe.check(service,policy,remaining));
            return state;
        }
    }
}
