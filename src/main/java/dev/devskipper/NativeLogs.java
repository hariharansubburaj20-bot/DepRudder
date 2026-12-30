package dev.devskipper;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Two bounded UTF-8 files. Redact before writing, including partial lines and values split across reads. */
final class NativeLogs {
    static final int LIMIT = 1_048_576;
    private static final int MAX_LINE = 8192;
    private static final String CURRENT = "output.log", PREVIOUS = "output.1.log";
    private static final Pattern SENSITIVE = Pattern.compile(
            "(?i)(?:password|passwd|secret|token|authorization|api[-_]?key)\\b[\"'\\s]*[:=].*|bearer\\s+.*");
    private static final Pattern CONTROLS = Pattern.compile("[\\p{Cc}\\p{Cf}]");
    private final Pattern masks;
    private OutputStream writer;
    private final Path path;
    private long size;

    NativeLogs(Path dir, Collection<String> values) throws IOException {
        path = dir.resolve(CURRENT);
        var secrets = values.stream().flatMap(String::lines).map(s -> CONTROLS.matcher(s).replaceAll(""))
                .filter(s -> !s.isEmpty()).distinct()
                .sorted(Comparator.comparingInt(String::length).reversed()).map(Pattern::quote).toList();
        masks = secrets.isEmpty() ? null : Pattern.compile(String.join("|", secrets));
        if (Files.exists(path, NOFOLLOW_LINKS)) {
            if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw new IOException("Unsafe native log.");
            size = Files.size(path);
        }
        try (var ignored = append()) { /* Verify access before starting the service. */ }
    }

    private OutputStream append() throws IOException {
        return Files.newOutputStream(path, StandardOpenOption.CREATE, StandardOpenOption.APPEND, NOFOLLOW_LINKS);
    }

    void capture(InputStream stream) {
        try (var reader = new BufferedReader(new InputStreamReader(stream, UTF_8))) {
            try {
                writer = append();
                var line = new StringBuilder();
                for (int ch; (ch = reader.read()) != -1;) {
                    if (ch == '\n' || ch == '\r') {
                        if (!line.isEmpty()) emit(line);
                        line.setLength(0);
                    } else if (line.length() <= MAX_LINE) line.append((char) ch);
                }
                if (!line.isEmpty()) emit(line);
            } catch (IOException failure) {
                // Continue draining the pipe if disk space or write access is lost.
                reader.transferTo(Writer.nullWriter());
            } finally {
                if (writer != null) writer.close();
            }
        } catch (IOException ignored) { }
    }

    private void emit(StringBuilder line) throws IOException {
        String text = line.length() > MAX_LINE ? "[oversize line omitted]" : line.toString();
        text = CONTROLS.matcher(text).replaceAll("");
        if (masks != null) text = masks.matcher(text).replaceAll("[redacted]");
        text = SENSITIVE.matcher(text).replaceAll("[redacted]");
        byte[] bytes = (text + "\n").getBytes(UTF_8);
        if (size + bytes.length > LIMIT) {
            writer.close();
            Files.move(path, path.resolveSibling(PREVIOUS), StandardCopyOption.REPLACE_EXISTING);
            writer = append();
            size = 0;
        }
        writer.write(bytes);
        size += bytes.length;
    }

    static void show(Path dir, int tail, boolean follow, Consumer<String> output) throws IOException {
        Deque<String> lines = new ArrayDeque<>();
        Path path = dir.resolve(CURRENT);
        Path previous = dir.resolve(PREVIOUS);
        Object key = null;
        long position = 0;
        boolean first = true;
        do {
            boolean running = follow && NativeProcess.managed(dir);
            try {
                if (first && Files.isRegularFile(previous, NOFOLLOW_LINKS))
                    read(previous, 0, s -> collect(lines, tail, s));
                if (Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                    var attrs = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
                    Object current = keyOf(attrs);
                    if (!Objects.equals(current, key) || attrs.size() < position) {
                        if (!first && key != null && Files.isRegularFile(previous, NOFOLLOW_LINKS)) {
                            var old = Files.readAttributes(previous, BasicFileAttributes.class, NOFOLLOW_LINKS);
                            if (key.equals(keyOf(old)) && old.size() > position) read(previous, position, output);
                        }
                        key = current;
                        position = 0;
                    }
                    if (attrs.size() > position)
                        position = read(path, position, first ? s -> collect(lines, tail, s) : output);
                }
            } catch (NoSuchFileException | EOFException ignored) { /* Between rotations. */ }
            if (first) lines.forEach(output);
            if (!running) return;
            first = false;
            NativeProcess.pause();
        } while (true);
    }

    private static Object keyOf(BasicFileAttributes attrs) {
        return Objects.requireNonNullElse(attrs.fileKey(), attrs.creationTime());
    }

    private static void collect(Deque<String> lines, int tail, String text) {
        lines.addLast(text);
        if (lines.size() > tail) lines.removeFirst();
    }

    private static long read(Path path, long position, Consumer<String> output) throws IOException {
        try (var in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            in.skipNBytes(position);
            byte[] data = in.readNBytes(LIMIT);
            int start = 0;
            for (int i = 0; i < data.length; i++) {
                if (data[i] != '\n') continue;
                output.accept(new String(data, start, i - start, UTF_8));
                start = i + 1;
            }
            return position + start;
        }
    }
}
