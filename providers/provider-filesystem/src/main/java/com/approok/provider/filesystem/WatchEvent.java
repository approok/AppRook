package com.approok.provider.filesystem;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A filesystem event with an affected path, watch event kind and optional media type.
 * File and directory predicates inspect the path at call time.
 */
public class WatchEvent {

	/** Creates a watch event with default field values. */
	public WatchEvent() {
	}

	private Path path;
	private String type;
	private String kind;

	/**
	 * Creates an event and attempts to detect its media type.
	 * @param path affected entry path
	 * @param kind watch event kind name
	 * @return event with a media type when available
	 */
	public static WatchEvent from(Path path, String kind) {
		WatchEvent watchEvent = new WatchEvent();
		watchEvent.setPath(path);
		watchEvent.setKind(kind);
		try {
			watchEvent.setType(Files.probeContentType(path));
		} catch (IOException e) {
			e.printStackTrace();
		}
		return watchEvent;

	}

	/** {@return the path} */
	public Path getPath() {
		return path;
	}

	/**
	 * Sets the path.
	 *
	 * @param path new path
	 */
	public void setPath(Path path) {
		this.path = path;
	}

	/** {@return the type} */
	public String getType() {
		return type;
	}

	/**
	 * Sets the type.
	 *
	 * @param type new type
	 */
	public void setType(String type) {
		this.type = type;
	}

	/** {@return true if the affected path currently names a file} */
	public boolean isFile() {
		return path.toFile().isFile();
	}

	/** {@return true if the affected path currently names a directory} */
	public boolean isDirectory() {
		return path.toFile().isDirectory();
	}

	/** {@return the kind} */
	public String getKind() {
		return kind;
	}

	/**
	 * Sets the kind.
	 *
	 * @param kind new kind
	 */
	public void setKind(String kind) {
		this.kind = kind;
	}

}
