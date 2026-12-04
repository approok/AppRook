package com.approok.core.lang;

import java.util.Locale;

/**
 * A named translation at one locale. Add an item for a string or a group to organize
 * translations under a shared path prefix.
 */
public interface Term {

	/** {@return the name by which the term is looked up in its parent} */
	public String key();
	
	/** {@return whether this term is a leaf or a group} */
	public TermType type();
	
	/** {@return the locale associated with this term} */
	public Locale locale();
	
}
