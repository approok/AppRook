package examples;

import com.approok.security.utils.UtilOTP;

/** Calculates a time-based one-time password with a temporary enrollment key. */
public class Test2fa {

	/** Creates the OTP example. */
	public Test2fa() {
	}

	/**
	 * Generates a throwaway key and checks that the current code has six digits.
	 *
	 * @param args command-line arguments
	 * @throws Exception if the code cannot be calculated
	 */
	public static void main(String[] args) throws Exception {
		String code = getOTPCode(generateSecretKey());
		if (!code.matches("[0-9]{6}")) {
			throw new IllegalStateException("Expected a six-digit time-based one-time password.");
		}
		System.out.println("Generated a six-digit time-based one-time password.");
	}

	/** {@return a new Base32-encoded enrollment key} */
	public static String generateSecretKey() {
		return UtilOTP.generateSecretKey();
	}

	/**
	 * Computes the current six-digit code for an enrollment key.
	 *
	 * @param secret Base32-encoded enrollment key
	 * @return the current code
	 * @throws Exception if the code cannot be calculated
	 */
	public static String getOTPCode(String secret) throws Exception {
		return UtilOTP.getOTPCode(secret);
	}
}
