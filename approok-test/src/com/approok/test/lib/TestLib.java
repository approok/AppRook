package com.approok.test.lib;

/** Sample class used to demonstrate reflection after dynamic loading. */
public class TestLib {

	/** Creates a test lib with default field values. */
	public TestLib() {
	}

	
	/**
	 * Prints and returns the example name.
	 *
	 * @param a sample argument, which is ignored
	 * @return {@code "TestLib"}
	 */
	public String getName(String a) {
		
		System.out.println("Name is TestLib");
		return "TestLib";
	}
}
