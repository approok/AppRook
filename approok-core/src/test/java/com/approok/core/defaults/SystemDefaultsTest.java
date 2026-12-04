package com.approok.core.defaults;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class SystemDefaultsTest {
    @Test
    void preservesTheTokenValidationEventBusAddress() {
        assertEquals("eba-auth-token-validate", SystemDefaults.DEFAULT_SERVICE_AUTH_VALIDATE_ANNOUNCE_ADDRESS);
    }
}
