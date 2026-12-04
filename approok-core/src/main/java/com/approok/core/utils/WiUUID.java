package com.approok.core.utils;

import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Random;
import java.util.UUID;

/**
 * Provides identifier generation and hexadecimal rendering. Use {@link #randomUUID()}
 * for a standard random UUID. The time-based helper combines a local clock reading
 * with random bits.
 */
public class WiUUID {

	/** Creates a helper for generating UUID values. */
	public WiUUID() {
	}

	/** {@return an identifier with time-derived high bits and a random low portion} */
	public static UUID timeBasedUUID() {

		long most64SigBits = get64MostSignificantBits();
		long least64SigBits = get64LeastSignificantBits();

		return new UUID(most64SigBits, least64SigBits);
	}

	/** {@return a standard random UUID} */
	public static UUID randomUUID() {
		return UUID.randomUUID();
	}

	/** {@return a lowercase hexadecimal SHA-256 digest of a random UUID, or null if generation fails} */
	public static String getUniqKey() {
		try {
			MessageDigest salt = MessageDigest.getInstance("SHA-256");
			salt.update(UUID.randomUUID().toString().getBytes("UTF-8"));
			return toHex(salt.digest());
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}

	}

	/**
	 * Renders each byte as two lowercase hexadecimal digits.
	 * @param bytes bytes to render
	 * @return concatenated hexadecimal digits
	 */
	public static String toHex(byte[] bytes) {
		StringBuilder result = new StringBuilder();
		for (byte aByte : bytes) {
			result.append(String.format("%02x", aByte));
		}
		return result.toString();
	}

	   private static long get64MostSignificantBits() {
	        LocalDateTime start = LocalDateTime.of(1582, 10, 15, 0, 0, 0);
	        Duration duration = Duration.between(start, LocalDateTime.now());
	        long seconds = duration.getSeconds();
	        long nanos = duration.getNano();
	        long timeForUuidIn100Nanos = seconds * 10000000 + nanos * 100;
	        long least12SignificatBitOfTime = (timeForUuidIn100Nanos & 0x000000000000FFFFL) >> 4;
	        long version = 1 << 12;
	        return (timeForUuidIn100Nanos & 0xFFFFFFFFFFFF0000L) + version + least12SignificatBitOfTime;
	    }

	    private static long get64LeastSignificantBits() {
	        Random random = new Random();
	        long random63BitLong = random.nextLong() & 0x3FFFFFFFFFFFFFFFL;
	        long variant3BitFlag = 0x8000000000000000L;
	        return random63BitLong + variant3BitFlag;
	    }

}
