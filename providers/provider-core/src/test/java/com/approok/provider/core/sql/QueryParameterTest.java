package com.approok.provider.core.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.Proxy;
import java.sql.Array;
import java.sql.JDBCType;
import java.time.LocalDate;
import java.time.temporal.Temporal;

import org.junit.jupiter.api.Test;

class QueryParameterTest {
    @Test
    void readsValuesByAssignableJavaType() {
        LocalDate date = LocalDate.of(2026, 11, 28);
        QueryParameter parameters = QueryParameter.create().addInt(7).addValue(date);

        assertEquals(7, parameters.get(Integer.class, 0));
        assertEquals(7, parameters.get(Number.class, 0));
        assertSame(date, parameters.get(Temporal.class, 1));
        IllegalArgumentException mismatch = assertThrows(IllegalArgumentException.class,
                () -> parameters.get(Long.class, 0));
        assertTrue(mismatch.getMessage().contains(Long.class.getName()));
        assertTrue(mismatch.getMessage().contains(Integer.class.getName()));
    }

    @Test
    void exposesTheStoredObjectAndItsWrapperThroughTheirRespectiveAccessors() {
        String value = "7";
        QueryParameterValue wrapper = QueryParameterValue.any(value, JDBCType.NUMERIC);
        QueryParameter parameters = QueryParameter.of(wrapper);

        assertSame(value, parameters.get(Object.class, 0));
        assertThrows(IllegalArgumentException.class, () -> parameters.get(Number.class, 0));
        assertSame(wrapper, parameters.getValue(0));
        assertSame(wrapper, parameters.getValues().get(0));
        assertEquals(JDBCType.NUMERIC, wrapper.getSqlType());
    }

    @Test
    void readsNullForBothANullValueAndANullEntry() {
        QueryParameter parameters = QueryParameter.create().addString(null).addValue((QueryParameterValue) null);

        for (int pos = 0; pos < parameters.size(); pos++) {
            assertNull(parameters.get(String.class, pos));
            assertNull(parameters.getValues(String.class, pos));
        }
    }

    @Test
    void rejectsInvalidTypeTokensBeforeLookingUpThePosition() {
        QueryParameter empty = QueryParameter.create();
        assertThrows(IllegalArgumentException.class, () -> empty.get(null, 0));
        assertThrows(IllegalArgumentException.class, () -> empty.getValues(null, 0));
        assertThrows(IllegalArgumentException.class, () -> empty.get(int.class, 0));
        assertThrows(IllegalArgumentException.class, () -> empty.getValues(int.class, 0));
    }

    @Test
    void reportsOutOfBoundsPositionsForValidTypes() {
        QueryParameter parameters = QueryParameter.create().addString(null);
        for (int pos : new int[] {-1, parameters.size()}) {
            assertThrows(IndexOutOfBoundsException.class, () -> parameters.get(String.class, pos));
            assertThrows(IndexOutOfBoundsException.class, () -> parameters.getValues(String.class, pos));
        }
    }

    @Test
    void readsArraysByExactRuntimeComponentType() {
        String[] empty = {};
        String[] withNull = {"first", null};
        QueryParameter parameters = QueryParameter.create().addValue(empty).addValue(withNull).addString("scalar");

        assertSame(empty, parameters.getValues(String.class, 0));
        assertSame(withNull, parameters.getValues(String.class, 1));
        IllegalArgumentException mismatch = assertThrows(IllegalArgumentException.class,
                () -> parameters.getValues(Object.class, 1));
        assertTrue(mismatch.getMessage().contains(Object.class.getTypeName()));
        assertTrue(mismatch.getMessage().contains(String[].class.getTypeName()));
        assertThrows(IllegalArgumentException.class, () -> parameters.getValues(String.class, 2));
    }

    @Test
    void readsPrimitiveAndSqlArraysAsStoredObjects() {
        byte[] bytes = {1, 2};
        Array sqlArray = (Array) Proxy.newProxyInstance(Array.class.getClassLoader(), new Class<?>[] {Array.class},
                (proxy, method, args) -> { throw new AssertionError(method.getName()); });
        QueryParameter parameters = QueryParameter.create().addBytes(bytes).addArray(sqlArray);

        assertSame(bytes, parameters.get(byte[].class, 0));
        assertThrows(IllegalArgumentException.class, () -> parameters.getValues(Byte.class, 0));
        assertSame(sqlArray, parameters.get(Array.class, 1));
        assertThrows(IllegalArgumentException.class, () -> parameters.getValues(Object.class, 1));
    }
}
