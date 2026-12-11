package io.github.gennady73.castle.catalog.build;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/** Minimal JSON-over-HTTP client for the forge and registry sources. */
final class Http {

    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    /** A GET that answered 404: the resource is not there. */
    static final class NotFound extends IOException {
        NotFound(String message) {
            super(message);
        }
    }

    JsonNode get(String url, Map<String, String> headers) throws IOException, InterruptedException {
        return JSON.readTree(text(url, headers));
    }

    String text(String url, Map<String, String> headers) throws IOException, InterruptedException {
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30))
                .header("Accept", "application/json");
        headers.forEach(req::header);
        HttpResponse<String> res = client.send(req.GET().build(), HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() == 404) {
            throw new NotFound("GET " + url + " returned HTTP 404");
        }
        if (res.statusCode() / 100 != 2) {
            throw new IOException("GET " + url + " returned HTTP " + res.statusCode());
        }
        return res.body();
    }
}
