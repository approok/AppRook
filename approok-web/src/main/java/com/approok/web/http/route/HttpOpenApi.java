package com.approok.web.http.route;

import java.lang.reflect.AnnotatedElement;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.approok.core.documentation.ChannelDocument;
import com.approok.core.documentation.ChannelDocument.FieldLocation;
import com.approok.core.documentation.ChannelDocument.PayloadDoc;
import com.approok.core.json.JsonObject;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Converts an HTTP channel document into the operation portion of an OpenAPI 3.1 document. */
public final class HttpOpenApi {
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final Pattern RESPONSE_CODE = Pattern.compile("[1-5](?:[0-9]{2}|XX)|default");
    private static final Set<String> RESERVED_HEADERS = Set.of("accept", "authorization", "content-type");
    private static final Set<String> METHODS = Set.of("GET", "PUT", "POST", "DELETE", "OPTIONS", "HEAD", "PATCH", "TRACE");

    private HttpOpenApi() {}

    static boolean supports(HttpRouteDescriptor route) {
        return !route.prefix() && route.method() != null && METHODS.contains(route.method())
                && route.path().indexOf('{') < 0 && route.path().indexOf('}') < 0;
    }

    static JsonObject gatewayDocument(String rootPath, Map<HttpRouteDescriptor, String> operations) {
        String root = HttpRouteMatcher.path(rootPath);
        JsonObject paths = new JsonObject();
        operations.entrySet().stream().sorted(Map.Entry.comparingByKey(Comparator
                .comparing(HttpRouteDescriptor::path).thenComparing(HttpRouteDescriptor::method))).forEach(entry -> {
                    HttpRouteDescriptor route = entry.getKey();
                    String path = root.equals("/") ? route.path() : root + (route.path().equals("/") ? "" : route.path());
                    String encoded = encodePath(path);
                    JsonObject item = paths.getJsonObject(encoded);
                    if (item == null) paths.put(encoded, item = new JsonObject());
                    item.put(route.method().toLowerCase(Locale.ROOT), new JsonObject(entry.getValue()));
                });
        return new JsonObject().put("openapi", "3.1.2")
                .put("info", new JsonObject().put("title", "AppRook Gateway").put("version", "1"))
                .put("paths", paths);
    }

    private static String encodePath(String path) {
        try { return new URI(null, null, path, null).toASCIIString(); }
        catch (URISyntaxException invalidPath) { throw new IllegalArgumentException("Invalid OpenAPI path", invalidPath); }
    }

    /**
     * Resolves types on the service that owns the document and returns a portable JSON operation.
     *
     * @param document the documentation attached to the route or handler
     * @return the OpenAPI operation generated from the channel document
     */
    public static JsonObject operation(ChannelDocument document) {
        ObjectNode operation = JSON.createObjectNode().put("summary", document.summary());
        if (!document.description().isBlank()) operation.put("description", document.description());
        if (!document.tags().isEmpty()) operation.set("tags", JSON.valueToTree(document.tags()));

        var parameters = JSON.createArrayNode();
        var parameterKeys = new HashSet<String>();
        for (var field : document.input().fields()) {
            String name = field.name();
            String location = field.location().name().toLowerCase(Locale.ROOT);
            if (field.location() == FieldLocation.HEADER) {
                name = name.toLowerCase(Locale.ROOT);
                if (RESERVED_HEADERS.contains(name)) continue;
            }
            if (field.location() == FieldLocation.METADATA || !parameterKeys.add(location + ":" + name)) {
                throw new IllegalArgumentException("Invalid or duplicate HTTP parameter: " + field.name());
            }
            parameters.addObject().put("in", location).put("name", field.name())
                    .put("required", field.required() || field.location() == FieldLocation.PATH)
                    .put("description", field.description()).set("schema", schema(field.type(), new HashSet<>()));
        }
        if (!parameters.isEmpty()) operation.set("parameters", parameters);
        document.input().payload().ifPresent(payload ->
                content(operation.putObject("requestBody").put("required", payload.required()), payload));

        if (document.responses().isEmpty()) throw new IllegalArgumentException("An HTTP operation needs a response");
        ObjectNode responses = operation.putObject("responses");
        for (var response : document.responses()) {
            if (!RESPONSE_CODE.matcher(response.code()).matches() || responses.has(response.code())) {
                throw new IllegalArgumentException("Invalid or duplicate HTTP response code: " + response.code());
            }
            StringBuilder description = new StringBuilder(response.description());
            for (var exception : document.exceptions()) {
                if (exception.responseCode().equals(response.code())) {
                    description.append("\n\n- ").append(exception.description());
                }
            }
            ObjectNode output = responses.putObject(response.code()).put("description", description.toString());
            var headers = JSON.createObjectNode();
            var headerNames = new HashSet<String>();
            for (var header : response.message().fields()) {
                String name = header.name().toLowerCase(Locale.ROOT);
                if (header.location() != FieldLocation.HEADER || !headerNames.add(name)) {
                    throw new IllegalArgumentException("Invalid or duplicate HTTP response header: " + header.name());
                }
                if (name.equals("content-type")) continue;
                headers.putObject(header.name()).put("description", header.description())
                        .put("required", header.required()).set("schema", schema(header.type(), new HashSet<>()));
            }
            if (!headers.isEmpty()) output.set("headers", headers);
            response.message().payload().ifPresent(payload -> content(output, payload));
        }
        return new JsonObject(operation.toString());
    }

