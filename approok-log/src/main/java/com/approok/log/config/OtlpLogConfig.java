package com.approok.log.config;

import java.io.Serializable;
import java.net.URI;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Sets the destination and naming rules for OTLP/HTTP log export.
 * Use exact log messages to select stable event names. The exporter can also
 * assign a service name from its configured mapping for a verified OAuth client.
 *
 * @param endpoint the full URI of the log ingestion endpoint
 * @param serviceName the default OTLP service name
 * @param approvedMessages exact log messages mapped to fixed event names, or {@code null} for no mappings
 * @param oauthClientServiceNames verified OAuth client IDs mapped to OTLP {@code service.name} values,
 *     or {@code null} for no overrides
 */
public record OtlpLogConfig(URI endpoint, String serviceName, Map<String, String> approvedMessages,
        Map<String, String> oauthClientServiceNames)
        implements Serializable {

    /** Maximum length of an exportable fixed message. */
    public static final int MAX_MESSAGE_LENGTH = 512;
    private static final Pattern EVENT_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]{0,127}");

    /**
     * Uses one service name for all exported logs. Supply the exact message-to-event mappings
     * you want the exporter to use.
     *
     * @param endpoint the full URI of the log ingestion endpoint
     * @param serviceName the OTLP service name for exported logs
     * @param approvedMessages exact log messages mapped to fixed event names, or {@code null} for no mappings
     */
    public OtlpLogConfig(URI endpoint, String serviceName, Map<String, String> approvedMessages) {
        this(endpoint, serviceName, approvedMessages, Map.of());
    }

    /**
     * Validates the settings and copies the map of exact, safe log messages to stable event names.
     * The endpoint is the full URL of the log ingestion route. Optional OAuth client mappings
     * apply to verified application principals at the HTTP log endpoint.
     */
    public OtlpLogConfig {
        if (endpoint == null || endpoint.getHost() == null || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null || endpoint.getFragment() != null
                || !("http".equalsIgnoreCase(endpoint.getScheme()) || "https".equalsIgnoreCase(endpoint.getScheme()))) {
            throw new IllegalArgumentException("OTLP logs require an HTTP(S) endpoint without credentials, query or fragment");
        }
        if (serviceName == null || serviceName.isBlank() || serviceName.length() > 128) {
            throw new IllegalArgumentException("OTLP logs require a serviceName of 1 to 128 characters");
        }
        oauthClientServiceNames = oauthClientServiceNames == null ? Map.of() : Map.copyOf(oauthClientServiceNames);
        oauthClientServiceNames.forEach((clientId, producerService) -> {
            if (clientId.isBlank() || producerService.isBlank() || producerService.length() > 128) {
                throw new IllegalArgumentException("Invalid OTLP oauthClientServiceNames entry");
            }
        });
        approvedMessages = approvedMessages == null ? Map.of() : Map.copyOf(approvedMessages);
        approvedMessages.forEach((message, eventName) -> {
            if (message.isBlank() || message.length() > MAX_MESSAGE_LENGTH || !EVENT_NAME.matcher(eventName).matches()) {
                throw new IllegalArgumentException("Invalid OTLP approvedMessages entry");
            }
        });
    }
}
