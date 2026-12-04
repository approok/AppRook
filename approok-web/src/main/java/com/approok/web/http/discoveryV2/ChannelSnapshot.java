package com.approok.web.http.discoveryV2;

import com.approok.core.Context;
import com.approok.core.documentation.ChannelDocument;
import com.approok.core.documentation.ChannelSources.Entry;
import com.approok.web.http.route.HttpOpenApi;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Resolves Java types only on their owning node. Snapshots contain portable JSON. */
final class ChannelSnapshot {
    static final ObjectMapper JSON = new ObjectMapper();
    private final Context context;
    private final String instance = UUID.randomUUID().toString();
    private long revision;
    private ObjectNode previous;
    private Map<Entry, Long> registrations;

    ChannelSnapshot(Context context) { this.context = context; }

    synchronized ObjectNode current() {
        var entries = new ArrayList<>(context.channelSources().snapshot());
        if (context.eventBus() != null) {
            context.eventBus().getLocalConsumers().keySet().forEach(consumer -> consumer.document().ifPresent(doc ->
                    entries.add(new Entry("eventbus", "", "consumer", consumer.getTopic(), doc))));
        }
        if (context.queueManager() != null) {
            context.queueManager().queueDocuments().forEach(job -> entries.add(
                    new Entry("queue", job.workerName(), "job", job.jobType(), job.document())));
        }
        // Registration order is unspecified. Keep duplicate bindings, including identical handlers.
        var observed = entries.stream().collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
        if (observed.equals(registrations)) return previous;
        var encoded = entries.stream().map(this::encode).sorted(Comparator
                .comparing((ObjectNode e) -> e.path("id").asText())
                .thenComparing(e -> e.path("variant").asText())
                .thenComparing(e -> e.path("binding").asText())).toList();
        ArrayNode documents = JSON.createArrayNode().addAll(encoded);
        if (previous == null || !documents.equals(previous.get("entries"))) {
            previous = JSON.createObjectNode().put("version", 1).put("nodeId", context.id())
                    .put("nodeName", context.name()).put("instance", instance).put("revision", ++revision);
            previous.set("entries", documents);
        }
        registrations = observed;
        return previous;
    }

    private ObjectNode encode(Entry entry) {
        ChannelDocument doc = entry.document();
        String service = context.name();
        var identity = JSON.createArrayNode().add(service).add(entry.protocol()).add(entry.operation()).add(entry.address());
        if ("queue".equals(entry.protocol())) identity.add(entry.binding());
        var json = JSON.createObjectNode().put("id", digest(identity)).put("service", service)
                .put("protocol", entry.protocol()).put("binding", entry.binding())
                .put("operation", entry.operation()).put("address", entry.address()).put("summary", doc.summary())
                .put("description", doc.description());
        json.set("tags", JSON.valueToTree(doc.tags()));
        json.set("input", message(doc.input()));
        var responses = json.putArray("responses");
        doc.responses().forEach(r -> responses.addObject().put("code", r.code())
                .put("description", r.description()).set("message", message(r.message())));
        var exceptions = json.putArray("exceptions");
        doc.exceptions().forEach(e -> exceptions.addObject().put("type", e.type().getSimpleName())
                .put("responseCode", e.responseCode()).put("description", e.description()));
        var contract = json.deepCopy();
        contract.remove("binding");
        json.put("variant", digest(contract));
        return json;
    }

    private static ObjectNode message(ChannelDocument.MessageDoc message) {
        var result = JSON.createObjectNode();
        var fields = result.putArray("fields");
        message.fields().forEach(f -> fields.addObject().put("location", f.location().name())
                .put("name", f.name()).put("description", f.description()).put("required", f.required())
                .set("schema", schema(f.type())));
        message.payload().ifPresent(p -> {
            var payload = result.putObject("payload").put("required", p.required());
            p.mediaType().ifPresent(type -> payload.put("mediaType", type));
            payload.set("schema", schema(p.schema()));
            if (p.example() != null) payload.put("example", p.example());
        });
        return result;
    }

    private static ObjectNode schema(Class<?> type) {
        try { return HttpOpenApi.schema(type); }
        catch (IllegalArgumentException unsupported) {
            return JSON.createObjectNode().put("title", type.getSimpleName()).put("x-schema-unavailable", true);
        }
    }

    private static String digest(JsonNode value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}
