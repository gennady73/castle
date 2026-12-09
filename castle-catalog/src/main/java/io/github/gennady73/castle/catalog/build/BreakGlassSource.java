package io.github.gennady73.castle.catalog.build;

import io.github.gennady73.castle.catalog.Catalog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Emergency manual changes to the generated catalog, applied last. Meant for experts only, for
 * example when the forge or registry is down, or a topic must be recognised before its CR lands.
 *
 * <p>Every entry needs an {@code id}, a {@code reason}, {@code approvedBy} and an {@code expires}
 * date at most {@code maxDays} ahead (default 7). Expired entries are ignored with a warning.
 * Active entries are recorded in the catalog, and every verdict that uses it shows a notice.
 * Protect the file with CODEOWNERS so only platform experts can change it.
 */
public final class BreakGlassSource implements CatalogSource {

    public static final int DEFAULT_MAX_DAYS = 7;

    private final Path file;
    private final int maxDays;

    public BreakGlassSource(Path file, Integer maxDays) {
        this.file = file;
        this.maxDays = maxDays == null ? DEFAULT_MAX_DAYS : maxDays;
    }

    @Override
    public String name() {
        return "break-glass:" + file;
    }

    @Override
    public void contribute(CatalogBuilder builder) throws IOException {
        if (!Files.exists(file)) {
            return; // no emergency in progress
        }
        Object root = Yaml.load(Files.readString(file, StandardCharsets.UTF_8));
        Object entries = Yaml.map(root).get("overrides");
        if (entries == null) {
            return;
        }
        if (!(entries instanceof List<?> list)) {
            throw new IOException(file + ": 'overrides' must be a list");
        }
        LocalDate today = builder.today();
        for (Object o : list) {
            Map<String, Object> e = Yaml.map(o);
            String id = required(e, "id");
            String reason = required(e, "reason");
            String approvedBy = required(e, "approvedBy");
            String expiresText = required(e, "expires");
            LocalDate expires;
            try {
                expires = LocalDate.parse(expiresText);
            } catch (DateTimeParseException ex) {
                throw new IOException(file + ": override '" + id + "' expires must be a date like 2026-12-31");
            }
            if (expires.isBefore(today)) {
                builder.warn("Break-glass override '" + id + "' expired on " + expires + " and was ignored");
                continue;
            }
            if (expires.isAfter(today.plusDays(maxDays))) {
                throw new IOException(file + ": override '" + id + "' expires " + expires
                        + ", more than " + maxDays + " days ahead. Fix the real source instead.");
            }
            List<String> affects = new ArrayList<>();
            for (Object t : asList(e.get("teams"))) {
                Map<String, Object> team = Yaml.map(t);
                String teamId = required(team, "id");
                builder.replaceTeam(teamId, Yaml.str(team, "name"), Yaml.strings(team.get("prefixes")),
                        Yaml.strings(team.get("members")));
                affects.add("team:" + teamId);
            }
            for (Object t : asList(e.get("topics"))) {
                Map<String, Object> topic = Yaml.map(t);
                String name = required(topic, "name");
                if (Boolean.TRUE.equals(topic.get("remove"))) {
                    builder.removeTopic(name);
                } else {
                    builder.replaceTopic(new Catalog.Topic(name, Yaml.str(topic, "owner"),
                            Yaml.integer(topic.get("partitions")), Yaml.str(topic, "classification")));
                }
                affects.add("topic:" + name);
            }
            for (String s : Yaml.strings(e.get("subjects"))) {
                builder.addSubject(s);
                affects.add("subject:" + s);
            }
            builder.recordBreakGlass(new Catalog.BreakGlass(id, reason, approvedBy, expires.toString(), affects));
        }
    }

    private String required(Map<String, Object> m, String key) throws IOException {
        String v = Yaml.str(m, key);
        if (v == null || v.isBlank()) {
            throw new IOException(file + ": every override needs '" + key + "'");
        }
        return v;
    }

    private static List<?> asList(Object o) {
        return o instanceof List<?> l ? l : List.of();
    }
}
