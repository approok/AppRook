package com.approok.core.type;

import com.approok.core.json.JsonObject;

import java.text.MessageFormat;

/**
 * Base type for an audit event that can render a text message and a structured JSON
 * representation.
 */
public abstract class AuditType {

    /** Template. */
    public static final String TEMPLATE = "{0} - {1}";

    private final String typeName;

    /**
     * Creates an event with a label used in its text representation.
     * @param typeName event label
     */
    protected AuditType(String typeName) {
        this.typeName = typeName;
    }

    /** {@return the stored event label} */
    public String name() {
        return typeName;
    }

    public final String toString() {
        return MessageFormat.format(TEMPLATE, name(), createMessage());
    }

    /** {@return text to append to the event label} */
    protected abstract String createMessage();

    /** {@return the subclass's structured representation of the event} */
    public abstract JsonObject toJson();

}
