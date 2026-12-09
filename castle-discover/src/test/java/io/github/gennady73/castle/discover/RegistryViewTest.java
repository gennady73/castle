package io.github.gennady73.castle.discover;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class RegistryViewTest {

    @Test
    void readsSubjectsAndSchemaTypesFromAConfluentCompatibleRegistry() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/apis/ccompat/v7/", ex -> {
            String path = ex.getRequestURI().getRawPath();
            String body = switch (path) {
                case "/apis/ccompat/v7/subjects" -> "[\"orders.created-value\",\"stock.reserved-value\"]";
                case "/apis/ccompat/v7/subjects/orders.created-value/versions/latest" -> "{\"version\":3,\"schema\":\"{}\"}";
                case "/apis/ccompat/v7/subjects/stock.reserved-value/versions/latest" -> "{\"version\":1,\"schemaType\":\"JSON\"}";
                default -> null;
            };
            byte[] bytes = (body == null ? "{}" : body).getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(body == null ? 404 : 200, bytes.length);
            ex.getResponseBody().write(bytes);
            ex.close();
        });
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getAddress().getPort() + "/apis/ccompat/v7/";
            RegistryView r = RegistryView.http(base);
            assertEquals(List.of("orders.created-value", "stock.reserved-value"), r.subjects());
            assertEquals(Optional.of("AVRO"), r.latestSchemaType("orders.created-value"));
            assertEquals(Optional.of("JSON"), r.latestSchemaType("stock.reserved-value"));
            assertEquals(base + "subjects/orders.created-value/versions/latest/schema",
                    r.latestSchemaUrl("orders.created-value"));
        } finally {
            server.stop(0);
        }
    }
}
