package dev.devskipper;

import java.util.*;
import java.util.function.Function;

record ServiceGraph(Set<String> names, Function<String,Set<String>> edges) {
    /** Postorder gives a stable dependency-first sequence and includes each shared node once. */
    List<String> plan(String target) {
        var done = new LinkedHashMap<String,Integer>();
        var path = new LinkedHashSet<String>();
        if (target == null) names.forEach(key -> visit(key, done, path));
        else visit(target, done, path);
        return List.copyOf(done.keySet());
    }

    private int visit(String key, Map<String,Integer> done, Set<String> path) {
        // Include the depth of a shared subtree even when it was declared or visited first.
        Integer known = done.get(key);
        if (known != null) {
            if (path.size() + known > 256) throw tooDeep();
            return known;
        }
        if (!path.add(key)) throw new Problem("Circular dependency: " + String.join(" -> ", path) + " -> " + key + ".");
        if (path.size() > 256) throw tooDeep();
        int depth = 1;
        for (String dep : edges.apply(key)) {
            if (!names.contains(dep)) throw new Problem(key + " requires undefined service '" + dep + "'. Check the dependency declaration.");
            depth = Math.max(depth, 1 + visit(dep, done, path));
        }
        path.remove(key);
        done.put(key, depth);
        return depth;
    }

    private Problem tooDeep() { return new Problem("Dependency chain exceeds 256 services."); }
}
