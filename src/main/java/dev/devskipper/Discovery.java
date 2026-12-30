package dev.devskipper;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/** Evidence only. Never follows symlinks, parses build logic or invokes project tools. */
final class Discovery extends SimpleFileVisitor<Path> {
    record Evidence(int root, String source, String kind, String confidence) {}
    record Report(List<Evidence> candidates, boolean incomplete, int visited) {}
    private static final Set<String> SKIP = Set.of(".git","node_modules",".gradle",".idea","target","dist","build",
            ".venv","vendor","__pycache__",".deprudder");
    private final List<Evidence> results = new ArrayList<>();
    private Path root;
    private int ordinal, visited;
    private boolean incomplete;

    static Report scan(List<Path> paths) throws IOException {
        var visitor = new Discovery();
        for (Path path : paths) {
            visitor.ordinal++;
            visitor.root = path.toRealPath();
            if (!Files.isDirectory(visitor.root)) throw new Problem("Discovery needs a project directory.");
            Files.walkFileTree(visitor.root,Set.of(),20,visitor);
        }
        visitor.results.sort(Comparator.comparingInt(Evidence::root).thenComparing(Evidence::source));
        return new Report(visitor.results,visitor.incomplete,visitor.visited);
    }

    @Override public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attrs) {
        if (++visited > 50000) return stop();
        return !path.equals(root) && SKIP.contains(path.getFileName().toString()) ?
                FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
    }

    private FileVisitResult stop() { incomplete = true; return FileVisitResult.TERMINATE; }
    @Override public FileVisitResult visitFileFailed(Path path, IOException error) {
        incomplete = true;
        return FileVisitResult.CONTINUE;
    }
    @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) {
        if (++visited>50000 || results.size()>=2000) return stop();
        if (attrs.isDirectory()) incomplete = true;
        if (!attrs.isRegularFile()) return FileVisitResult.CONTINUE;
        String name = path.getFileName().toString();
        String kind = switch (name) {
            case "deprudder.yaml","devskipper.yaml" -> "DepRudder";
            case "pom.xml" -> "Maven";
            case "build.gradle","build.gradle.kts" -> "Gradle";
            case "application.yaml","application.yml","application.properties" -> "Possible Spring configuration";
            case "package.json" -> "Node.js";
            case "pyproject.toml","requirements.txt" -> "Python";
            case "go.mod" -> "Go";
            case "Cargo.toml" -> "Rust";
            case "CMakeLists.txt","Makefile" -> "Native build";
            case "Dockerfile" -> "Container build";
            case "compose.yaml","compose.yml","docker-compose.yml","docker-compose.yaml" -> "Docker Compose";
            default -> {
                if (name.endsWith(".csproj") || name.endsWith(".fsproj")) yield ".NET";
                if (name.endsWith(".service")) yield "systemd unit";
                if (name.matches(".*\\.(sh|ps1|cmd|bat)")) yield "Script";
                if (name.endsWith(".jar")) yield "JAR";
                yield null;
            }
        };
        if (kind!=null) results.add(new Evidence(ordinal,root.relativize(path).toString(),kind,
                kind.equals("DepRudder")?"configuration":kind.startsWith("Possible") || kind.equals("Script")?"low":"medium"));
        return FileVisitResult.CONTINUE;
    }
}
