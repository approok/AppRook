/**
 * Lookup of locale-specific translation values and nested term groups. Use
 * {@link com.approok.core.lang.MemoryLangProvider} to populate terms in application code
 * or a file provider to load JSON from language-tagged {@code .lng} files.
 * {@snippet :
 * import java.util.Locale;
 * import com.approok.core.lang.MemoryLangProvider;
 * import com.approok.core.lang.TermItem;
 *
 * var terms = new MemoryLangProvider(Locale.ENGLISH);
 * terms.add(new TermItem("welcome", Locale.ENGLISH, "Hello, %s"));
 * String greeting = terms.val("welcome", "Ada");
 * }
 */
package com.approok.core.lang;
