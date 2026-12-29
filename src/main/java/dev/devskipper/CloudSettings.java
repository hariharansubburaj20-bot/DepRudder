package dev.devskipper;

import java.util.*;

/** Keep both generations of workspace credentials outside project data and Docker processes. */
final class CloudSettings {
    static String origin() {
        return Objects.requireNonNullElse(value("URL"), "http://127.0.0.1:8787");
    }

    static String value(String suffix) {
        String current = System.getenv("DEPRUDDER_" + suffix);
        return current != null ? current : System.getenv("DEVSKIPPER_" + suffix);
    }

    static void removeKeys(Map<String,String> env) {
        // Windows can expose mixed-case names in the child process environment.
        env.keySet().removeIf(name -> switch (name.toUpperCase(Locale.ROOT)) {
            case "DEPRUDDER_SYNC_KEY", "DEVSKIPPER_SYNC_KEY",
                 "DEPRUDDER_BASELINE_KEY", "DEVSKIPPER_BASELINE_KEY" -> true;
            default -> false;
        });
    }
}
