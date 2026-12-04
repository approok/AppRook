package com.approok.cache.query.expr;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.approok.cache.util.SqlishPrinter;

/**
 * Carries a tagged constant in an expression sent to a store. Use {@link #fromObject(Object)}
 * for the same conversion as the fluent builder. Numeric predicate constants use doubles,
 * so large integer IDs can lose precision.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public final class Literal {

    /** Identifies which payload field to read. The null kind has no payload. */
    public enum ValueType { /** String. */ STRING, /** Number. */ NUMBER, /** Boolean. */ BOOLEAN, /** Null. */ NULL }

    @JsonProperty("type")
    private ValueType type;

    @JsonProperty("string")
    private String string;

    @JsonProperty("number")
    private Double number;

    @JsonProperty("bool")
    private Boolean bool;

    /** Creates an untagged literal for deserialization. Use a factory when building a predicate. */
    public Literal() {}

    /**
     * Creates a string-tagged literal.
     * @param s text payload
     * @return the tagged string
     */
    public static Literal ofString(String s) {
        var l = new Literal();
        l.type = ValueType.STRING;
        l.string = s;
        return l;
    }

    /**
     * Creates a numeric predicate constant.
     * @param d double value to compare
     * @return the tagged number
     */
    public static Literal ofNumber(double d) {
        var l = new Literal();
        l.type = ValueType.NUMBER;
        l.number = d;
        return l;
    }

    /**
     * Creates a boolean predicate constant.
     * @param b truth value
     * @return the tagged boolean
     */
    public static Literal ofBoolean(boolean b) {
        var l = new Literal();
        l.type = ValueType.BOOLEAN;
        l.bool = b;
        return l;
    }

    /** {@return a literal carrying the explicit null tag} */
    public static Literal ofNull() {
        var l = new Literal();
        l.type = ValueType.NULL;
        return l;
    }

    /**
     * Preserves strings and booleans, converts numbers with {@link Number#doubleValue()},
     * and converts other non-null objects with {@link String#valueOf(Object)}.
     * @param o comparison value, possibly null
     * @return a new tagged literal
     */
    public static Literal fromObject(Object o) {
        if (o == null) return ofNull();
        if (o instanceof String s)  return ofString(s);
        if (o instanceof Boolean b) return ofBoolean(b);
        if (o instanceof Number n)  return ofNumber(n.doubleValue());
        return ofString(String.valueOf(o));
        // Note: evaluator may add smarter coercion rules if needed.
    }

    /** {@return the tag selecting the active payload, or null if uninitialized} */
    public ValueType getType() { return type; }
    /** {@return the text payload, or null if absent} */
    public String getString() { return string; }
    /** {@return the numeric payload, or null if absent} */
    public Double getNumber() { return number; }
    /** {@return the boolean payload, or null if absent} */
    public Boolean getBool() { return bool; }
    
    /**
     * SQL-like representation for debugging.
     */
    @Override
    public String toString() {
        return SqlishPrinter.formatLiteral(this);
    }
}
