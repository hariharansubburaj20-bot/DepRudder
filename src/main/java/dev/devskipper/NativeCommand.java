package dev.devskipper;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/** Only the private stdin pipe carries the launch configuration to the supervisor. */
record NativeCommand(List<String> argv, Path cwd, Map<String,String> environment, List<String> masks) {
    private static final Pattern REF = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)}");
    static final boolean WINDOWS = File.separatorChar == '\\';
    private static final Set<String> INHERIT = Set.of("HOME", "USERPROFILE", "APPDATA", "LOCALAPPDATA",
            "SYSTEMROOT", "WINDIR", "COMSPEC", "PATHEXT", "TEMP", "TMP", "TMPDIR", "LANG", "LC_ALL",
            "JAVA_HOME", "DOTNET_ROOT", "GOPATH", "CARGO_HOME", "RUSTUP_HOME", "PROGRAMFILES", "PROGRAMDATA");

    static NativeCommand prepare(List<String> argv, Path cwd, Map<String,String> environment) throws IOException {
        if (!Files.isDirectory(cwd)) throw new Problem("Native working directory is unavailable.");
        if (argv.isEmpty() || argv.getFirst().isBlank() || argv.stream().anyMatch(s -> s.indexOf(0) >= 0))
            throw new Problem("Specify an executable and its arguments as a list.");
        Path root = cwd.toRealPath();
        var args = new ArrayList<>(argv);
        try {
            args.set(0, resolve(argv.getFirst(), root).toString());
        } catch (InvalidPathException e) {
            throw new Problem("Invalid native executable path.");
        }
        for (var entry : environment.entrySet()) {
            String name = entry.getKey().toUpperCase(Locale.ROOT);
            if (!name.matches("[A-Z_][A-Z0-9_]*") || name.startsWith("DEPRUDDER_")
                    || name.startsWith("DEVSKIPPER_") || entry.getValue().indexOf(0) >= 0)
                throw new Problem("Invalid or reserved native environment variable.");
        }
        return new NativeCommand(args, root, Map.copyOf(environment), List.copyOf(environment.values()));
    }

    private static Path resolve(String command, Path cwd) throws IOException {
        if (WINDOWS && command.replace('/',(char)92).startsWith("\\\\"))
            throw new Problem("Use a local executable path.");
        Path file = Path.of(command);
        if (file.getRoot() != null && !file.isAbsolute())
            throw new Problem("Use a fully qualified native executable path.");
        boolean explicit = file.isAbsolute() || file.getParent() != null;
        if (WINDOWS && command.toLowerCase(Locale.ROOT).matches(".*\\.(cmd|bat|ps1)"))
            throw new Problem("Windows scripts require an explicit trusted script interpreter.");
        for (Path dir : explicit ? List.of(cwd) : searchPath(cwd)) {
            Path path = dir.resolve(file);
            if (WINDOWS && !command.toLowerCase(Locale.ROOT).endsWith(".exe"))
                path = path.resolveSibling(path.getFileName() + ".exe");
            if (!Files.isRegularFile(path) || !Files.isExecutable(path)) continue;
            Path real = path.toRealPath();
            if (WINDOWS && !real.toString().toLowerCase(Locale.ROOT).endsWith(".exe")) continue;
            if (explicit || !real.startsWith(cwd)) return path.toAbsolutePath();
        }
        throw new Problem("Native executable unavailable. Install it on PATH or provide an explicit path.");
    }

    // Do not let an implicit current directory, relative PATH or Windows Store alias pick a binary.
    private static List<Path> searchPath(Path cwd) {
        var entries = new ArrayList<Path>();
        for (String entry : Objects.toString(System.getenv("PATH"), "").split(Pattern.quote(File.pathSeparator))) {
            try {
                Path path = Path.of(WINDOWS ? entry.replace("\"", "") : entry).normalize();
                if (!path.isAbsolute() || path.startsWith(cwd)) continue;
                if (WINDOWS && path.toString().toLowerCase(Locale.ROOT).contains("\\microsoft\\windowsapps")) continue;
                entries.add(path);
            } catch (InvalidPathException ignored) { }
        }
        return entries;
    }

    static void restrict(ProcessBuilder builder, Path cwd) {
        var env = builder.environment();
        env.keySet().removeIf(key -> !INHERIT.contains(key.toUpperCase(Locale.ROOT)));
        env.put("PATH", String.join(File.pathSeparator, searchPath(cwd).stream().map(Path::toString).toList()));
    }

    NativeCommand withReferences(Map<String,String> templates) {
        var all = new LinkedHashSet<>(masks);
        // A service might log a password separately from the composed connection string.
        templates.values().forEach(value -> REF.matcher(value).results()
                .map(match -> System.getenv(match.group(1))).filter(Objects::nonNull).forEach(all::add));
        return new NativeCommand(argv, cwd, environment, List.copyOf(all));
    }

    @Override public String toString() { return "NativeCommand[redacted]"; }

    Process launch() throws IOException {
        var builder = new ProcessBuilder(argv).directory(cwd.toFile()).redirectErrorStream(true);
        builder.environment().putAll(environment);
        return builder.start();
    }

    void send(OutputStream pipe) throws IOException {
        try (var out = new DataOutputStream(new BufferedOutputStream(pipe))) {
            out.writeUTF(cwd.toString());
            out.writeInt(argv.size());
            for (String arg : argv) out.writeUTF(arg);
            out.writeInt(environment.size());
            for (var entry : environment.entrySet()) {
                out.writeUTF(entry.getKey());
                out.writeUTF(entry.getValue());
            }
            out.writeInt(masks.size());
            for (String mask : masks) out.writeUTF(mask);
        }
    }

    static NativeCommand receive(InputStream pipe) throws IOException {
        try (var in = new DataInputStream(new BufferedInputStream(pipe))) {
            Path cwd = Path.of(in.readUTF());
            var args = new ArrayList<String>();
            for (int n = in.readInt(); n > 0; n--) args.add(in.readUTF());
            var vars = new HashMap<String,String>();
            for (int n = in.readInt(); n > 0; n--) vars.put(in.readUTF(), in.readUTF());
            var masks = new ArrayList<String>();
            for (int n = in.readInt(); n > 0; n--) masks.add(in.readUTF());
            return new NativeCommand(args, cwd, vars, masks);
        }
    }
}
