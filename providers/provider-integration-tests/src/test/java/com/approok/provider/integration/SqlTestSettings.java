package com.approok.provider.integration;

import java.util.Locale;
import java.util.function.Function;

/** Resolves live SQL fixture settings with compatibility for the former configuration names. */
final class SqlTestSettings {
    static final String ENVIRONMENT_PREFIX = "APPROOK_IT_";
    static final SqlTestSettings SYSTEM = new SqlTestSettings(System::getProperty, System::getenv);

    private static final String PROPERTY_PREFIX = "approok.it.";
    private static final String LEGACY_PROPERTY_PREFIX = "wilabs.it.";
    private static final String LEGACY_ENVIRONMENT_PREFIX = "WILABS_IT_";

    private final Function<String, String> property;
    private final Function<String, String> environment;

    SqlTestSettings(Function<String, String> property, Function<String, String> environment) {
        this.property = property;
        this.environment = environment;
    }

    String mode() {
        return property("mode", "docker");
    }

    boolean acceptsMssqlLicense() {
        return Boolean.parseBoolean(property("acceptMssqlLicense", "false"));
    }

    String environment(String suffix) {
        String value = environment.apply(ENVIRONMENT_PREFIX + suffix);
        return value != null ? value : environment.apply(LEGACY_ENVIRONMENT_PREFIX + suffix);
    }

    String image(String engine, String defaultImage) {
        String propertySuffix = engine.toLowerCase(Locale.ROOT) + ".image";
        String environmentSuffix = engine + "_IMAGE";
        String value = property.apply(PROPERTY_PREFIX + propertySuffix);
        if (value != null) return value;
        value = environment.apply(ENVIRONMENT_PREFIX + environmentSuffix);
        if (value != null && !value.isBlank()) return value;
        value = property.apply(LEGACY_PROPERTY_PREFIX + propertySuffix);
        if (value != null) return value;
        value = environment.apply(LEGACY_ENVIRONMENT_PREFIX + environmentSuffix);
        return value != null && !value.isBlank() ? value : defaultImage;
    }

    private String property(String suffix, String defaultValue) {
        String value = property.apply(PROPERTY_PREFIX + suffix);
        if (value != null) return value;
        value = property.apply(LEGACY_PROPERTY_PREFIX + suffix);
        return value != null ? value : defaultValue;
    }
}
