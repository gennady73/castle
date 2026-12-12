package io.github.gennady73.castle.atlassian;

import io.github.gennady73.castle.topology.publish.TopologyPublisher;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Keeps one generated Confluence Cloud page up to date with a topology view (ADR 0015, ADR 0016).
 * Meant for the catalog scope after a merge to the default branch.
 *
 * <p>Profile settings: {@code space} (the space key, required), {@code page} (the page title,
 * default the publication's title), {@code parent} (a parent page id), {@code url} (the site, else
 * {@code CASTLE_CONFLUENCE_URL}), {@code image-command} (a command that turns the rendered text
 * into an image, with {@code {in}} and {@code {out}} for the two files, for example
 * {@code mmdc -i {in} -o {out}}; double quotes keep a word with spaces together), {@code image-format} ({@code svg} or {@code png}, default svg) and
 * {@code image-width} (pixels the page shows the diagram at, default 1200).
 * Confluence Cloud cannot draw Mermaid itself, so without an image command the page shows the source.
 *
 * <p>Secrets come from the environment only: {@code CASTLE_CONFLUENCE_USER} (the Atlassian
 * account email) and {@code CASTLE_CONFLUENCE_TOKEN} (its API token).
 *
 * <p>A hash of the body (which holds the diagram source) and the image command is kept in the page's {@code castle-topology-hash} property, so
 * an unchanged view writes nothing and adds no page version.
 */
public final class ConfluencePublisher implements TopologyPublisher {

    static final String HASH_KEY = "castle-topology-hash";

    /** Seam for tests. */
    static Function<String, String> env = System::getenv;

    @Override
    public String name() {
        return "confluence";
    }

    @Override
    public Result publish(Publication p, Map<String, String> settings) throws Exception {
        String space = settings.get("space");
        if (space == null || space.isBlank()) {
            throw new IllegalArgumentException("confluence needs 'space', the space key, in the profile entry");
        }
        String title = settings.getOrDefault("page", p.title());
        String url = settings.getOrDefault("url", env.apply("CASTLE_CONFLUENCE_URL"));
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("confluence needs 'url' in the profile entry or $CASTLE_CONFLUENCE_URL");
        }
        ConfluenceApi api = new ConfluenceApi(url, need("CASTLE_CONFLUENCE_USER"), need("CASTLE_CONFLUENCE_TOKEN"));

        String imageFormat = settings.getOrDefault("image-format", "svg");
        if (!imageFormat.equals("svg") && !imageFormat.equals("png")) {
            throw new IllegalArgumentException("confluence image-format must be svg or png");
        }
        String command = settings.get("image-command");
        boolean withImage = command != null && !command.isBlank();
        String imageFile = withImage ? "castle-topology." + imageFormat : null;
        int width = Integer.parseInt(settings.getOrDefault("image-width", String.valueOf(ConfluencePage.DEFAULT_IMAGE_WIDTH)));
        String body = ConfluencePage.storage(title, p.format(), p.text(), imageFile, width, p.topology());
        // The body holds the diagram source, so it decides whether anything changed. The image is
        // left out on purpose: renderers may not write the same bytes twice for the same source.
        String hash = hash(body + "\n" + (withImage ? command : ""), null);

