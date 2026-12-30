package dev.devskipper;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import static dev.devskipper.RuntimeProject.*;

/** Version 1.0 is opt-in. Version 1 setup files still belong to the Compose onboarding flow. */
final class RuntimeManifest {
    private static final String NAME = "[A-Za-z0-9_][A-Za-z0-9_.-]{0,99}";
    private final Path root;
    private RuntimeManifest(Path root) { this.root = root; }

    static RuntimeProject select(Path directory, List<String> profiles) throws IOException {
        var path = directory.resolve("deprudder.yaml");
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
            throw new Problem("deprudder.yaml must be a regular file in this checkout.");
        try {
            var doc = YamlDocument.read(path);
            if (!doc.has("services") && !doc.has("project") && !doc.path("version").asText().equals("1.0")) return null;
            return new RuntimeManifest(directory.toRealPath()).parse(doc, profiles);
        } catch (Problem e) { throw new Problem("deprudder.yaml / " + e.getMessage()); }
    }

    private RuntimeProject parse(JsonNode doc, List<String> profiles) {
        fields(doc,"root","version","project","services","profiles");
        if (!doc.path("version").asText().equals("1.0")) throw new Problem("version must be \"1.0\".");
        var project = doc.path("project");
        fields(project,"project","name","target");
        var name = id(text(project,"name"),"project.name");
        var specs = doc.path("services");
        if (!specs.isObject() || specs.isEmpty() || specs.size() > 512) throw new Problem("services must map 1 to 512 names.");
        for (var pair : specs.properties()) {
            id(pair.getKey(),"services key");
            if (!pair.getValue().isObject()) throw new Problem("services." + pair.getKey() + " needs a mapping.");
        }
        if (doc.has("profiles") && !doc.path("profiles").isObject()) throw new Problem("profiles requires a mapping.");
        for (String profile : profiles) {
            var overlay = doc.path("profiles").path(profile);
            fields(overlay,"profiles." + profile,"services");
            if (!overlay.path("services").isObject()) throw new Problem("profiles." + profile + ".services needs a mapping.");
            for (var entry : overlay.path("services").properties()) {
                var service = specs.get(entry.getKey());
                if (service == null || !entry.getValue().isObject() || entry.getValue().has("runtime"))
                    throw new Problem("profiles." + profile + " must override existing services without changing runtime.");
                var update = (ObjectNode) entry.getValue();
                if (update.path("environment").isObject() && service.path("environment").isObject()) {
                    ObjectNode merged = service.get("environment").deepCopy();
                    merged.setAll((ObjectNode)update.get("environment"));
                    update.set("environment",merged);
                }
                ((ObjectNode)service).setAll(update);
            }
        }
        var services = new LinkedHashMap<String,Service>();
        for (var entry : specs.properties()) {
            try { services.put(entry.getKey(), service(entry.getKey(),entry.getValue())); }
            catch (Problem e) { throw new Problem("services." + entry.getKey() + " / " + e.getMessage()); }
        }
        String target = project.has("target") ? text(project,"target") : null;
        var result = new RuntimeProject(root,name,target,Collections.unmodifiableMap(services));
        if (target != null) result.service(target);
        result.plan(null);
        return result;
    }

    private Service service(String name, JsonNode s) {
        var allowed = new ArrayList<>(List.of("runtime","depends-on","optional-depends-on","health-check","startup-timeout"));
        String runtime = text(s,"runtime");
        Binding binding = switch (runtime) {
            case "external" -> new External();
            case "docker-compose" -> {
                allowed.addAll(List.of("compose-file","service"));
                yield new ComposeProvider.Mapping(local(text(s,"compose-file")),id(text(s,"service"),"service"));
            }
            case "process" -> {
                allowed.addAll(List.of("command","working-directory","environment","ports","shutdown-timeout"));
                var env = new LinkedHashMap<String,String>();
                if (s.has("environment") && !s.get("environment").isObject()) throw new Problem("environment needs a mapping.");
                for (var e : s.path("environment").properties()) {
                    Local.checkVariable(e.getKey());
                    JsonNode value = e.getValue();
                    String raw;
                    if (value.isObject()) {
                        fields(value,"environment","secret");
                        String variable = text(value,"secret");
                        Local.checkVariable(variable);
                        raw = "$" + "{" + variable + "}";
                    } else {
                        if (!value.isValueNode() || value.isNull() || value.asText().contains("\0"))
                            throw new Problem("environment needs scalar values or secret references.");
                        raw = value.asText();
                    }
                    Local.checkTemplate(raw);
                    env.put(e.getKey(),raw);
                }
                yield new Local(args(s),local(s.has("working-directory") ? text(s,"working-directory") : "."),env);
            }
            default -> throw new Problem("runtime must be process, external or docker-compose.");
        };
        fields(s,"service",allowed.toArray(String[]::new));
        var deps = new LinkedHashMap<String,String>();
        for (var field : List.of("depends-on","optional-depends-on")) {
            if (s.has(field) && !s.get(field).isArray()) throw new Problem(field + " must be a list.");
            for (var key : s.path(field)) {
                if (!key.isTextual() || deps.put(id(key.asText(),field),field.startsWith("optional")?"optional":"required")!=null)
                    throw new Problem("Check " + field + " for duplicate or invalid names.");
            }
        }
        var ports = new ArrayList<Integer>();
        if (s.has("ports") && !s.get("ports").isArray()) throw new Problem("ports needs a list of TCP port numbers.");
        for (var port : s.path("ports")) ports.add(number(port,"ports",65535));
        HealthProbe probe = null;
        if (s.has("health-check")) {
            try { probe = health(s.get("health-check"),binding instanceof Local); }
            catch (Problem e) { throw new Problem("health-check / " + e.getMessage()); }
        }
        if (binding instanceof External && probe == null) throw new Problem("External services require a TCP, gRPC or HTTP(S) health-check.");
        return new Service(name,binding,deps,ports,probe,option(s,"startup-timeout",0,86400),option(s,"shutdown-timeout",5,300));
    }

