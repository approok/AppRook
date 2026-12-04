package com.approok.core.lang;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Provides an in-memory translation index with locale and dotted-key lookup.
 * Extend it when you want to load translations from your own source without
 * writing the lookup logic. Implement {@link #init()} and {@link #reload()}
 * to populate the index.
 */
public abstract class AbstractLangProvider implements LangProvider {

	private Locale locale;
	private Map<String, Map<Locale, Term>> terms;

	/**
	 * Starts a provider with an empty translation index.
	 *
	 * @param locale the default locale for lookups
	 */
	public AbstractLangProvider(Locale locale) {
		this.locale = locale;
		this.terms = new HashMap<>();
	}

	@Override
	public void locale(Locale locale) {
		this.locale = locale;

	}

	@Override
	public Locale locale() {
		return locale;
	}

	@Override
	public Map<String, Map<Locale, Term>> getTerms() {
		return terms;
	}

	@Override
	public void setTerms(Map<String, Map<Locale, Term>> terms) {
		this.terms = terms;
	}

	@Override
	public void add(Term term) {
		Map<Locale, Term> termExt = this.terms.get(term.key());
		if (termExt == null) {
			terms.put(term.key(), new HashMap<>());
			termExt = this.terms.get(term.key());

		}
		termExt.put(term.locale(), term);

	}

	@Override
	public void remove(String key) {
		this.terms.remove(key);
	}

	private Term getTermInGroup(String key, TermGroup termGroup, Locale locale, int tier) {

		String[] keys = key.split("\\.");

		if (termGroup == null) {
			Term firstTerm = getTerms().get(keys[0]).get(locale);
			if (firstTerm != null && (firstTerm instanceof TermGroup ftg)) {
				termGroup = ftg;
				return getTermInGroup(key, termGroup, locale, 1);
			} else {
				return null;
			}
		} else {
			for (int i = tier; i < keys.length; i++) {
				String keyItem = keys[i];
				if (termGroup.terms().get(keyItem) != null) {
					if (termGroup.terms().get(keyItem) instanceof TermGroup tg) {
						return getTermInGroup(key, tg, locale, tier + 1);
					} else if (termGroup.terms().get(keyItem) instanceof TermItem ti) {
						return ti;
					}

				} else {
					return null;
				}
			}
			return null;
		}

	}

	@Override
	public Term get(String key) {
		return get(key, locale);
	}

	@Override
	public Term get(String key, Locale locale) {
		try {
			Term term = null;

			if (key.contains(".")) {
				term = getTermInGroup(key, null, locale, 0);
			} else {
				term = getTerms().get(key).get(locale);
			}

			return term;

		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	@Override
	public String val(String key) {
		return val(key, locale);
	}

	@Override
	public String val(String key, Object... args) {
		String val = val(key, locale);
		try {
			return val.formatted(args);
		} catch (Exception e) {
			e.printStackTrace();
			return val;
		}

	}

	@Override
	public String val(String key, Locale locale, Object... args) {
		String val = val(key, locale);
		try {
			return val.formatted(args);
		} catch (Exception e) {
			e.printStackTrace();
			return val;
		}

	}

	@Override
	public String val(String key, Locale locale) {
		try {
			Term term = null;

			if (key.contains(".")) {
				term = getTermInGroup(key, null, locale, 0);
			} else {
				term = getTerms().get(key).get(locale);
			}
			if (term == null) {
				return "[" + locale + "] " + key;
			}

			switch (term.type()) {
			case GROUP:
				System.out.print("This is a TermGroup name:" + term.key());
				return null;
			case ITEM:
				return ((TermItem) term).getValue();
			}
			return null;
		} catch (Exception e) {
			e.printStackTrace();
			return key;
		}
	}

}
