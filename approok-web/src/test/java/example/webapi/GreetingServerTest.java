package example.webapi;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GreetingServerTest {
    @Test
    void returnsAGreetingAndRejectsAMissingName() throws Exception {
        var server = new GreetingServer();
        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()) {
            server.startLocal();
            var endpoint = server.getEndPointConfig();
            assertEquals("127.0.0.1", endpoint.getHost());
            assertTrue(endpoint.getPort() > 0);
            String url = "http://127.0.0.1:" + endpoint.getPort() + "/greetings";
            var greeting = get(client, url + "?name=Ada");
            assertEquals(200, greeting.statusCode());
            assertEquals("{\"message\":\"Hello, Ada!\"}", greeting.body());
            var missing = get(client, url);
            assertEquals(400, missing.statusCode());
            assertEquals("{\"error\":\"A name is required\"}", missing.body());
        } finally {
            server.stopLocal();
        }
    }

    private static HttpResponse<String> get(HttpClient client, String url) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
