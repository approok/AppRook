package com.approok.test.pdf;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.apache.commons.lang3.math.NumberUtils;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.pdfbox.io.RandomAccessReadBufferedFile;
import org.apache.pdfbox.pdfparser.PDFParser;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;

/**
 * Base for manual parsers that extract fields from PDF templates. With the default constructor
 * variant, call {@link #init()} once to extract text and close the source document, then call
 * {@link #parse(Handler)}. Keep each parser on one thread because it stores mutable extraction state.
 */
public abstract class AbstractPdfParser {

	private String[] rawData;
	private String[] rawDataGrp;
	private PDFTextStripper pdfTextStripper;
	private PDFTextStripper pdfTextStripperGrp;
	private PDDocument document;

	/**
	 * Reads prepared text using the subclass's template. Successful tax parsers deliver a JSON
	 * object through the handler. Prepare the parser with {@link #init()} first.
	 *
	 * @param handler receives a parsed result or a reported exception
	 */
	public abstract void parse(Handler<AsyncResult<JsonObject>> handler);

	/**
	 * Opens a document and prepares both plain and position-aware extraction. Opening exceptions
	 * are printed and can leave the parser without a document.
	 *
	 * @param file local PDF source
	 */
	public AbstractPdfParser(File file) {
		try {
			RandomAccessReadBufferedFile f = new RandomAccessReadBufferedFile(file);
			PDFParser pp = new PDFParser(f);
			this.document = pp.parse();
			pdfTextStripper = new PDFTextStripper();
			pdfTextStripper.setSortByPosition(true);
			pdfTextStripper.setAverageCharTolerance(10);
			pdfTextStripper.setLineSeparator(System.lineSeparator());

			pdfTextStripperGrp = new PDFTextStripper() {
				boolean newLine = true;

				@Override
				protected void startPage(PDPage page) throws IOException {
					super.startPage(page);
				}

				@Override
				protected void writeString(String text, List<TextPosition> textPositions) throws IOException {
					TextPosition firstProsition = textPositions.get(0);
					if (newLine) {
						writeString(String.format("_Y#%s#Y_", firstProsition.getYDirAdj()));
						newLine = false;
					}
					writeString(String.format("_S#%s#S_", firstProsition.getXDirAdj()));
					super.writeString(text, textPositions);
					writeString(String.format("_E#%s#E_",
							textPositions.get(textPositions.size() - 1).getXDirAdj() + +textPositions.get(textPositions.size() - 1).getWidth()));
					writeString("#w#");
				}

				@Override
				protected void writeLineSeparator() throws IOException {
					newLine = true;
					super.writeLineSeparator();
				}

			};
			pdfTextStripperGrp.setSortByPosition(true);
			pdfTextStripperGrp.setLineSeparator(System.lineSeparator());

		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	/**
	 * Extracts immediately with the supplied stripper and splits the resulting text on spaces.
	 * The document is closed after successful extraction. Exceptions are printed to standard error.
	 *
	 * @param file local PDF source
	 * @param textStripper PDFBox text extractor to use
	 */
	public AbstractPdfParser(File file, PDFTextStripper textStripper) {
		try {
			this.pdfTextStripper = textStripper;
			RandomAccessReadBufferedFile f = new RandomAccessReadBufferedFile(file);
			PDFParser pp = new PDFParser(f);
			PDDocument d = pp.parse();
			String stringData = textStripper.getText(d);
			rawData = stringData.split(" ");
			d.close();
			System.gc();
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	/**
	 * Extracts plain and position-aware lines, replaces the cached arrays, and closes the source
	 * document after both extractions succeed.
	 *
	 * @throws Exception if extraction or document closure fails
	 */
	public void init() throws Exception {

		String stringData = pdfTextStripper.getText(document);
		stringData = pdfTextStripper.getText(document);
		rawData = stringData.split(System.lineSeparator());
		
		String stringDataGrp = pdfTextStripperGrp.getText(document);
		rawDataGrp = stringDataGrp.split(System.lineSeparator());
		
		stringData = null;
		stringDataGrp = null;
		
		document.close();
		System.gc();

	}

	/**
	 * Groups prepared text fragments into rows and maps values to column headers by horizontal
	 * position. Call after {@link #init()} and supply indexes for the expected template.
	 *
	 * @param startLine inclusive zero-based initial line
	 * @param endLine exclusive ending line, or {@code -1} to detect a layout change
	 * @param headerLineCount number of initial lines to read as headers when custom headers are absent
	 * @param minRowDistance vertical distance in PDF text coordinates beyond which a new row starts
	 * @param defHeaders caller-supplied column names, or {@code null} to read headers from the document
	 * @return object containing the headers, row items, and detected ending line
	 */
	public JsonObject readTextColumnBasedTable(int startLine, int endLine, int headerLineCount, int minRowDistance, List<String> defHeaders) {

		List<String> headers = new ArrayList<>();
		List<JsonObject> rows = new ArrayList<>();
		List<Float> headrX = new ArrayList<>();
		int currentRow = -1;
		boolean tableEnd = false;
		float fitstCellX = -1;
		JsonObject row = null;
		boolean newRow = true;
		float rowY = -1;
		int detectedEndLine = endLine;
		boolean autoEnd = false;
		if (endLine == -1) {
			autoEnd = true;
			endLine = rawData.length - 1;
		}
		for (int i = startLine; i < endLine; i++) {
			String[] lineParts = rawDataGrp[i].split("#w#");
			// init headers
			if (defHeaders == null && i < startLine + headerLineCount) {

				if (i == startLine) {
					for (String linePart : lineParts) {
						if (linePart.length() > 0) {
							headrX.add(Float.valueOf(linePart.substring(linePart.indexOf("_S#") + 3, linePart.indexOf("#S_"))));
							headers.add(linePart.substring(linePart.indexOf("#S_") + 3, linePart.indexOf("_E#")));
						}
					}

				} else {
					for (String linePart : lineParts) {
						float x = Float.valueOf(linePart.substring(linePart.indexOf("_S#") + 3, linePart.indexOf("#S_")));
						int nearCol = headrX.indexOf(headrX.stream().min((a, b) -> Float.compare(Math.abs(a - x), Math.abs(b - x))).get());
						headers.set(nearCol, headers.get(nearCol) + " " + linePart.substring(linePart.indexOf("#S_") + 3, linePart.indexOf("_E#")));
					}
				} // end of init header
			} else {
				float ly = 0;
				currentRow++;
				int currentrowPart = -1;
				if (lineParts[0].startsWith("_Y#")) {
					ly = Float.valueOf(lineParts[0].substring(lineParts[0].indexOf("_Y#") + 3, lineParts[0].indexOf("#Y_")));
				} else {
					detectedEndLine = i;
					tableEnd = true;
					break;
				}

				newRow = ly - rowY > minRowDistance;

				rowY = ly;
				if (newRow) {
					row = new JsonObject();
					for (String header : headers) {
						row.put(header, "");
					}
				}

				if (headers.size() == 0 && defHeaders != null) {
					for (String header : defHeaders) {
						headers.add(header);
					}
				}

				for (String linePart : lineParts) {
					if (linePart.length() > 0 && headrX.size() < headers.size()) {
						float sx = Float.valueOf(linePart.substring(linePart.indexOf("_S#") + 3, linePart.indexOf("#S_")));
						float ex = Float.valueOf(linePart.substring(linePart.indexOf("_E#") + 3, linePart.indexOf("#E_")));

						Optional<Float> opSx = headrX.stream().filter(p -> Math.abs(p - sx) < 3).findFirst();
						Optional<Float> opEx = headrX.stream().filter(p -> Math.abs(p - ex) < 3).findFirst();

						Optional<Float> nearHx = headrX.stream().min((a, b) -> Float.compare(Math.abs(a - sx), Math.abs(b - sx)));
						String fval = linePart.substring(linePart.indexOf("#S_") + 3, linePart.indexOf("_E#")).replace(".", "").replace(",", ".");
						float val = NumberUtils.isParsable(fval)
								? ex
								: sx;

						if (opEx.isEmpty() && opSx.isEmpty()) {
							if (nearHx.isPresent()) {
								int nearIndex = headrX.indexOf(nearHx.get());
								if (nearHx.get() > val) {
									headrX.add(nearIndex, val);
								} else {
									headrX.add(nearIndex + 1, val);
								}
							} else {
								headrX.add(val);
							}
						}

					}
				}

				for (String linePart : lineParts) {
					if (linePart.length() > 0) {
						try {

							currentrowPart++;
							String fval = linePart.substring(linePart.indexOf("#S_") + 3, linePart.indexOf("_E#")).replace(".", "").replace(",", ".");
							float sx = Float.valueOf(linePart.substring(linePart.indexOf("_S#") + 3, linePart.indexOf("#S_")));
							float ex = Float.valueOf(linePart.substring(linePart.indexOf("_E#") + 3, linePart.indexOf("#E_")));
							float val = NumberUtils.isParsable(fval)
									? ex
									: sx;

							if (currentrowPart == 0) {
								if (currentRow == 0) {
									fitstCellX = val;
								}
								if (autoEnd) {
									if (val != fitstCellX && newRow) {
										tableEnd = true;
										detectedEndLine = i;
										break;
									}
								} else {
									if (!headrX.contains(val) && newRow) {
										tableEnd = true;
										detectedEndLine = i;
										break;
									}
								}

							}

							int nearCol = headrX.indexOf(headrX.stream().min((a, b) -> Float.compare(Math.abs(a - val), Math.abs(b - val))).get());
							row.put(headers.get(nearCol),
									row.getString(headers.get(nearCol), "") + " " + linePart.substring(linePart.indexOf("#S_") + 3, linePart.indexOf("_E#")));

							if (tableEnd) {
								break;
							}
						} catch (Exception e) {
							e.printStackTrace();
						}

					}
				}
				if (!tableEnd) {
					if (newRow) {
						rows.add(row);
					}

				} else {
					detectedEndLine = i;
					break;
				}

			}

		}
		return new JsonObject().put("headers", headers).put("items", rows).put("endLine", detectedEndLine);
	}

	/**
	 * Finds the first numeric value following a leading term.
	 *
	 * @param lineNum zero-based prepared line index
	 * @return label and normalized numeric text, or {@code null} if absent
	 */
	public Pair<String, String> getFirstTermNumericVal(int lineNum) {
		return getTermNumericVal(lineNum, 1, null);
	}

	/**
	 * Finds the first numeric value after processing the supplied prefix.
	 *
	 * @param lineNum zero-based prepared line index
	 * @param ignoreStarts optional prefix removed with {@link String#replaceFirst(String, String)} when the trimmed line starts with it
	 * @return label and normalized numeric text, or {@code null} if absent
	 */
	public Pair<String, String> getFirstTermNumericVal(int lineNum, String ignoreStarts) {
		return getTermNumericVal(lineNum, 1, ignoreStarts);
	}

	/**
	 * Finds the second numeric value. Use {@link #getTermNumericVal(int, int, String)} to select an ordinal.
	 *
	 * @param lineNum zero-based prepared line index
	 * @param targetNumericTerm unused ordinal in this overload
	 * @return label and normalized numeric text, or {@code null} if absent
	 */
	public Pair<String, String> getFirstTermNumericVal(int lineNum, int targetNumericTerm) {
		return getTermNumericVal(lineNum, 2, null);
	}

	/**
	 * Reads a numeric token following a leading term. Before checking a token it removes periods
	 * and changes commas to decimal points.
	 *
	 * @param lineNum zero-based prepared line index
	 * @param targetNumericTerm one-based ordinal among eligible numeric tokens
	 * @param ignoreStarts optional prefix removed when it matches the start of the trimmed line
	 * @return accumulated label and normalized numeric token, or {@code null} if no match is found
	 */
	public Pair<String, String> getTermNumericVal(int lineNum, int targetNumericTerm, String ignoreStarts) {
		String line = rawData[lineNum].trim();
		if (ignoreStarts != null && line.startsWith(ignoreStarts)) {
			line = line.replaceFirst(ignoreStarts, "");
		}
		String[] aw = line.split(" ");
		try {
			String key = "";
			int foundNumericTerm = 0;
			for (int i = 0; i < aw.length; i++) {
				String val = aw[i].replace(".", "").replace(",", ".");
				if (NumberUtils.isParsable(val) && i > 0) {
					foundNumericTerm++;
					if (targetNumericTerm == foundNumericTerm) {
						return Pair.of(key, val);
					} else {
						continue;
					}

				} else {
					key += aw[i] + " ";
				}

			}

		} catch (Exception e) {
			e.printStackTrace();
		}
		return null;

	}

	/**
	 * Collects selected text following each occurrence of a term in prepared input lines. A positive start line currently produces no matches.
	 *
	 * @param term substring to search for
	 * @param startLine starting line selector. Use zero to traverse the prepared lines
	 * @param after number of forward space searches before extraction
	 * @param get number of words to collect, or {@code -1} to use the available word count
	 * @param stopAt zero-based line index at which to stop after a match
	 * @return list of extracted fragments, or {@code null} if extraction throws
	 */
	public List<String> searchTerm(String term, int startLine, int after, int get, int stopAt) {

		try {
			List<String> result = new ArrayList<>();
			int tn = 0;
			for (String line : rawData) {
				if (tn < startLine) {
					continue;
				}
				line = line.trim();
				StringBuilder found = new StringBuilder();
				if (line.contains(term)) {
					int start = line.indexOf(term) + term.length();
					for (int i = 0; i < after; i++) {
						start = line.indexOf(" ", start);
					}
					String[] aw = line.substring(start).trim().split(" ");
					get = get == -1 ? aw.length : get;
					for (int i = 0; i < get; i++) {
						found.append(aw[i]);
						if (i < get - 1) {
							found.append(" ");
						}
					}
					result.add(found.toString());

					if (tn == stopAt) {
						break;
					}

				}
				tn++;
			}
			return result;
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}

	}

	/**
	 * Searches the prepared lines from index zero.
	 *
	 * @param term substring to search for
	 * @param after number of forward space searches before extraction
	 * @param get number of words to collect, or {@code -1} to use the available word count
	 * @param stopAt zero-based line index at which to stop after a match
	 * @return extracted fragments, or {@code null} if extraction throws
	 */
	public List<String> searchTerm(String term, int after, int get, int stopAt) {
		return searchTerm(term, 0, after, get, stopAt);
	}

	/**
	 * Looks up a matching occurrence across all prepared lines.
	 *
	 * @param term text to match after trimming each line
	 * @param stopAt one-based match count
	 * @param eq whether to require a full-line match
	 * @return zero-based matching line, or {@code -1} when absent
	 */
	public int getLineNumber(String term, int stopAt, boolean eq) {
		return getLineNumber(term, 0, rawData.length, stopAt, eq);
	}

	/**
	 * Looks for a substring across all prepared lines.
	 *
	 * @param term substring to match
	 * @param stopAt one-based match count
	 * @return zero-based matching line, or {@code -1} when absent
	 */
	public int getLineNumber(String term, int stopAt) {
		return getLineNumber(term, 0, rawData.length, stopAt, false);
	}

	/**
	 * Finds a selected match in a range of prepared lines.
	 *
	 * @param term string to search for
	 * @param fromLine inclusive zero-based first line
	 * @param toLine exclusive ending line
	 * @param stopAt one-based match count
	 * @param eq whether to require full-line equality instead of a substring match
	 * @return zero-based matching line, or {@code -1} when absent
	 */
	public int getLineNumber(String term, int fromLine, int toLine, int stopAt, boolean eq) {
		int tn = fromLine;
		int found = 0;

		for (int i = fromLine; i < toLine; i++) {
			String line = rawData[i];
			line = line.trim();
			if ((!eq && line.contains(term)) || (eq && line.equals(term))) {
				found++;
				if (found == stopAt) {
					return tn;
				}

			}
			tn++;
		}

		return -1;
	}

	/**
	 * Returns a token from a prepared line split on spaces.
	 *
	 * @param lineNum zero-based line index
	 * @param termNum zero-based token index, strictly less than the token count for a match
	 * @return matching token, or {@code null} when the index exceeds the token count
	 * @throws IndexOutOfBoundsException for an invalid line, a negative token index, or an index equal to the token count
	 */
	public String getTerm(int lineNum, int termNum) {
		String[] aw = rawData[lineNum].split(" ");
		return aw.length >= termNum ? aw[termNum] : null;
	}

	/**
	 * Normalizes separators and converts the string through a {@code double} before creating a
	 * {@link BigDecimal}. The result has the precision of that intermediate conversion.
	 *
	 * @param val numeric text
	 * @param decimalPoint decimal separator to replace
	 * @param digitSeparator grouping separator to remove
	 * @return converted decimal value
	 * @throws NumberFormatException if the normalized input cannot be represented
	 */
	public BigDecimal convertBigDecimal(String val, String decimalPoint, String digitSeparator) {
		return BigDecimal.valueOf(Double.valueOf(val.replace(digitSeparator, "").replace(decimalPoint, ".")));
	}

	/**
	 * Returns the cached plain text extraction.
	 *
	 * @return live array, or {@code null} before extraction
	 */
	public String[] getRawData() {
		return rawData;
	}

	/**
	 * Sets the raw data.
	 *
	 * @param rawData new raw data
	 */
	public void setRawData(String[] rawData) {
		this.rawData = rawData;
	}

	/**
	 * Returns the cached position-aware extraction.
	 *
	 * @return live array, or {@code null} before position-aware extraction
	 */
	public String[] getRawDataGrp() {
		return rawDataGrp;
	}

	/**
	 * Sets the raw data grp.
	 *
	 * @param rawDataGrp new raw data grp
	 */
	public void setRawDataGrp(String[] rawDataGrp) {
		this.rawDataGrp = rawDataGrp;
	}

	/** {@return the pdf text stripper} */
	public PDFTextStripper getPdfTextStripper() {
		return pdfTextStripper;
	}

	/**
	 * Sets the pdf text stripper.
	 *
	 * @param pdfTextStripper new pdf text stripper
	 */
	public void setPdfTextStripper(PDFTextStripper pdfTextStripper) {
		this.pdfTextStripper = pdfTextStripper;
	}

	/**
	 * Returns the source document reference used by {@link #init()}. It can refer to a closed
	 * document after successful extraction.
	 *
	 * @return source document, or {@code null} if no retained source is assigned
	 */
	public PDDocument getDocument() {
		return document;
	}

	/**
	 * Assigns the source document for {@link #init()}, which closes it after successful extraction.
	 *
	 * @param document open source document
	 */
	public void setDocument(PDDocument document) {
		this.document = document;
	}
}
