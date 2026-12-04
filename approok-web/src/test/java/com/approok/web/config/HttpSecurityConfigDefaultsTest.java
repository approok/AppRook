package com.approok.web.config;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.approok.core.defaults.SystemDefaults;
import com.approok.security.AuthOptions;
import org.junit.jupiter.api.Test;

class HttpSecurityConfigDefaultsTest {
    @Test
    void webAndAuthUseTheSharedTokenValidationAddressByDefault() {
        String expected = SystemDefaults.DEFAULT_SERVICE_AUTH_VALIDATE_ANNOUNCE_ADDRESS;

        assertAll(
                () -> assertEquals(expected, new HttpSecurityConfig().getAuthTokenValidationAnnounceAddress()),
                () -> assertEquals(expected, new AuthOptions().getTokenValidationAddress()));
    }
}