        String spaceId = api.spaceId(space);
        Optional<ConfluenceApi.Page> existing = api.findPage(spaceId, title);
        ConfluenceApi.Page page;
        Optional<ConfluenceApi.Property> property = Optional.empty();
        if (existing.isPresent()) {
            page = existing.get();
            property = api.property(page.id(), HASH_KEY);
            if (property.isPresent() && hash.equals(unquote(property.get().value()))) {
                return new Result(link(url, page), false, "unchanged: Confluence page \"" + title + "\" in " + space);
            }
        } else {
            // Create first with a placeholder so the image can be attached before the body refers to it.
            page = api.createPage(spaceId, settings.get("parent"), title, !withImage ? body : "<p>Castle is writing this page.</p>");
            if (!withImage) {
                api.putProperty(page.id(), HASH_KEY, hash, Optional.empty());
                return new Result(link(url, page), true, "created Confluence page \"" + title + "\" in " + space);
            }
        }
        if (withImage) {
            byte[] image = renderImage(command, p.text(), imageFormat);
            api.putAttachment(page.id(), imageFile, imageFormat.equals("svg") ? "image/svg+xml" : "image/png", image);
        }
        page = api.updatePage(page, body, "Updated by Castle");
        api.putProperty(page.id(), HASH_KEY, hash, property);
        return new Result(link(url, page), true,
                (existing.isPresent() ? "updated" : "created") + " Confluence page \"" + title + "\" in " + space);
    }

    private static String need(String var) {
        String v = env.apply(var);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("confluence needs $" + var);
        }
        return v;
    }

    private static String link(String url, ConfluenceApi.Page page) {
        String s = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
        return (s.endsWith("/wiki") ? s : s + "/wiki") + "/pages/viewpage.action?pageId=" + page.id();
    }

    /** Property values come back as JSON; a string value may keep its quotes. */
    private static String unquote(String v) {
        return v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"") ? v.substring(1, v.length() - 1) : v;
    }

    static String hash(String body, byte[] image) throws Exception {
        MessageDigest d = MessageDigest.getInstance("SHA-256");
        d.update(body.getBytes(StandardCharsets.UTF_8));
        if (image != null) {
            d.update(image);
        }
        return HexFormat.of().formatHex(d.digest());
    }

    /**
     * Removes secrets from the image command's environment. The command is often a tool fetched at
     * run time (such as {@code npx @mermaid-js/mermaid-cli}), so it must not see Castle's or the CI's
     * credentials: every {@code CASTLE_*} variable, the usual CI tokens, and any variable whose name
     * says it holds a token, secret, password or key.
     */
    static void scrub(Map<String, String> environment) {
        environment.keySet().removeIf(ConfluencePublisher::secretName);
    }

    static boolean secretName(String name) {
        String n = name.toUpperCase(java.util.Locale.ROOT);
        return n.startsWith("CASTLE_") || n.startsWith("CI_JOB_") || n.startsWith("ATLASSIAN_")
                || n.contains("TOKEN") || n.contains("SECRET") || n.contains("PASSWORD") || n.contains("PASSWD")
                || n.endsWith("_KEY") || n.contains("API_KEY") || n.contains("CREDENTIAL");
    }

    /**
     * Splits a command line into words at spaces. Double quotes keep spaces inside a word, so a path
     * such as {@code "C:\\Program Files\\nodejs\\npx.cmd"} stays one word. No shell is involved.
     */
    static List<String> words(String command) {
        List<String> out = new ArrayList<>();
        StringBuilder w = new StringBuilder();
        boolean quoted = false;
        boolean any = false;
        for (char c : command.trim().toCharArray()) {
            if (c == '"') {
                quoted = !quoted;
                any = true;
            } else if (Character.isWhitespace(c) && !quoted) {
                if (any) {
                    out.add(w.toString());
                    w.setLength(0);
                    any = false;
                }
            } else {
                w.append(c);
                any = true;
            }
        }
        if (quoted) {
            throw new IllegalArgumentException("image-command has an unclosed quote: " + command);
        }
        if (any) {
            out.add(w.toString());
        }
        return out;
    }

    /** Runs the image command on a temporary copy of the text and returns the image it wrote. */
    static byte[] renderImage(String command, String text, String imageFormat) throws IOException, InterruptedException {
        Path dir = Files.createTempDirectory("castle-confluence");
        try {
            Path in = dir.resolve("topology.txt");
            Path out = dir.resolve("topology." + imageFormat);
            Files.writeString(in, text == null ? "" : text);
            List<String> argv = new ArrayList<>();
            for (String part : words(command)) {
                argv.add(part.replace("{in}", in.toString()).replace("{out}", out.toString()));
            }
            ProcessBuilder pb = new ProcessBuilder(argv).redirectErrorStream(true).redirectOutput(dir.resolve("log.txt").toFile());
            scrub(pb.environment());
            Process proc = pb.start();
            if (!proc.waitFor(180, TimeUnit.SECONDS)) {
                proc.destroyForcibly();
                throw new IOException("image-command did not finish in 180 seconds: " + command);
            }
            if (proc.exitValue() != 0 || !Files.exists(out)) {
                String log = Files.readString(dir.resolve("log.txt"));
                throw new IOException("image-command failed (exit " + proc.exitValue() + "): " + command
                        + (log.isBlank() ? "" : "\n" + (log.length() > 500 ? log.substring(0, 500) : log)));
            }
            return Files.readAllBytes(out);
        } finally {
            try (var walk = Files.walk(dir)) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete());
            }
        }
    }
}
