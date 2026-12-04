package com.approok.test.pdf.generator;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;

import org.apache.pdfbox.pdmodel.PDDocument;

/**
 * PDFBox document with an assigned local output path. Add pages and close any page content
 * streams before saving. Use try-with-resources to release the document after saving.
 *
 * {@snippet :
 * import java.nio.file.Path;
 * import org.apache.pdfbox.pdmodel.PDPage;
 * import com.approok.test.pdf.generator.PdfDocument;
 *
 * try (PdfDocument document = PdfDocument.newInstance(Path.of("example.pdf"))) {
 *     document.addPage(new PDPage());
 *     document.save();
 * }
 * }
 */
public class PdfDocument extends PDDocument {

	/** Creates a pdf document with default field values. */
	public PdfDocument() {
	}

	private Path path;

	/**
	 * Creates an empty document with the supplied destination. The caller owns the document.
	 *
	 * @param path destination used when saving
	 * @return new open document
	 */
	public static PdfDocument newInstance(Path path) {
		PdfDocument pdDocument = new PdfDocument();
		pdDocument.setPath(path);
		return pdDocument;
	}


	/**
	 * Writes the open document to the current output path.
	 *
	 * @throws IOException if the document cannot be written
	 */
	public void save() throws IOException {
		super.save(new File(getPath().toString()));
	}
	

	@Override
	public void close() throws IOException {
		super.close();
	}


	/**
	 * Returns the current destination.
	 *
	 * @return output path, or {@code null} before assignment
	 */
	public Path getPath() {
		return path;
	}


	/**
	 * Sets the destination for the next save. Assign a non-null path before saving.
	 *
	 * @param path destination file path
	 */
	public void setPath(Path path) {
		this.path = path;
	}

}
