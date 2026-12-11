package io.github.gennady73.castle.catalog;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.gennady73.castle.model.Canonical;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Optional;

/**
 * A snapshot of what already exists: teams and their members, topics and their owners, and
 * schema subjects. Phase 1 reads it from a file. Where the data comes from is an open question
 * (docs/open-questions.md), so this format is provisional.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Catalog(
        String generatedAt,
        String environment,
        List<Team> teams,
        List<Topic> topics,
        List<String> subjects,
        List<String> warnings,
        List<BreakGlass> breakGlass) {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public static final Catalog EMPTY = new Catalog(null, null, List.of(), List.of(), List.of(), List.of(), List.of());

    public Catalog {
        teams = teams == null ? List.of() : List.copyOf(teams);
        topics = topics == null ? List.of() : List.copyOf(topics);
        subjects = subjects == null ? List.of() : List.copyOf(subjects);
        warnings = warnings == null ? List.of() : List.copyOf(warnings);
        breakGlass = breakGlass == null ? List.of() : List.copyOf(breakGlass);
    }

    /**
     * A manual, emergency change applied on top of the generated catalog. It must say why, who
     * approved it and when it expires. Every verdict that uses a catalog with one says so.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BreakGlass(String id, String reason, String approvedBy, String expires, List<String> affects) {
        public BreakGlass {
            affects = affects == null ? List.of() : List.copyOf(affects);
        }
    }

    /**
     * {@code sha256:} of the catalog content. Ignores {@code generatedAt}, so rebuilding unchanged
     * sources gives the same hash.
     */
    public String contentHash() {
        return Canonical.hash(new Catalog(null, environment, teams, topics, subjects, warnings, breakGlass));
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Team(String id, String name, List<String> prefixes, List<String> members) {
        public Team {
            prefixes = prefixes == null ? List.of() : List.copyOf(prefixes);
            members = members == null ? List.of() : List.copyOf(members);
        }

        public boolean hasMember(String login) {
            return login != null && members.stream().anyMatch(m -> m.equalsIgnoreCase(login));
        }
    }

    /**
     * @param peakBytesPerSecond the topic's declared peak write load, from the
     *        {@code castle.io/peak-bytes-per-second} annotation the Strimzi generator writes; null
     *        when unknown. Left out of the JSON when null, so older catalogs keep their hash.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Topic(String name, String owner, Integer partitions, String classification,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            Long peakBytesPerSecond) {

        public Topic(String name, String owner, Integer partitions, String classification) {
            this(name, owner, partitions, classification, null);
        }
    }

    public static Catalog fromJson(String json) {
        try {
            return MAPPER.readValue(json, Catalog.class);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read catalog: " + e.getMessage(), e);
        }
    }

    public Optional<Team> team(String id) {
        return teams.stream().filter(t -> t.id().equals(id)).findFirst();
    }

    public Optional<Topic> topic(String name) {
        return topics.stream().filter(t -> t.name().equals(name)).findFirst();
    }

    public List<Team> teamsOf(String login) {
        return teams.stream().filter(t -> t.hasMember(login)).toList();
    }
}
