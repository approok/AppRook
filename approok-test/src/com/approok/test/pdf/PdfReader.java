package com.approok.test.pdf;

import java.io.File;

/** Reads a caller-supplied sample PDF using the legacy diagnostic parser. */
public class PdfReader {

	/** Creates the PDF reader example. */
	public PdfReader() {
	}

	/** Prints the extracted text from the supplied sample PDF. */
	public static void main(String[] args) {
		if (args.length != 1) {
			throw new IllegalArgumentException("Usage: PdfReader <sample-pdf>");
		}
		try {
			TBParser parser = new TBParser(new File(args[0]));
			parser.init();
			parser.parse(result -> {
				if (result.failed()) {
					throw new IllegalStateException("Unable to parse the sample PDF", result.cause());
				}
			});
		} catch (Exception e) {
			throw new IllegalStateException("Unable to read the sample PDF", e);
		}
	}
}
