package com.approok.cipher.app;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Base64;

import com.approok.security.Cipher;
import com.approok.security.CipherOptions;
import com.approok.security.utils.Util;

/**
 * Holds the cipher used by the interactive command-line tool. Configure or inject a cipher
 * before starting a console session that uses RSA. Each session uses process-wide standard input
 * and output, so use a single session at a time.
 *
 * {@snippet :
 * import com.approok.cipher.app.CipherInitializer;
 * import com.approok.security.CipherOptions;
 *
 * CipherInitializer tool = new CipherInitializer();
 * tool.initCipher(CipherOptions.defaultCipherOptions());
 * }
 */
public class CipherInitializer {

	private Cipher cipher;
	BufferedReader mReader;

	/** Creates a console tool with no cipher assigned. */
	public CipherInitializer() {

	}

	/**
	 * Creates and installs a fresh cipher with the configured algorithm and transformation.
	 * Legacy initialization exceptions are printed to standard error. A cipher can remain assigned
	 * after a legacy initialization failure.
	 *
	 * @param cipherOptions settings supplying the algorithm and transformation
	 * @throws IllegalArgumentException if an explicit transformation cannot be initialized
	 */
	public void initCipher(CipherOptions cipherOptions) {
		if (cipherOptions != null && cipherOptions.isUseConfiguredTransformation()) {
			setCipher(new Cipher().init(cipherOptions, false));
			return;
		}
		try {
			setCipher(new Cipher());
			getCipher().init(cipherOptions, false);
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Returns the cipher currently assigned to the tool.
	 *
	 * @return the assigned cipher, or {@code null} before assignment or after clearing it
	 */
	public Cipher getCipher() {
		return cipher;
	}

	/**
	 * Replaces the cipher reference without initializing it. Supply an initialized instance
	 * before starting an RSA operation.
	 *
	 * @param cipher the cipher to use, or {@code null} to clear the reference
	 */
	public void setCipher(Cipher cipher) {
		this.cipher = cipher;
	}

	/**
	 * Reads a selection and operation input from standard input and prints the result.
	 * RSA operations prompt for a key-file path. Base64 encodes bytes and MD5 produces a digest.
	 * The method blocks for console input, including a final line after a completed operation,
	 * and leaves the process streams open. Operation exceptions are printed to standard error.
	 */
	public void startCycle() {
		try {
			mReader = new BufferedReader(new InputStreamReader(System.in));
			System.out.println("----- WiLbas Cipher Tool for Sensitive Data -----");
			Integer ops1 = 0;
			Integer ops2 = 0;
			try {
				String inOps = readOps();
				ops1 = Integer.valueOf(inOps.split(":")[0]);
				ops2 = Integer.valueOf(inOps.split(":")[1]);
			} catch (Exception e) {
				System.err.println("Invalid Operation !");
				startCycle();
			}

			switch (ops1) {
			case 1: {

				switch (ops2) {
				case 1: {
					System.out.println("Enter the data you want to encrypt :");
					String data = mReader.readLine();
					System.out.println(new String(Base64.getEncoder().encode(data.getBytes())));
					break;
				}
				case 2: {
					PublicKey publicKey;
					try {
						publicKey = getPublicKey();
						System.out.println("Enter the data you want to encrypt :");
						String data = mReader.readLine();

						byte[] testData = data.getBytes();
						byte[] enData = getCipher().encryptWithPublicKey(testData, publicKey);
						System.out.println("Encrypted Data :");
						System.out.println(new String(Base64.getEncoder().encode(enData)));
					} catch (Exception e) {
						e.printStackTrace();
					}
					break;
				}
				case 3: {
					System.out.println("Enter the data you want to encrypt :");
					String data = mReader.readLine();
					System.out.println(Util.generateMD5(data));
					break;
				}
				default:
					System.err.println("Invalid Operation !");
					startCycle();

				}
				break;
			}
			case 2:
				
				switch (ops2) {				
				case 2: {
					PrivateKey privateKey;
					try {
						privateKey = getPrivateKey();
						System.out.println("Enter the data you want to decrypt :");
						String data = mReader.readLine();
						
						byte[] dataBase64 = Base64.getDecoder().decode(data.getBytes());
						byte[] enData = getCipher().decryptWithPrivateKey(dataBase64, privateKey);
						
						System.out.println("Decrypted Data :");
						System.out.println(new String(enData));
					} catch (Exception e) {
						e.printStackTrace();
					}
					break;
				}
				default:
					System.err.println("Invalid Operation !");
					startCycle();
				}
				
			break;
			default:
				System.err.println("Invalid Operation !");
				startCycle();

			}

			mReader.readLine();

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Reads a key-file path from the console and loads an RSA public key.
	 *
	 * @return the loaded RSA public key
	 * @throws Exception if the path cannot be read or the file cannot be parsed
	 */
	private PublicKey getPublicKey() throws Exception {
		try {
			System.out.println("Enter the path of the public key file ");
			System.out.println("Public Key File Path :");
			PublicKey publicKey = Cipher.publicKeyFromFile(new File(mReader.readLine()), "RSA");
			return publicKey;
		} catch (Exception e) {
			throw e;
		}
	}
	
	/**
	 * Reads a key-file path from the console and loads an RSA private key.
	 *
	 * @return the loaded RSA private key
	 * @throws Exception if the path cannot be read or the file cannot be parsed
	 */
	private PrivateKey getPrivateKey() throws Exception {
		try {
			System.out.println("Enter the path of the private key file ");
			System.out.println("Private Key File Path :");
			PrivateKey privateKey = Cipher.privateKeyFromFile(new File(mReader.readLine()),"RSA");
			return privateKey;
		} catch (Exception e) {
			throw e;
		}
	}
	
	

	/**
	 * Prompts for the operation and its mode in separate input lines.
	 *
	 * @return the two selections separated by a colon
	 * @throws Exception if reading input fails
	 */
	private String readOps() throws Exception {
		try {
			System.out.println("Select the desired operation :");
			System.out.println("[1] : Encryt Data  ");
			System.out.println("[2] : Decrypt Data ");
			System.out.println("[3] : Exit ");

			String ops = "0";

			ops = mReader.readLine();

			System.out.println("Select encryption method :");
			System.out.println("[1] : Base64  ");
			System.out.println("[2] : RSA Public Key ");
			System.out.println("[3] : MD5");
			System.out.println("[4] : Exit ");
			return ops + ":" + mReader.readLine();

		} catch (Exception e) {
			throw e;
		}

	}
}
