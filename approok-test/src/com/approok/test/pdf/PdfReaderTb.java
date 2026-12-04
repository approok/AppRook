package com.approok.test.pdf;

import java.io.File;
import java.io.IOException;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;

/** Extracts text from a caller-supplied sample PDF using PDFBox. */
public class PdfReaderTb {

	/** Creates the PDFBox reader example. */
	public PdfReaderTb() {
	}

	/** Prints up to 100 lines from the supplied sample PDF. */
	public static void main(String[] args) {
		if (args.length != 1) {
			throw new IllegalArgumentException("Usage: PdfReaderTb <sample-pdf>");
		}
		try (PDDocument document = Loader.loadPDF(new File(args[0]))) {
			PDFTextStripper stripper = new PDFTextStripper();
			stripper.setSortByPosition(true);
			stripper.getText(document).lines().limit(100).forEach(System.out::println);
		} catch (IOException e) {
			throw new IllegalStateException("Unable to read the sample PDF", e);
		}
	}
}
