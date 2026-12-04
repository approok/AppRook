package com.approok.core.lang;

import java.util.Locale;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MemoryLangProviderTest {
    @Test void resolvesItemsAndNestedGroupsInTheSelectedLocale() {
        MemoryLangProvider provider = new MemoryLangProvider(Locale.ENGLISH);
        provider.add(new TermItem("hello", Locale.ENGLISH, "Hello"));
        provider.add(new TermItem("hello", Locale.FRENCH, "Bonjour"));
        TermGroup questions = new TermGroup("questions", Locale.FRENCH);
        TermGroup place = new TermGroup("place", Locale.FRENCH);
        place.add("where", "Où");
        questions.add(place);
        provider.add(questions);

        assertEquals("Hello", provider.val("hello"));
        provider.locale(Locale.FRENCH);
        assertEquals("Bonjour", provider.val("hello"));
        assertEquals("Où", provider.val("questions.place.where"));
    }
}
