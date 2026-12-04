package com.approok.core.lang;

import com.approok.core.async.Future;
import com.approok.core.json.JsonObject;
import com.approok.core.utils.FileUtil;

import java.io.File;
import java.io.FileNotFoundException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Map.Entry;

/**
 * Loads JSON objects from {@code .lng} files directly below the configured directory.
 * The filename without its extension is a BCP 47 language tag. Nested objects become
 * dotted term groups. Construction loads the source synchronously.
 * @author muharrem.ugurelli
 */
public class FileLangProvider extends AbstractLangProvider {

	private FileLangProviderConfig config;

	/**
	 * Creates a file lang provider with the supplied configuration.
	 *
	 * @param config settings to use
	 */
	public FileLangProvider(FileLangProviderConfig config) {
		super(Locale.getDefault());
		setConfig(config);
		init();
	}

	/** {@return the resulting file lang provider} */
	public static FileLangProvider defaultFileLangProvider() {
		FileLangProvider langProvider = new FileLangProvider(
				new FileLangProviderConfig().setSourcePath(Paths.get("/lang")));
		langProvider.init();
		return langProvider;
	}

	
	/**
	 * Reads matching files synchronously and adds their terms to the current set.
	 * File errors are reported to the console.
	 * @return null
	 */
	@Override
	public Future<Void> init() {

		try {
			if (!Files.exists(getConfig().getSourcePath())) {
				return null;
			}
			List<Path> files = Files.walk(getConfig().getSourcePath(), 1).toList();
			for (Path file : files) {
				File langFile = file.toFile();// sourcePath.resolve(locale().toString() + ".lng").toFile();

				if (langFile.isFile() && langFile.exists() && file.getFileName().toString().endsWith(".lng")) {
					String langVal = FileUtil.readFileAsString(langFile);
					JsonObject langObj = new JsonObject(langVal);
					loadFromMap(Locale.forLanguageTag(langFile.getName().replace(".lng", "")), null, langObj.toMap());
				} else {
					new FileNotFoundException(langFile.toString());
				}
			}

		} catch (Exception e) {
			e.printStackTrace();
		}
		return null;

	}

	private void loadFromMap(Locale locale, TermGroup termGroup, Map<String, Object> map) {

		for (Entry<String, Object> entry : map.entrySet()) {

			if (entry.getValue() == null) {
				continue;
			}

			if (entry.getValue() instanceof Map m) {
				TermGroup tg = new TermGroup(entry.getKey(), locale);
				if (termGroup == null) {
					add(tg);
				} else {
					termGroup.add(tg);
				}
				loadFromMap(locale, tg, m);
			} else {
				if (termGroup != null) {
					termGroup.add(new TermItem(entry.getKey(), locale, entry.getValue().toString()));
				} else {
					add(new TermItem(entry.getKey(), locale, entry.getValue().toString()));
				}

			}

		}

	}

	/**
	 * Re-reads the configured directory and overwrites terms with the same key and locale.
	 * Previously stored terms can remain if absent from the new source.
	 * @return null
	 */
	@Override
	public Future<Void> reload() {
		return init();
	}

	/** {@return the configuration} */
	public FileLangProviderConfig getConfig() {
		return config;
	}

	/**
	 * Sets the configuration.
	 *
	 * @param config new configuration
	 */
	public void setConfig(FileLangProviderConfig config) {
		this.config = config;
	}



}
