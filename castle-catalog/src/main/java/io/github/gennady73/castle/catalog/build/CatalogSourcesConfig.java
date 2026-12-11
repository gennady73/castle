package io.github.gennady73.castle.catalog.build;

import io.github.gennady73.castle.catalog.Catalog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Reads {@code catalog-sources.yaml} and runs the sources in a fixed order: teams, members,
 * topics, subjects. Relative paths resolve from the config file's folder. Tokens are read from
 * environment variables named in the config, never from the file itself.
 */
public final class CatalogSourcesConfig {

    private final String environment;
    private final List<CatalogSource> sources;

    private CatalogSourcesConfig(String environment, List<CatalogSource> sources) {
        this.environment = environment;
        this.sources = List.copyOf(sources);
    }

    public String environment() {
        return environment;
    }

    public List<CatalogSource> sources() {
        return sources;
    }

    public static CatalogSourcesConfig load(Path file, Function<String, String> env) throws IOException {
        Map<String, Object> root = Yaml.map(Yaml.load(Files.readString(file, StandardCharsets.UTF_8)));
        Path base = file.toAbsolutePath().getParent();
        List<CatalogSource> sources = new ArrayList<>();

        Map<String, Object> teams = Yaml.map(root.get("teams"));
        String teamsFile = Yaml.str(teams, "file");
        if (teamsFile == null) {
            throw new IOException(file + ": teams.file is required");
        }
        sources.add(new TeamsFileSource(base.resolve(teamsFile)));

        Map<String, Object> members = Yaml.map(root.get("members"));
        if (members.get("gitlab") != null) {
            Map<String, Object> g = Yaml.map(members.get("gitlab"));
            String url = Yaml.str(g, "url");
            if (url == null) {
                throw new IOException(file + ": members.gitlab.url is required");
            }
            sources.add(new GitLabMembersSource(url, token(g, env, file)));
        }
        if (members.get("github") != null) {
            Map<String, Object> g = Yaml.map(members.get("github"));
            String org = Yaml.str(g, "org");
            if (org == null) {
                throw new IOException(file + ": members.github.org is required");
            }
            sources.add(new GitHubMembersSource(Yaml.str(g, "api"), org, token(g, env, file)));
        }

        Map<String, Object> strimzi = Yaml.map(Yaml.map(root.get("topics")).get("strimzi"));
        if (strimzi.get("paths") != null) {
            List<Path> paths = Yaml.strings(strimzi.get("paths")).stream().map(base::resolve).toList();
            sources.add(new StrimziTopicSource(paths, Yaml.str(strimzi, "ownerLabel"),
                    Yaml.str(strimzi, "classificationLabel")));
        }
        if (strimzi.get("gitlab") != null) {
            Map<String, Object> g = Yaml.map(strimzi.get("gitlab"));
            String url = Yaml.str(g, "url");
            String path = Yaml.str(g, "path");
            String group = Yaml.str(g, "group");
            List<String> projects = Yaml.strings(g.get("projects"));
            if (url == null || path == null) {
                throw new IOException(file + ": topics.strimzi.gitlab needs url and path");
            }
            if (group == null && projects.isEmpty()) {
                throw new IOException(file + ": topics.strimzi.gitlab needs group or projects");
            }
            sources.add(new GitLabStrimziTopicSource(url, token(g, env, file), group, projects, path,
                    Yaml.str(strimzi, "ownerLabel"), Yaml.str(strimzi, "classificationLabel")));
        }

        Map<String, Object> subjects = Yaml.map(root.get("subjects"));
        if (subjects.get("registry") != null) {
            String url = Yaml.str(Yaml.map(subjects.get("registry")), "url");
            if (url == null) {
                throw new IOException(file + ": subjects.registry.url is required");
            }
            sources.add(new RegistrySubjectsSource(url));
        }
        if (subjects.get("list") != null) {
            sources.add(new StaticSubjectsSource(Yaml.strings(subjects.get("list"))));
        }
        Map<String, Object> breakGlass = Yaml.map(root.get("breakGlass"));
        if (Yaml.str(breakGlass, "file") != null) {
            sources.add(new BreakGlassSource(base.resolve(Yaml.str(breakGlass, "file")),
                    Yaml.integer(breakGlass.get("maxDays"))));
        }
        return new CatalogSourcesConfig(Yaml.str(root, "environment"), sources);
    }

    private static String token(Map<String, Object> m, Function<String, String> env, Path file) throws IOException {
        String var = Yaml.str(m, "tokenEnv");
        if (var == null) {
            return null;
        }
        String value = env.apply(var);
        if (value == null || value.isBlank()) {
            throw new IOException(file + ": environment variable " + var + " is not set");
        }
        return value;
    }

    /** Runs every source and returns the catalog. {@code generatedAt} is an ISO-8601 instant. */
    public Catalog build(String generatedAt) throws IOException, InterruptedException {
        CatalogBuilder builder = new CatalogBuilder();
        builder.today(java.time.LocalDate.ofInstant(java.time.Instant.parse(generatedAt), java.time.ZoneOffset.UTC));
        for (CatalogSource s : sources) {
            try {
                s.contribute(builder);
            } catch (IOException e) {
                throw new IOException(s.name() + ": " + e.getMessage(), e);
            }
        }
        return builder.build(generatedAt, environment);
    }
}
