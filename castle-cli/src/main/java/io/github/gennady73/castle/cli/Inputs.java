package io.github.gennady73.castle.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.generate.Generators;
import io.github.gennady73.castle.policy.Profile;
import io.github.gennady73.castle.trial.Evidence;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** File reading and JSON writing shared by the commands. All I/O lives here, not in the core. */
final class Inputs {

    static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private Inputs() {
    }

    static String read(Path path) {
        try {
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read " + path + ": " + e.getMessage(), e);
        }
    }

    static Profile profile(Path path) {
        return path == null ? Profile.defaults() : Profile.fromYaml(read(path));
    }

    /** Partitions the Strimzi generator gives a topic whose model states none, or null when not set. */
    static Integer defaultPartitions(String profileText) {
        return Generators.settings(profileText, "strimzi").get("defaults") instanceof Map<?, ?> d
                && d.get("partitions") instanceof Number n ? n.intValue() : null;
    }

    /** Whether the profile sets up the registry generator, which registers schemas after the merge. */
    static boolean registersSchemas(String profileText) {
        return Generators.settings(profileText, "registry").get("url") != null;
    }

    static Catalog catalog(Path path) {
        return path == null ? Catalog.EMPTY : Catalog.fromJson(read(path));
    }

    /** Trial evidence, or null without a path. */
    static Evidence evidence(Path path) {
        if (path == null) {
            return null;
        }
        try {
            return JSON.readValue(read(path), Evidence.class);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot parse " + path + " as trial evidence: " + e.getMessage(), e);
        }
    }

    static String json(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void write(Path path, String content) {
        try {
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Files.writeString(path, content, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot write " + path + ": " + e.getMessage(), e);
        }
    }
}
