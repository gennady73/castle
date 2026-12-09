package io.github.gennady73.castle.catalog.build;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.util.Map;

/**
 * Reads schema subjects from a Confluent-compatible registry: {@code GET <url>/subjects}.
 * Apicurio serves this API under {@code /apis/ccompat/v7}.
 */
public final class RegistrySubjectsSource implements CatalogSource {

    private final String url;
    private final Http http = new Http();

    public RegistrySubjectsSource(String url) {
        this.url = url.replaceAll("/+$", "");
    }

    @Override
    public String name() {
        return "registry:" + url;
    }

    @Override
    public void contribute(CatalogBuilder builder) throws IOException, InterruptedException {
        JsonNode arr = http.get(url + "/subjects", Map.of());
        if (!arr.isArray()) {
            throw new IOException(url + "/subjects did not return a list");
        }
        arr.forEach(s -> builder.addSubject(s.asText()));
    }
}
