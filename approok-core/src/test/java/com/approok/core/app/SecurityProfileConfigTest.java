package com.approok.core.app;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertSame;

@SuppressWarnings("deprecation")
class SecurityProfileConfigTest {
    @Test
    void modernViewReadsAndWritesTheOriginalJavaProfileSelection() throws Exception {
        var profileType = assertDoesNotThrow(() -> Class.forName("com.approok.core.app.SecurityProfile"),
                "the Java configuration must expose the security profile type");
        var development = profileType.getField("DEVELOPMENT").get(null);
        var legacyProfile = profileType.getField("LEGACY").get(null);
        var setProfile = WiLabsConfig.class.getMethod("setSecurityProfile", profileType);
        var getProfile = WiLabsConfig.class.getMethod("getSecurityProfile");

        var legacy = WiLabsConfig.defaultConfig();
        var view = AppRookConfig.fromLegacy(legacy);
        setProfile.invoke(legacy, development);
        assertSame(development, getProfile.invoke(view));

        setProfile.invoke(view, legacyProfile);
        assertSame(legacyProfile, getProfile.invoke(legacy));
    }
}
