package me.mdabo.breakit;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = "break-it.visitor-hourly-limit=3")
@Import(TestDatabase.class)
class ApiTest {

    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();
    final String visitor = "/api/visitors/" + UUID.randomUUID();

    @Test
    void aBrowserCanPlaceAnOrderAndWatchItFinish() throws Exception {
        var placed = place("first");
        assertThat(placed.statusCode()).isEqualTo(201);
        var id = placed.body().replaceAll("(?s)^\\{\"id\":\"([^\"]+)\".*", "$1");

        var events = get(visitor + "/orders/" + id + "/stream");

        assertThat(events.headers().firstValue("content-type")).hasValueSatisfying(
                type -> assertThat(type).startsWith("text/event-stream"));
        assertThat(events.headers().firstValue("cache-control")).hasValue("no-cache, no-transform");
        assertThat(events.body()).contains("\"status\":\"RUNNING\"").contains("CALLING").contains("\"status\":\"DONE\",\"steps\"");
        assertThat(get("/api/totals").body()).contains("\"chargedTwice\":0");
    }

    @Test
    void sendingTheSameKeyAgainReturnsTheSameOrder() throws Exception {
        var first = place("twice");
        var second = place("twice");

        assertThat(second.statusCode()).isEqualTo(200);
        assertThat(second.body().substring(0, 44)).isEqualTo(first.body().substring(0, 44));
    }

    @Test
    void tooManyOrdersGetAPoliteRefusalButARepeatIsStillFine() throws Exception {
        for (int i = 0; i < 3; i++) {
            assertThat(place("order-" + i).statusCode()).isEqualTo(201);
        }
        var refused = place("one-more");

        assertThat(refused.statusCode()).isEqualTo(429);
        assertThat(refused.body()).contains("Try again in an hour");
        assertThat(place("order-0").statusCode()).isEqualTo(200);
    }

    @Test
    void switchesAreRememberedAndNonsenseIsRejected() throws Exception {
        assertThat(put("/switches/CARD", "{\"mode\":\"DOWN\"}")).isEqualTo(204);
        assertThat(get(visitor).body()).contains("\"CARD\":\"DOWN\"").contains("\"STOCK\":\"WORKING\"");
        assertThat(put("/switches/CARD", "{\"mode\":\"ON_FIRE\"}")).isEqualTo(400);
        assertThat(put("/switches/CARD", "{}")).isEqualTo(400);
        assertThat(put("/switches/COFFEE", "{\"mode\":\"DOWN\"}")).isEqualTo(400);
        assertThat(get("/api/visitors/not-an-id").statusCode()).isEqualTo(400);
        assertThat(get(visitor + "/orders/" + UUID.randomUUID() + "/stream").statusCode()).isEqualTo(404);
    }

    @Test
    void theApiDocsOpen() throws Exception {
        assertThat(get("/openapi").body()).contains("Place an order");
        assertThat(get("/docs").statusCode()).isIn(200, 302);
    }

    private HttpResponse<String> place(String key) throws Exception {
        return http.send(request(visitor + "/orders").header("Idempotency-Key", key)
                .POST(BodyPublishers.noBody()).build(), BodyHandlers.ofString());
    }

    private int put(String path, String body) throws Exception {
        return http.send(request(visitor + path).header("Content-Type", "application/json")
                .PUT(BodyPublishers.ofString(body)).build(), BodyHandlers.ofString()).statusCode();
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(request(path).build(), BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    }
}