    private static void content(ObjectNode message, PayloadDoc payload) {
        String mediaType = payload.mediaType().orElseThrow(() ->
                new IllegalArgumentException("HTTP payload must declare a media type"));
        var entry = message.putObject("content").putObject(mediaType);
        entry.set("schema", schema(payload.schema(), new HashSet<>()));
        if (payload.example() == null) return;
        String mime = mediaType.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
        if (mime.equals("application/json") || mime.endsWith("+json")) {
            try {
                var example = JSON.readTree(payload.example());
                if (example == null || example.isMissingNode()) throw new IllegalArgumentException("Empty JSON example");
                entry.set("example", example);
            } catch (JsonProcessingException failure) {
                throw new IllegalArgumentException("Invalid JSON example for " + payload.schema().getSimpleName(), failure);
            }
        } else {
            entry.put("example", payload.example());
        }
    }

    /**
     * Produces the same portable schema used by published HTTP operations.
     *
     * @param type the Java class or configured category
     * @return the OpenAPI schema generated for the Java type
     */
    public static ObjectNode schema(Class<?> type) { return schema(type, new HashSet<>()); }

    private static ObjectNode schema(Class<?> type, Set<Class<?>> visiting) {
        ObjectNode schema = JSON.createObjectNode();
        if (type == String.class || type == char.class || type == Character.class) return schema.put("type", "string");
        if (type == boolean.class || type == Boolean.class) return schema.put("type", "boolean");
        if (Set.of(byte.class, Byte.class, short.class, Short.class, int.class, Integer.class).contains(type)) {
            return schema.put("type", "integer").put("format", "int32");
        }
        if (type == long.class || type == Long.class) return schema.put("type", "integer").put("format", "int64");
        if (type == BigInteger.class) return schema.put("type", "integer");
        if (type == float.class || type == Float.class) return schema.put("type", "number").put("format", "float");
        if (type == double.class || type == Double.class) return schema.put("type", "number").put("format", "double");
        if (type == BigDecimal.class) return schema.put("type", "number");
        if (type == byte[].class) return schema.put("type", "string").put("contentEncoding", "base64");
        if (type == char[].class) return schema.put("type", "string");
        if (type.isArray()) {
            schema.put("type", "array").set("items", schema(type.getComponentType(), visiting));
            return schema;
        }
        if (!type.isRecord() || !visiting.add(type)) {
            throw new IllegalArgumentException("Unsupported HTTP schema type: " + type.getTypeName());
        }
        checkJacksonAnnotations(type);
        ObjectNode properties = schema.put("type", "object").putObject("properties");
        for (var component : type.getRecordComponents()) {
            checkJacksonAnnotations(component);
            checkJacksonAnnotations(component.getAccessor());
            properties.set(component.getName(), schema(component.getType(), visiting));
        }
        visiting.remove(type);
        return schema;
    }

    private static void checkJacksonAnnotations(AnnotatedElement element) {
        for (var annotation : element.getAnnotations()) {
            var type = annotation.annotationType();
            if (type.getPackageName().startsWith("com.fasterxml.jackson.")
                    || type.isAnnotationPresent(com.fasterxml.jackson.annotation.JacksonAnnotationsInside.class)) {
                throw new IllegalArgumentException("Unsupported Jackson schema annotation on " + element);
            }
        }
    }
}
