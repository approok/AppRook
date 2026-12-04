package com.approok.test.pdf;

import java.io.File;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;

/** Diagnostic parser for inspecting extracted text lines. Call {@link #init()} before parsing. */
public class TBParser extends AbstractPdfParser {

	/**
	 * Opens the sample document for extraction with the default text strippers.
	 *
	 * @param file local PDF file
	 */
	public TBParser(File file) {
		super(file);
	}

	/**
	 * Prints extracted lines. The callback is used only if reading the prepared lines fails.
	 *
	 * @param handler receives a failed result if iteration throws
	 */
	@Override
	public void parse(Handler<AsyncResult<JsonObject>> handler) {
		try {
			for (String item : getRawData()) {
				System.out.println(item);
			}
		
			
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

}
