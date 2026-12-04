package com.approok.test.pdf.generator;

import java.io.IOException;
import java.nio.file.Path;

import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts.FontName;

/** Generates a synthetic one-page PDF for use with the PDF examples. */
public class PdfScriber {

	/** Creates the PDF generator example. */
	public PdfScriber() {
	}

	/** Writes the synthetic sample to the indicated path. */
	public static void main(String[] args) {
		if (args.length != 1) {
			throw new IllegalArgumentException("Usage: PdfScriber <output-pdf>");
		}
		try (PdfDocument document = PdfDocument.newInstance(Path.of(args[0]))) {
			PDPage page = new PDPage();
			document.addPage(page);
			try (PDPageContentStream content = new PDPageContentStream(document, page)) {
				content.setFont(new PDType1Font(FontName.HELVETICA), 12);
				content.beginText();
				content.newLineAtOffset(10, page.getMediaBox().getHeight() - 30);
				content.showText("AppRook synthetic sample");
				content.endText();
			}
			document.save();
		} catch (IOException e) {
			throw new IllegalStateException("Unable to write the sample PDF", e);
		}
	}
}
