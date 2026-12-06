package com.approok.security.utils;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.imageio.ImageIO;

import org.apache.commons.codec.binary.Base32;
import org.apache.commons.codec.binary.Hex;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

/**
 * Creates enrollment data and computes time-based one-time passwords for the login flow.
 * Handle enrollment secrets as credentials and keep them out of logs.
 * @author muharrem ugurelli
 */
public class UtilOTP {

	/** Creates an util OTP with default field values. */
	public UtilOTP() {
	}

	/**
	 * Generate 20 bytes long base32 secret key
	 *
	 * @return newly generated one-time password secret
	 */
	public static String generateSecretKey() {
		SecureRandom random = new SecureRandom();
		byte[] bytes = new byte[20];
		random.nextBytes(bytes);
		Base32 base32 = new Base32();
		return base32.encodeToString(bytes);
	}

	static String truncateHash(byte[] hash) {
		String hashString = new String(hash);
		int offset = Integer.parseInt(hashString.substring(hashString.length() - 1, hashString.length()), 16);

		String truncatedHash = hashString.substring(offset * 2, offset * 2 + 8);

		int val = Integer.parseUnsignedInt(truncatedHash, 16) & 0x7FFFFFFF;

		return String.format(Locale.ROOT, "%06d", val % 1_000_000);
	}

	private static byte[] hmacSha1(byte[] value, byte[] keyBytes) {
		SecretKeySpec signKey = new SecretKeySpec(keyBytes, "HmacSHA1");
		try {
			Mac mac = Mac.getInstance("HmacSHA1");

			mac.init(signKey);

			byte[] rawHmac = mac.doFinal(value);

			return new Hex().encode(rawHmac);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	/**
	 * Computes the one-time password for the current 30-second time step.
	 *
	 * @param secret Base32-encoded secret key
	 * @return exactly six ASCII digits, including any leading zeros
	 * @throws Exception if the secret is missing or the code cannot be computed
	 */
	public static String getOTPCode(String secret) throws Exception {
		if (secret == null || secret == "") {
			throw new Exception("Secret key does not exist.");
		}
		long value = new Date().getTime() / TimeUnit.SECONDS.toMillis(30);

		Base32 base = new Base32();
		byte[] key = base.decode(secret);

		byte[] data = new byte[8];
		for (int i = 8; i-- > 0; value >>>= 8) {
			data[i] = (byte) value;
		}

		byte[] hash = hmacSha1(data, key);

		return truncateHash(hash);
	}

	/**
	 * Compares the generated code with the submitted code after removing separator dashes.
	 * @param expectedCode six-digit generated code
	 * @param submittedCode code supplied by the user
	 * @return whether the codes match
	 */
	public static boolean matchesCode(String expectedCode, String submittedCode) {
		return MessageDigest.isEqual(expectedCode.getBytes(StandardCharsets.UTF_8),
				submittedCode.replace("-", "").getBytes(StandardCharsets.UTF_8));
	}

	/**
	 * Renders an enrollment URI as a QR image on the calling thread. Treat the result as
	 * sensitive because it contains the supplied enrollment data.
	 * @param key enrollment URI
	 * @return image bytes
	 * @throws Exception if image generation fails
	 */
	public static byte[] generateQRCode(String key) throws Exception {
		QRCodeWriter barcodeWriter = new QRCodeWriter();
		BitMatrix bitMatrix = barcodeWriter.encode(key, BarcodeFormat.QR_CODE, 200, 200);
		ByteArrayOutputStream arrayOutputStream = new ByteArrayOutputStream();
		try {
			ImageIO.write(MatrixToImageWriter.toBufferedImage(bitMatrix), "png", arrayOutputStream);
			return arrayOutputStream.toByteArray();
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}
}
