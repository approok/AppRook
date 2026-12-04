package com.approok.test.lib;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Manual loader for defining a class from local bytecode. */
public class WiClassLoader extends ClassLoader {

	/** Creates a class loader with default field values. */
	public WiClassLoader() {
	}

	/**
	 * Reads a bytecode file and defines the supplied binary class name in this loader. A read
	 * error after opening the file is printed and may leave partial bytes for definition.
	 *
	 * @param name path to the class file
	 * @param className binary name to define
	 * @return defined class
	 * @throws java.io.FileNotFoundException if the file cannot be opened
	 * @throws LinkageError if the class definition is invalid or already present
	 * @throws ClassNotFoundException the requested class cannot be found
	 */
	public Class loadClass(String name, String className) throws ClassNotFoundException, FileNotFoundException {

		byte[] b = loadClassFromFile(Paths.get(name));

		return defineClass(className, b, 0, b.length);

	}

	private byte[] loadClassFromFile(Path file) throws FileNotFoundException {

		InputStream inputStream = new FileInputStream(file.toFile());
		byte[] buffer;
		ByteArrayOutputStream byteStream = new ByteArrayOutputStream();
		int nextValue = 0;
		try {
			while ((nextValue = inputStream.read()) != -1) {
				byteStream.write(nextValue);
			}
		} catch (IOException e) {
			e.printStackTrace();
		}
		buffer = byteStream.toByteArray();
		return buffer;

	}

}
