package io.github.gennady73.castle.approval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;

/**
 * Who asked and who approved, as a forge adapter reads it from a merge request.
 * {@code modelHash} is the hash the approvals were given for; when it differs from the current
 * verdict's hash, the approvals are stale.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Approvals(String requester, String modelHash, List<String> approvers) {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public Approvals {
        approvers = approvers == null ? List.of() : List.copyOf(approvers);
    }

    public static Approvals fromJson(String json) {
        try {
            return MAPPER.readValue(json, Approvals.class);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read approvals: " + e.getMessage(), e);
        }
    }
}
