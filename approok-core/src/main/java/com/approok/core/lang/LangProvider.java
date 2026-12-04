package com.approok.core.lang;

import com.approok.core.async.Future;

import java.util.Locale;
import java.util.Map;

/**
 * Looks up translated terms by locale and key, including keys inside nested
 * groups. Use it when the same message needs to read naturally in different
 * locales. To load terms from your own source, extend {@link AbstractLangProvider}
 * for the in-memory lookup and implement {@link #init()} and {@link #reload()}
 * to populate it.
 *
 * @author muharrem.ugurelli
 */
public interface LangProvider {

	/**
	 * Initializes terms according to the backing provider.
	 * @return an initialization result when supplied by the implementation, possibly null
	 */
	public Future<Void> init();

	/**
	 * Changes the default locale used by lookups that omit the locale.
	 *
	 * @param locale the locale to use for subsequent default lookups
	 */
	public void locale(Locale locale);

	/**
	 * {@return the default locale used by this provider}
	 */
	public Locale locale();

	/**
	 * Refreshes available term data according to the provider.
	 * @return a reload result when supplied by the implementation, possibly null
	 */
	public Future<Void> reload();

	/**
	 * Looks up text using the default locale.
	 *
	 * @param key the term key, which may include a dotted group path
	 * @return the resolved text or the provider's fallback for a missing term
	 */
	String val(String key);

	/**
	 * Looks up text in the default locale and fills its format placeholders.
	 *
	 * @param key the term key
	 * @param args the values to substitute using {@link String#formatted(Object...)}
	 * @return the formatted text or the provider's fallback
	 */
	String val(String key, Object... args);

	/**
	 * Resolves the text for an explicit locale.
	 * @param key term key, possibly a dotted group path
	 * @param locale locale to look up
	 * @return the text or implementation-specific fallback for a missing term
	 */
	String val(String key, Locale locale);

	/**
	 * Looks up text in the requested locale and fills its format placeholders.
	 *
	 * @param key the term key
	 * @param locale the locale to look up
	 * @param args the values to substitute using {@link String#formatted(Object...)}
	 * @return the formatted text or the provider's fallback
	 */
	String val(String key, Locale locale, Object... args);

	/**
	 * Looks up a translation term using the default locale.
	 *
	 * @param key the term key, which may include a dotted group path
	 * @return the term, or {@code null} when unresolved
	 */
	Term get(String key);

	/**
	 * Looks up a term by key and locale.
	 * @param key term key
	 * @param locale locale to look up
	 * @return an item or group, or null when unresolved
	 */
	Term get(String key, Locale locale);

	/**
	 * Removes the top-level term entries for the key across locales.
	 *
	 * @param key the top-level key to remove
	 */
	void remove(String key);

	/**
	 * Adds a term under its own key and locale.
	 *
	 * @param term the term to add
	 */
	void add(Term term);

	/**
	 * {@return the top-level translation index, keyed first by term and then by locale}
	 */
	Map<String, Map<Locale, Term>> getTerms();

	/**
	 * Replaces the top-level translation index used for lookups.
	 *
	 * @param terms the new index, keyed first by term and then by locale
	 */
	void setTerms(Map<String, Map<Locale, Term>> terms);

}
