package com.approok.cipher.app;

import com.approok.core.json.JsonObject;
import com.approok.core.utils.FileUtil;
import com.approok.security.CipherOptions;

/**
 * Command-line entry point for the interactive cipher tool. Start it from a directory containing
 * {@code configs/config.json} with a {@code cipherOptions} object.
 */
public class CipherApp {

	/** Creates the entry point holder for the interactive cipher application. */
	public CipherApp() {
	}

	/**
	 * Reads cipher settings from the working directory and starts one interactive operation.
	 * Startup exceptions are printed to standard error.
	 *
	 * @param args command-line arguments, which are ignored
	 */
	public static void main(String[] args) {

		try {

			JsonObject config = new JsonObject(FileUtil.readFileAsString("configs/config.json"));

			CipherOptions cipherOptions = CipherOptions.of(config.getJsonObject("cipherOptions"));

			CipherInitializer cipherInitializer = new CipherInitializer();
			cipherInitializer.initCipher(cipherOptions);

			 cipherInitializer.startCycle();

			/*PublicKey publicKey = Cipher.publicKeyFromFile(new File("resources/certs/wilabs_test.pub"), "RSA");
			PrivateKey privateKey = Cipher.privateKeyFromFile(new File("resources/certs/wilabs_test.pkcs8"), "RSA");

			byte[] testData = Files.readAllBytes(Paths.get("resources/data/d1.xlsx"));
			byte[] enData = cipherInitializer.getCipher().encryptWithPublicKey(testData, publicKey);

			FileOutputStream outputStream = new FileOutputStream("resources/data/d2.xlsx");

			outputStream.write(enData);

			outputStream.close();

			byte[] deData = cipherInitializer.getCipher().decryptWithPrivateKey(enData, privateKey);

			System.out.println(testData.length);
			System.out.println(enData.length);*/

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

}
