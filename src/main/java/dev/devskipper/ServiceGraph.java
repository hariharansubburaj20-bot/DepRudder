package dev.devskipper;

import java.util.*;
import java.util.function.Function;

record ServiceGraph(Set<String> names, Function<String,Set<String>> edges) {
    /** Postorder gives a stable dependency-first sequence and includes each shared node once. */
    List<String> plan(String target) {
        var done = new LinkedHashSet<String>();
        var path = new LinkedHashSet<String>();
        if (target == null) names.forEach(key -> visit(key, done, path));
        else visit(target, done, path);
        return List.copyOf(done);
    }

    private void visit(String key, Set<String> done, Set<String> path) {
        if (done.contains(key)) return;
        if (!path.add(key)) throw new Problem("Circular dependency: " + String.join(" -> ", path) + " -> " + key + ".");
        if (path.size() > 256) throw new Problem("Dependency chain exceeds 256 services.");
        for (String dep : edges.apply(key)) {
            if (!names.contains(dep)) throw new Problem(key + " requires undefined service '" + dep + "'. Check the dependency declaration.");
            visit(dep, done, path);
        }
        path.remove(key);
        done.add(key);
    }

}
