package com.approok.cache.util;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.approok.cache.query.expr.Q;
import com.approok.cache.query.model.PathRef;
import org.junit.jupiter.api.Test;

class SqlishPrinterTest {
    @Test
    void rendersTheRootAndIndexedPathSegments() {
        assertEquals("key()", PathRef.key().toString());
        assertEquals("value().orders.[0].id", PathRef.parseValue("orders[0].id").toString());
    }

    @Test
    void doublesSingleQuotesInStringLiterals() {
        assertEquals("value().customer.name = 'O''Brien'",
                Q.val("customer.name").eq("O'Brien").toSqlishString());
    }
}
