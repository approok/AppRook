package com.approok.examples.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;

import com.approok.security.utils.UtilOTP;

/** Generates and verifies time-based one-time passwords with AppRook's OTP utility. */
public final class TotpExample {
    private static final int STEP_SECONDS = 30;

    private TotpExample() {
    }

    /**
     * Generates a secret and a six-digit code, then verifies the generated code and a
     * deliberately different six-digit code in the same time step.
     *
     * @param args unused command-line arguments
     * @throws Exception if AppRook cannot generate a code or either verification check fails
     */
    public static void main(String[] args) throws Exception {
        String secret = UtilOTP.generateSecretKey();
        for (int attempt = 0; attempt < 3; attempt++) {
            long step = currentStep();
            String correct = UtilOTP.getOTPCode(secret);
            if (!correct.matches("[0-9]{6}")) {
                throw new IllegalStateException("Expected a six-digit TOTP code");
            }
            int differentDigit = (correct.charAt(5) - '0' + 1) % 10;
            String incorrect = correct.substring(0, 5) + differentDigit;

            boolean correctAccepted = verify(secret, correct);
            boolean incorrectAccepted = verify(secret, incorrect);
            // If any lookup crossed a time-step boundary, generate a fresh code and repeat both checks.
            if (currentStep() != step) {
                continue;
            }
            if (!correctAccepted) {
                throw new IllegalStateException("Verification rejected the generated TOTP code");
            }
            if (incorrectAccepted) {
                throw new IllegalStateException("Verification accepted the deliberately incorrect code");
            }

            System.out.println("Generated a six-digit TOTP code");
            System.out.println("Correct TOTP code accepted");
            System.out.println("Incorrect TOTP code rejected");
            return;
        }
        throw new IllegalStateException("Could not complete both checks in the same TOTP time step");
    }

    private static long currentStep() {
        return Instant.now().getEpochSecond() / STEP_SECONDS;
    }

    private static boolean verify(String secret, String submitted) throws Exception {
        String expected = UtilOTP.getOTPCode(secret);
        return MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                submitted.getBytes(StandardCharsets.US_ASCII));
    }
}
