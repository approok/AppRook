package com.approok.core.documentation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Describes what an HTTP route or message handler accepts and returns. Use
 * {@link #builder(String)} to write a definition once and reuse it at registration. If you supply
 * your own implementation, keep its response codes consistent with the exception mappings that
 * refer to them.
 *
 * {@snippet :
 * import com.approok.core.documentation.ChannelDocument;
 *
 * ChannelDocument health = ChannelDocument.builder("Get service health")
 *     .response("200", "The service is ready", message -> message.payload(String.class, true))
 *     .build();
 * }
 */
public interface ChannelDocument {
    /**
     * Starts a document with the given summary.
     *
     * @param summary the short description shown to API readers
     * @return a builder with the given summary
     */
    static Builder builder(String summary) {
        return new Builder(summary);
    }

    /**
     * {@return the short description displayed in API listings}
     */
    String summary();
    /**
     * {@return the longer description, which may be empty}
     */
    String description();
    /**
     * {@return the labels used to group this operation}
     */
    List<String> tags();
    /**
     * {@return the fields and payload accepted by the operation}
     */
    MessageDoc input();
    /**
     * {@return the documented outcomes in display order}
     */
    List<ResponseDoc> responses();
    /**
     * {@return the exception classes and the responses they map to}
     */
    List<ExceptionDoc> exceptions();

    /**
     * Identifies where to look for a field outside a channel payload.
     */
    enum FieldLocation {
        /**
         * A variable in the URL path.
         */
        PATH,
        /**
         * A URL query parameter.
         */
        QUERY,
        /**
         * A message or request header.
         */
        HEADER,
        /**
         * An HTTP cookie.
         */
        COOKIE,
        /**
         * Channel metadata outside the payload.
         */
        METADATA
    }

    /**
     * A named field outside the payload.
     *
     * @param location the part of the request or message that contains the field
     * @param name the nonblank field name
     * @param type the Java type used to describe the field
     * @param required whether the caller must supply this value
     * @param description the explanatory text
     */
    record FieldDoc(FieldLocation location, String name, Class<?> type,
                    boolean required, String description) {
        /**
         * Describes a field and checks that it has a location, a nonblank name, and a Java type.
         *
         * @param location the part of the request or message that contains the field
         * @param name the nonblank field name
         * @param type the Java type used to describe the field
         * @param required whether the caller must supply this value
         * @param description the explanatory text
         * @throws IllegalArgumentException if the field name is blank
         * @throws NullPointerException if an argument is {@code null}
         */
        public FieldDoc {
            Objects.requireNonNull(location, "location");
            requireText(name, "field name");
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(description, "description");
        }
    }

    /**
     * Payload type and format. The example, when supplied, uses the encoded format.
     *
     * @param mediaType the encoded payload's media type, when specified
     * @param schema the Java type used to describe the payload
     * @param required whether the caller must supply this value
     * @param example an example in the encoded payload format, or {@code null} to omit it
     */
    record PayloadDoc(Optional<String> mediaType, Class<?> schema, boolean required, String example) {
        /**
         * Describes the schema and optional encoded example for a payload.
         *
         * @param mediaType the encoded payload's media type, when specified
         * @param schema the Java type used to describe the payload
         * @param required whether the caller must supply this value
         * @param example an example in the encoded payload format, or {@code null} to omit it
         * @throws IllegalArgumentException if a supplied media type is blank
         * @throws NullPointerException if the media type container or schema is {@code null}
         */
        public PayloadDoc {
            Objects.requireNonNull(mediaType, "mediaType").ifPresent(value -> requireText(value, "media type"));
            Objects.requireNonNull(schema, "schema");
        }
    }

    /**
     * The fields and optional payload of an input or response.
     *
     * @param fields the named fields outside the payload
     * @param payload the payload definition, or an empty optional when absent
     */
    record MessageDoc(List<FieldDoc> fields, Optional<PayloadDoc> payload) {
        /**
         * Copies the field list and records whether a payload is present.
         *
         * @param fields the named fields outside the payload
         * @param payload the payload definition, or an empty optional when absent
         * @throws NullPointerException if the fields, a field entry, or the payload container is
         *     {@code null}
         */
        public MessageDoc {
            fields = List.copyOf(fields);
            Objects.requireNonNull(payload, "payload");
        }
    }

    /**
     * A documented outcome, identified by its HTTP status or application response code.
     *
     * @param code the response code
     * @param description the explanatory text
     * @param message the message carrying the operation's data
     */
    record ResponseDoc(String code, String description, MessageDoc message) {
        /**
         * Describes a response with a nonblank code and display text.
         *
         * @param code the response code
         * @param description the explanatory text
         * @param message the message carrying the operation's data
         * @throws IllegalArgumentException if the response code or description is blank
         */
        public ResponseDoc {
            requireText(code, "response code");
            requireText(description, "response description");
            Objects.requireNonNull(message, "message");
        }
    }

    /**
     * Associates an exception with an existing response for documentation.
     *
     * @param type the exception class being documented
     * @param responseCode the documented response code
     * @param description the explanatory text
     */
    record ExceptionDoc(Class<? extends Exception> type, String responseCode, String description) {
        /**
         * Links an exception class to the code of a documented response.
         *
         * @param type the exception class being documented
         * @param responseCode the documented response code
         * @param description the explanatory text
         * @throws IllegalArgumentException if the response code or description is blank
         */
        public ExceptionDoc {
            Objects.requireNonNull(type, "type");
            requireText(responseCode, "response code");
            requireText(description, "exception description");
        }
    }

    /** Builds an immutable document that can be reused across registrations. */
    final class Builder {
        private final String summary;
        private String description = "";
        private final List<String> tags = new ArrayList<>();
        private MessageDoc input = MessageBuilder.EMPTY;
        private final Map<String, ResponseDoc> responses = new LinkedHashMap<>();
        private final List<ExceptionDoc> exceptions = new ArrayList<>();

        private Builder(String summary) {
            this.summary = requireText(summary, "summary");
        }

        /**
         * Adds detail below the operation's summary.
         *
         * @param description the explanatory text
         * @return this builder
         */
        public Builder description(String description) {
            this.description = Objects.requireNonNull(description, "description");
            return this;
        }

        /**
         * Adds a group label in display order.
         *
         * @param tag the nonblank label to add
         * @return this builder
         */
        public Builder tag(String tag) {
            tags.add(requireText(tag, "tag"));
            return this;
        }

        /**
         * Replaces the current input description with the one configured by the callback.
         *
         * @param configure the callback that sets input fields and payload
         * @return this builder
         */
        public Builder input(Consumer<MessageBuilder> configure) {
            input = MessageBuilder.configure(configure);
            return this;
        }

        /**
         * Adds an outcome without fields or a response payload.
         *
         * @param code the response code
         * @param description the explanatory text
         * @return this builder
         * @throws IllegalArgumentException if the code is duplicated or the code or description is
         *     blank
         */
        public Builder response(String code, String description) {
            return addResponse(new ResponseDoc(code, description, MessageBuilder.EMPTY));
        }

        /**
         * Adds an outcome with the fields and payload set by the callback.
         *
         * @param configure the callback that describes the response
         * @param code the response code
         * @param description the explanatory text
         * @return this builder
         * @throws IllegalArgumentException if the code is duplicated or the code or description is
         *     blank
         */
        public Builder response(String code, String description, Consumer<MessageBuilder> configure) {
            return addResponse(new ResponseDoc(code, description, MessageBuilder.configure(configure)));
        }

        private Builder addResponse(ResponseDoc response) {
            if (responses.putIfAbsent(response.code(), response) != null) {
                throw new IllegalArgumentException("Duplicate response code: " + response.code());
            }
            return this;
        }

        /**
         * Associates an exception with an outcome. Add the response before calling
         * {@link #build()} .
         *
         * @param type the exception class to document
         * @param responseCode the documented response code
         * @param description the explanatory text
         * @return this builder
         */
        public Builder exception(Class<? extends Exception> type, String responseCode, String description) {
            exceptions.add(new ExceptionDoc(type, responseCode, description));
            return this;
        }

        /**
         * Builds a reusable document from the current settings.
         *
         * @return the immutable document
         * @throws IllegalArgumentException if an exception refers to an undefined response code
         */
        public ChannelDocument build() {
            for (ExceptionDoc exception : exceptions) {
                if (!responses.containsKey(exception.responseCode())) {
                    throw new IllegalArgumentException("Undefined response code " + exception.responseCode()
                            + " for " + exception.type().getSimpleName());
                }
            }
            return new Definition(summary, description, List.copyOf(tags), input,
                    List.copyOf(responses.values()), List.copyOf(exceptions));
        }

        /**
         * Stores the immutable definition produced by the channel document builder.
         */
        private record Definition(String summary, String description, List<String> tags, MessageDoc input,
                                  List<ResponseDoc> responses, List<ExceptionDoc> exceptions)
                implements ChannelDocument {}
    }

    /** Uses the same options to describe the input and each response. */
    final class MessageBuilder {
        private static final MessageDoc EMPTY = new MessageDoc(List.of(), Optional.empty());

        private final List<FieldDoc> fields = new ArrayList<>();
        private PayloadDoc payload;

        private MessageBuilder() {}

        /**
         * Adds a named field outside the payload.
         *
         * @param type the Java type used to describe the field
         * @param location the part of the request or message that contains the field
         * @param name the nonblank field name
         * @param required whether the caller must supply this value
         * @param description the explanatory text
         * @return this builder
         */
        public MessageBuilder parameter(FieldLocation location, String name, Class<?> type,
                                        boolean required, String description) {
            fields.add(new FieldDoc(location, name, type, required, description));
            return this;
        }

        /**
         * Adds a header field to the message.
         *
         * @param type the Java type used to describe the header
         * @param name the nonblank header name
         * @param required whether the caller must supply this value
         * @param description the explanatory text
         * @return this builder
         */
        public MessageBuilder header(String name, Class<?> type, boolean required, String description) {
            return parameter(FieldLocation.HEADER, name, type, required, description);
        }

        /**
         * Replaces the message's payload description.
         *
         * @param mediaType the encoded media type, or {@code null} when unspecified
         * @param schema the Java type used to describe the payload
         * @param required whether the caller must supply this value
         * @param example an example in the encoded payload format, or {@code null} to omit it
         * @return this builder
         */
        public MessageBuilder payload(String mediaType, Class<?> schema, boolean required, String example) {
            payload = new PayloadDoc(Optional.ofNullable(mediaType), schema, required, example);
            return this;
        }

        /**
         * Describes a payload using its Java type without a media type or example.
         *
         * @param schema the Java type used to describe the payload
         * @param required whether the caller must supply this value
         * @return this builder
         */
        public MessageBuilder payload(Class<?> schema, boolean required) {
            return payload(null, schema, required, null);
        }

        private static MessageDoc configure(Consumer<MessageBuilder> configure) {
            var builder = new MessageBuilder();
            configure.accept(builder);
            return new MessageDoc(builder.fields, Optional.ofNullable(builder.payload));
        }
    }

    private static String requireText(String value, String name) {
        if (Objects.requireNonNull(value, name).isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }
}
