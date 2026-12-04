package examples;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.nio.file.Paths;

/** Example class loader that defines a Java class from bytecode stored in a local file. */
public class WiClassLoader extends ClassLoader {

	/** Creates a class loader with default field values. */
	public WiClassLoader() {
	}

	/**
	 * Defines a class from a local bytecode file. Use a fresh loader if defining the same binary
	 * name again. A read failure after opening the file is printed and can leave partial bytes.
	 *
	 * @param name path to the class file
	 * @param className binary name of the expected class
	 * @return defined class
	 * @throws FileNotFoundException if the file could not be opened
	 * @throws LinkageError if the bytes cannot define the class in this loader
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
