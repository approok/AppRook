package com.approok.core.doc;

/**
 * A serializable document for cache queries. Implement {@link #get(String)},
 * {@link #fieldNames()} and {@link #toJsonObject()} to expose the document's fields.
 * An {@code AppRookDocument} can be passed directly to any consumer of {@link WiDocument}.
 * <p>
 * Keep {@code WiDocument} as the parameter type when accepting existing implementations
 * such as {@link CompactDocument}. Implementing {@code WiDocument} alone does not make
 * a value an {@code AppRookDocument}. This interface adds no serialization requirements.
 *
 * @since 1.0.0
 */
public interface AppRookDocument extends WiDocument {
}
