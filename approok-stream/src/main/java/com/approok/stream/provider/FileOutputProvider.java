package com.approok.stream.provider;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

import com.approok.core.Arguments;
import com.approok.security.Cipher;

/**
 * Output provider for one file target. Use the factory to bind the destination to
 * an incoming or outgoing chain.
 * @author muhar
 */
public class FileOutputProvider extends AbstractOutputProvider {

	/**
	 * Creates a file output provider with the supplied cipher and chunk compression setting.
	 *
	 * @param cipher cipher for this operation
	 * @param compress chunk compression setting
	 */
	public FileOutputProvider(Cipher cipher,boolean compress) {
		super(cipher,compress);
	}

	private Path path;

	/**
	 * Creates a provider configured with one file target.
	 * @param output destination file path
	 * @param chainId transfer identifier
	 * @param cipher configured cipher, or null for an unencrypted transfer
	 * @param compress compression setting for the payload
	 * @return configured provider
	 * @throws Exception if the destination cannot be configured
	 */
	public static FileOutputProvider create(Path output,String chainId,Cipher cipher,boolean compress) throws Exception {
		try {
			Arguments.check(!Files.isDirectory(output), "The output parameter must be a file!");
			FileOutputProvider worker =new FileOutputProvider(cipher,compress);
			worker.outputs = new ArrayList<>();
			worker.outputs.add(new FileOutputTarget(output,chainId,compress));
			worker.setPath(output);
			return worker;
		} catch (Exception e) {
			throw e;
		}
	} 

	/** {@return the path} */
	public Path getPath() {
		return path;
	}

	/**
	 * Sets the path.
	 *
	 * @param path new path
	 */
	public void setPath(Path path) {
		this.path = path;
	}

}
