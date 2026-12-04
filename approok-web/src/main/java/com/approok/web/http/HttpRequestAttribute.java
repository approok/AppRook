package com.approok.web.http;

import java.io.File;

/** Mutable request part descriptor with a name, content type, and text or file data. */
public class HttpRequestAttribute {

	/** Creates a HTTP request attribute with default field values. */
	public HttpRequestAttribute() {
	}

	private String name;
	private String contentType;
	private File file;
	private String value;
	private boolean text = false;

	/** {@return the name} */
	public String getName() {
		return name;
	}

	/**
	 * Sets the name.
	 *
	 * @param name new name
	 */
	public void setName(String name) {
		this.name = name;
	}

	/** {@return the content type} */
	public String getContentType() {
		return contentType;
	}

	/**
	 * Sets the content type.
	 *
	 * @param contentType new content type
	 */
	public void setContentType(String contentType) {
		this.contentType = contentType;
	}

	/** {@return whether text is set} */
	public boolean isText() {
		return text;
	}

	/**
	 * Sets the text.
	 *
	 * @param text new text
	 */
	public void setText(boolean text) {
		this.text = text;
	}

	/** {@return the file} */
	public File getFile() {
		return file;
	}

	/**
	 * Sets the file.
	 *
	 * @param file new file
	 */
	public void setFile(File file) {
		this.file = file;
	}

	/** {@return the value} */
	public String getValue() {
		return value;
	}

	/**
	 * Sets the value.
	 *
	 * @param value new value
	 */
	public void setValue(String value) {
		this.value = value;
	}

}
