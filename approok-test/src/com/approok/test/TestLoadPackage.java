package com.approok.test;

import java.lang.reflect.Method;

import com.approok.test.lib.TestClassLoader;

/**
 * Demonstrates loading an example class from a local file and inspecting its methods with reflection.
 */
public class TestLoadPackage {

	/** Creates a test load package with default field values. */
	public TestLoadPackage() {
	}
	
	/**
	 * Runs the example against its configured class file path.
	 *
	 * @param args command-line arguments, which are ignored
	 */
	public static void main(String[] args) {
		
		TestClassLoader classLoader= new TestClassLoader();
		classLoader.loadClass();
		
	}

}
