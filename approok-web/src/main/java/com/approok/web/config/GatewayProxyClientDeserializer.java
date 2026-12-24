package com.approok.web.config;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.KeyStoreSpi;
import java.util.Arrays;
import java.util.Set;

import com.approok.core.tls.JksConfig;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.tls.PfxConfig;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import io.netty.handler.ssl.SslProvider;

/** Reads the file-backed trust store emitted by the Gateway's upstream client only. */
final class GatewayProxyClientDeserializer extends JsonDeserializer<HttpClientConfig> {
    private static final Set<String> STORE_FIELDS = Set.of("type", "keyStoreFile", "password", "provider");

    @Override
    public HttpClientConfig deserialize(JsonParser parser, DeserializationContext context) throws IOException {
        var codec = parser.getCodec();
        if (!parser.isExpectedStartObjectToken()) {
            throw JsonMappingException.from(parser, "Expected an object for gatewayConfig.proxyClientConfig");
        }
        ObjectNode proxy = context.getNodeFactory().objectNode();
        JsonNode store = null;
        while (parser.nextToken() == JsonToken.FIELD_NAME) {
            String field = parser.currentName();
            parser.nextToken();
            if ("trustStoreConfig".equals(field)) {
                if (store != null) throw JsonMappingException.from(parser, "Duplicate Gateway trustStoreConfig");
                store = codec instanceof ObjectMapper mapper
                        ? mapper.reader().with(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).readTree(parser)
                        : codec.readTree(parser);
            } else {
                proxy.set(field, codec.readTree(parser));
            }
        }
        HttpClientConfig client = codec.treeToValue(proxy, HttpClientConfig.class);
        if (store == null) return client;
        if (client.isTrustAll()) {
            throw JsonMappingException.from(parser, "Gateway trustStoreConfig conflicts with trustAll");
        }
        try {
            client.setTrustStoreConfig(readStore(store));
        } catch (GeneralSecurityException | IOException | IllegalArgumentException | SecurityException invalid) {
            // Do not include configuration values, passwords or file details in startup errors.
            throw JsonMappingException.from(parser, "Invalid gatewayConfig.proxyClientConfig.trustStoreConfig");
        }
        return client;
    }

    private static KeyStoreConfig readStore(JsonNode store) throws GeneralSecurityException, IOException {
        if (!store.isObject()) throw new IllegalArgumentException();
        var fields = store.fieldNames();
        while (fields.hasNext()) {
            if (!STORE_FIELDS.contains(fields.next())) throw new IllegalArgumentException();
        }
        String type = required(store, "type");
        KeyStoreConfig config = switch (type) {
            case "PKCS12" -> new PfxConfig();
            case "JKS" -> new JksConfig();
            default -> throw new IllegalArgumentException();
        };
        if (store.has("provider")) config.setProvider(SslProvider.valueOf(required(store, "provider")));
        Path file = Path.of(required(store, "keyStoreFile"));
        String password = required(store, "password");
        if (!Files.isRegularFile(file) || !Files.isReadable(file)) throw new IllegalArgumentException();

        // Read the file once. TLS uses this same buffer even if the file is replaced.
        config.setKeySotoreFile(file).setPassword(password);
        if (config.getBuffer() == null) throw new IllegalArgumentException();
        byte[] bytes = config.getBuffer().getBytes();
        KeyStore actual = KeyStore.getInstance(type);
        // JDK compatibility mode can load either format. Probe the declared format
        // with its own provider before asking it to load the same bytes.
        var service = actual.getProvider().getService("KeyStore", type);
        if (service == null || !(service.newInstance(null) instanceof KeyStoreSpi spi)
                || !spi.engineProbe(new ByteArrayInputStream(bytes))) throw new IllegalArgumentException();
        char[] secret = password.toCharArray();
        try {
            actual.load(new ByteArrayInputStream(bytes), secret);
            if (actual.size() == 0) throw new IllegalArgumentException();
            var aliases = actual.aliases();
            while (aliases.hasMoreElements()) {
                if (!actual.isCertificateEntry(aliases.nextElement())) throw new IllegalArgumentException();
            }
        } finally {
            Arrays.fill(secret, '\0');
        }
        return config;
    }

    private static String required(JsonNode store, String name) {
        JsonNode value = store.get(name);
        if (value == null || !value.isTextual() || value.textValue().isBlank()) throw new IllegalArgumentException();
        return value.textValue();
    }
}
