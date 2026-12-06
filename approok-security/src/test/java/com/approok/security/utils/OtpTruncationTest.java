package com.approok.security.utils;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.junit.jupiter.api.Assertions.assertEquals;

class OtpTruncationTest {
    @ParameterizedTest
    @CsvSource({
        "0, 000000",
        "99999, 099999",
        "100000, 100000",
        "1000042, 000042"
    })
    void formatsLastSixDigitsWithLeadingZeros(int value, String expected) {
        // A final hex digit of zero selects the first four bytes of this synthetic hash.
        String hash = HexFormat.of().toHexDigits(value) + "0".repeat(32);
        assertEquals(expected, UtilOTP.truncateHash(hash.getBytes(StandardCharsets.US_ASCII)));
    }

    @ParameterizedTest
    @CsvSource({
        "000042, true",
        "000-042, true",
        "100042, false",
        "000043, false",
        "42, false",
        "００００４２, false"
    })
    void comparesTheCompleteCodeIncludingLeadingZeros(String submitted, boolean matches) {
        assertEquals(matches, UtilOTP.matchesCode("000042", submitted));
    }
}
