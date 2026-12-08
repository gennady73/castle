package io.github.gennady73.castle.catalog;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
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
public record Catalog(String generatedAt, List<Team> teams, List<Topic> topics, List<String> subjects) {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public static final Catalog EMPTY = new Catalog(null, List.of(), List.of(), List.of());

    public Catalog {
        teams = teams == null ? List.of() : List.copyOf(teams);
        topics = topics == null ? List.of() : List.copyOf(topics);
        subjects = subjects == null ? List.of() : List.copyOf(subjects);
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

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Topic(String name, String owner, Integer partitions, String classification) {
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
