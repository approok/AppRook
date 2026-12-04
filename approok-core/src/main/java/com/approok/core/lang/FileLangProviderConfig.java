package com.approok.core.lang;

import java.io.Serializable;
import java.nio.file.Path;

/**
 * Holds language file settings. Set the source directory before constructing a
 * {@link FileLangProvider}. That provider reads {@code .lng} files directly below it.
 */
public class FileLangProviderConfig implements Serializable {

	/** Creates file language provider settings with their defaults. */
	public FileLangProviderConfig() {
	}

	private static final long serialVersionUID = 8200523766137108546L;

	/** Source path. */
	private Path sourcePath;

	/** Auto load. */
	private boolean autoLoad = true;

	/** Reload announce address. */
	private String reloadAnnounceAddress;

	/** Lang files. */
	private String[] langFiles;

	/** {@return the directory from which the provider reads language files} */
	public Path getSourcePath() {
		return sourcePath;
	}

	/**
	 * Sets the directory scanned by the file provider.
	 * @param sourcePath directory containing language files
	 * @return this configuration
	 */
	public FileLangProviderConfig setSourcePath(Path sourcePath) {
		this.sourcePath = sourcePath;
		return this;
	}

	/** {@return the stored automatic-load setting} */
	public boolean isAutoLoad() {
		return autoLoad;
	}

	/**
	 * Stores the automatic-load setting. The built-in file provider loads in its constructor.
	 * @param autoLoad automatic-load setting
	 * @return this configuration
	 */
	public FileLangProviderConfig setAutoLoad(boolean autoLoad) {
		this.autoLoad = autoLoad;
		return this;
	}

	/**
	 * Gets reload trigger event bus consumer address
	 *
	 * @return the reload announce address
	 */
	public String getReloadAnnounceAddress() {
		return reloadAnnounceAddress;
	}

	/**
	 * Sets reload trigger event bus consumer address
	 *
	 * @param reloadAnnounceAddress new reload announce address
	 * @return for fluently coding
	 */
	public FileLangProviderConfig setReloadAnnounceAddress(String reloadAnnounceAddress) {
		this.reloadAnnounceAddress = reloadAnnounceAddress;
		return this;
	}

	/** {@return the stored file-name array by reference, possibly null} */
	public String[] getLangFiles() {
		return langFiles;
	}

	/**
	 * Stores the supplied file-name array by reference. The built-in provider scans the
	 * source directory by extension.
	 * @param langFiles file names, possibly null
	 * @return this configuration
	 */
	public FileLangProviderConfig setLangFiles(String[] langFiles) {
		this.langFiles = langFiles;
		return this;
	}

}
