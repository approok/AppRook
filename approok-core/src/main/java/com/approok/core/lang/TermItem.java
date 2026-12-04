package com.approok.core.lang;

import java.util.Locale;

/**
 * A leaf in a provider or term group. Its value can include format placeholders for the
 * provider's formatted lookup methods.
 */
public class TermItem implements Term {

	private final String key;

	private final Locale locale;

	private final String value;

	/**
	 * Creates a term with its key, locale and text.
	 * @param key lookup key
	 * @param locale language and region for this translation
	 * @param value translated text
	 */
	public TermItem(String key, Locale locale, String value) {
		this.key = key;
		this.value = value;
		this.locale = locale;
	}

	@Override
	public String key() {
		return this.key;
	}

	@Override
	public TermType type() {
		return TermType.ITEM;
	}

	/** {@return the text stored on this term} */
	public String getValue() {
		return value;
	}

	@Override
	public String toString() {
		return "[key=" + key + ", values=" + value + ", locale="+locale+"]";
	}

	@Override
	public Locale locale() {
		return locale;
	}

}