    private HealthProbe health(JsonNode h, boolean process) {
        String type = text(h,"type");
        String host = "";
        int port = 0;
        URI uri = null;
        List<String> command = List.of();
        var keys = new ArrayList<>(List.of("type","timeout","interval-ms","retries"));
        switch (type) {
            case "tcp","grpc" -> {
                keys.addAll(List.of("host","port"));
                host = text(h,"host");
                if (!host.matches("[A-Za-z0-9.:-]{1,253}")) throw new Problem("Invalid host.");
                port = number(h.path("port"),"port",65535);
            }
            case "http","https" -> {
                keys.add("url");
                try { uri = URI.create(text(h,"url")); }
                catch (IllegalArgumentException e) { throw new Problem("Invalid health URL."); }
                if (uri.getHost()==null || uri.getUserInfo()!=null || uri.getFragment()!=null || uri.getQuery()!=null ||
                        uri.getPort()==0 || uri.getPort()>65535 ||
                        !(type.equals(uri.getScheme()) || type.equals("http") && "https".equals(uri.getScheme())))
                    throw new Problem("Use an HTTP(S) URL without credentials, query or fragment.");
                host = uri.getHost().replace("[","").replace("]","");
            }
            case "command" -> {
                if (!process) throw new Problem("Command checks require a managed process.");
                keys.add("command");
                command = args(h);
            }
            default -> throw new Problem("Expected tcp, grpc, http, https or process-only command.");
        }
        fields(h,"probe",keys.toArray(String[]::new));
        return new HealthProbe(type,host,port,uri,command,option(h,"timeout",2,60),
                option(h,"interval-ms",350,60000),option(h,"retries",Integer.MAX_VALUE,10000));
    }

    private Path local(String value) {
        try {
            var relative = Path.of(value);
            var path = root.resolve(relative).normalize();
            if (!relative.isAbsolute() && relative.getRoot()==null && path.startsWith(root)) {
                Path parent = path;
                while (!Files.exists(parent,LinkOption.NOFOLLOW_LINKS)) parent = parent.getParent();
                if (parent.toRealPath().startsWith(root)) return path;
            }
        } catch (InvalidPathException | IOException ignored) {}
        throw new Problem("Use an accessible relative path inside the project.");
    }

    private static List<String> args(JsonNode s) {
        var list = s.path("command");
        if (!list.isArray() || list.isEmpty()) throw new Problem("command must be a nonempty argument list.");
        var values = new ArrayList<String>();
        for (var arg : list) {
            if (!arg.isTextual() || arg.asText().contains("\0") || values.isEmpty() && arg.asText().isBlank())
                throw new Problem("command arguments must be strings. Quote numbers.");
            values.add(arg.asText());
        }
        return List.copyOf(values);
    }

    private static String id(String name, String field) {
        if (!name.matches(NAME)) throw new Problem("Invalid " + field + " identifier.");
        return name;
    }

    private static int option(JsonNode s, String key, int fallback, int max) {
        return s.has(key) ? number(s.get(key),key,max) : fallback;
    }

    private static int number(JsonNode n, String key, int max) {
        if (!n.isIntegralNumber() || !n.canConvertToInt() || n.asInt()<1 || n.asInt()>max)
            throw new Problem(key + " must be an integer from 1 to " + max + ".");
        return n.asInt();
    }

    private static String text(JsonNode s, String key) {
        if (!s.path(key).isTextual() || s.get(key).asText().isBlank()) throw new Problem("Expected a string for " + key + ".");
        return s.get(key).asText();
    }

    private static void fields(JsonNode n, String key, String... allowed) {
        if (!n.isObject()) throw new Problem("Expected a mapping for " + key + ".");
        for (var entry : n.properties()) if (!Arrays.asList(allowed).contains(entry.getKey()))
            throw new Problem("Unknown " + key + " field '" + entry.getKey() + "'.");
    }
}
