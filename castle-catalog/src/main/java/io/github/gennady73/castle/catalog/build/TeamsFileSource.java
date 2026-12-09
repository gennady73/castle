package io.github.gennady73.castle.catalog.build;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/** Reads {@code teams.yaml}: team ids, names, prefixes, forge group, optional static members. */
public final class TeamsFileSource implements CatalogSource {

    private final Path file;

    public TeamsFileSource(Path file) {
        this.file = file;
    }

    @Override
    public String name() {
        return "teams:" + file;
    }

    @Override
    public void contribute(CatalogBuilder builder) throws IOException {
        Map<String, Object> root = Yaml.map(Yaml.load(Files.readString(file, StandardCharsets.UTF_8)));
        Object teams = root.get("teams");
        if (!(teams instanceof java.util.List<?> list)) {
            throw new IOException(file + " must contain a 'teams' list");
        }
        for (Object o : list) {
            Map<String, Object> t = Yaml.map(o);
            String id = Yaml.str(t, "id");
            if (id == null) {
                builder.warn("Skipping a team without an id in " + file);
                continue;
            }
            builder.addTeam(id, Yaml.str(t, "name"), Yaml.str(t, "group"),
                    Yaml.strings(t.get("prefixes")), Yaml.strings(t.get("members")));
        }
    }
}
