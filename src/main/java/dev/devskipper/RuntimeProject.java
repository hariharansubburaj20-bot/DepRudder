package dev.devskipper;

import java.nio.file.Path;
import java.util.*;
import java.util.regex.Pattern;

record RuntimeProject(Path root, String name, String target, Map<String,Service> services) {
    interface Binding { String runtime(); }
    record External() implements Binding {
        public String runtime() { return "external"; }
    }
    record Local(List<String> command, Path cwd, Map<String,String> environment) implements Binding {
        public String runtime() { return "process"; }
        private static final Pattern REF = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");
        static void checkVariable(String name) {
            if (!name.matches("[A-Za-z_][A-Za-z0-9_]*") ||
                    name.toUpperCase(Locale.ROOT).matches("(DEPRUDDER|DEVSKIPPER)_.*"))
                throw new Problem("Invalid or reserved environment variable.");
        }
        static void checkTemplate(String value) {
            var refs = REF.matcher(value);
            while (refs.find()) checkVariable(refs.group(1));
            if (refs.replaceAll("").contains("$"+"{")) throw new Problem("Use dollar-brace NAME references only.");
        }
        int missing() {
            // Count references by name. Never expand or serialize a secret for diagnostics.
            Set<String> absent = new HashSet<>();
            for (String value : environment.values()) {
                var refs = REF.matcher(value);
                while (refs.find()) {
                    String name = refs.group(1);
                    String current = System.getenv(name);
                    if (current == null || current.isEmpty()) absent.add(name);
                }
            }
            return absent.size();
        }
        Map<String,String> resolve() {
            var result = new LinkedHashMap<String,String>();
            environment.forEach((key, value) -> result.put(key, REF.matcher(value).replaceAll(ref -> {
                String resolved = System.getenv(ref.group(1));
                if (resolved == null || resolved.isEmpty()) throw new Problem("Set " + ref.group(1) + " in your environment.");
                return java.util.regex.Matcher.quoteReplacement(resolved);
            })));
            return result;
        }
    }

    record Service(String name, Binding binding, Map<String,String> dependencies,
                   List<Integer> ports, HealthProbe probe, int startup, int shutdown) {
        String runtime() { return binding.runtime(); }
        int missing() { return binding instanceof Local local ? local.missing() : 0; }
        boolean required(String dep) { return "required".equals(dependencies.get(dep)); }
    }

    Service service(String key) {
        var s = services.get(key);
        if (s == null) throw new Problem("Unknown service '" + key + "'. Choose from " + String.join(", ", services.keySet()) + ".");
        return s;
    }

    List<String> plan(String key) {
        return new ServiceGraph(services.keySet(), k -> service(k).dependencies.keySet()).plan(key);
    }

    Set<String> required(String key) {
        if (key == null) return services.keySet();
        Set<String> result = new HashSet<>();
        result.add(key);
        for (var name : plan(key).reversed()) if (result.contains(name)) {
            var service = service(name);
            service.dependencies.keySet().stream().filter(service::required).forEach(result::add);
        }
        return result;
    }
}
