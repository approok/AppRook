package com.approok.core.lang;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A named group whose child names form dotted translation paths. Add children before
 * publishing the group to a provider. The child map is exposed to callers.
 */
public class TermGroup implements Term {

	private final String key;

	private final Locale locale;

	private final Map<String, Term> terms;

	/**
	 * Creates an empty group at the supplied locale.
	 * @param key group key in its parent
	 * @param locale locale used for newly created child items
	 */
	public TermGroup(String key, Locale locale) {
		this.key = key;
		this.locale = locale;
		this.terms = new ConcurrentHashMap<>();
	}

	/** {@return the backing map of child names to their terms} */
	public Map<String, Term> terms() {
		return terms;
	}

	/**
	 * Stores a child under its key, replacing an existing child with that key.
	 * @param term non-null child to add
	 */
	public void add(Term term) {
		terms.put(term.key(), term);
	}
	
	/**
	 * Adds a {@link TermItem} to this group with the given key and value
	 *
	 * @param key the name of the term
	 * @param value value to use
	 */
	public void add(String key, String value) {
		terms.put(key, new TermItem(key, locale, value));
	}

	/**
	 * Adds or replaces children by key.
	 * @param terms children to add, or null to leave the group as it is
	 */
	public void addAll(List<Term> terms) {
		if (terms != null) {
			terms.forEach(t -> {
				this.terms.put(t.key(), t);
			});
		}
	}

	/**
	 * Removes the child stored under a key.
	 * @param key child key
	 * @return removed child, or null if absent
	 */
	public Term remove(String key) {
		return terms.remove(key);
	}

	/**
	 * Removes whichever child is stored under the supplied term's key.
	 * @param term child whose key identifies the mapping
	 * @return removed child, or null if absent
	 */
	public Term remove(Term term) {
		return terms.remove(term.key());
	}

	@Override
	public String key() {
		return key;
	}

	@Override
	public TermType type() {
		return TermType.GROUP;
	}

	@Override
	public Locale locale() {
		return locale;
	}

}
