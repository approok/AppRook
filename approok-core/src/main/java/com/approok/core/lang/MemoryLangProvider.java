package com.approok.core.lang;

import com.approok.core.async.Future;

import java.util.Locale;

/**
 * Stores terms in memory. Populate it with {@link #add(Term)} before looking up values.
 * Use one provider per independently managed set of translations.
 */
public class MemoryLangProvider extends AbstractLangProvider {


	/**
	 * Creates an empty provider with the supplied default locale.
	 * @param locale default lookup locale
	 */
	public MemoryLangProvider(Locale locale) {
		super(locale);
	}

	/** {@return null, since the in-memory provider has no source to initialize} */
	@Override
	public Future<Void> init() {
		return null;
	}

	/** {@return null, since the in-memory provider has no external source to reload} */
	@Override
	public Future<Void> reload() {
		return null;
	}

	


}
