package com.approok.bench;

import java.util.LinkedHashMap;
import java.util.Map;

/** Minimal {@code --key=value} parser. Every value used is echoed into the result file. */
final class Args {
    private final Map<String, String> values = new LinkedHashMap<>();
    private final Map<String, String> used = new LinkedHashMap<>();

    Args(String[] args, int from) {
        for (int i = from; i < args.length; i++) {
            String a = args[i];
            if (!a.startsWith("--")) throw new IllegalArgumentException("Expected --key=value, got " + a);
            int eq = a.indexOf('=');
            if (eq < 0) values.put(a.substring(2), "true");
            else values.put(a.substring(2, eq), a.substring(eq + 1));
        }
    }

    String str(String key, String def) {
        String v = values.getOrDefault(key, def);
        if (v == null) throw new IllegalArgumentException("Missing --" + key);
        used.put(key, v);
        return v;
    }

    String str(String key) { return str(key, null); }
    int integer(String key, int def) { return Integer.parseInt(str(key, Integer.toString(def))); }
    long lng(String key, long def) { return Long.parseLong(str(key, Long.toString(def))); }
    boolean bool(String key, boolean def) { return Boolean.parseBoolean(str(key, Boolean.toString(def))); }
    boolean has(String key) { return values.containsKey(key); }

    /** Parameters actually read, for the result file. */
    Map<String, String> used() { return used; }

    void rejectUnknown() {
        for (String k : values.keySet()) {
            if (!used.containsKey(k)) throw new IllegalArgumentException("Unknown option --" + k);
        }
    }
}
