package com.approok.core.utils;

import com.approok.core.async.Handler;

import java.io.File;
import java.util.zip.ZipEntry;

/** Callback for processing entries encountered during ZIP extraction. */
public interface ZipEntryHandler {

	/**
	 * Selects what to do with the current archive entry. Invoke the supplied callback once so
	 * extraction can advance. The supplied file is the actual destination, including when
	 * it is outside the extraction directory. When mapping untrusted entry names, the caller
	 * must enforce its allowed directory and account for existing filesystem links.
	 *
	 * @param zipEntry current archive entry and metadata
	 * @param handlerEntry invoke with the target file or directory, or {@code null} to skip
	 */
	public void entryDetected(ZipEntry zipEntry, Handler<File> handlerEntry);
}
