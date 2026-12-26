package io.github.gennady73.castle.cli;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.gennady73.castle.policy.Control;
import io.github.gennady73.castle.policy.ControlCatalogue;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/** Keeps the Claude Code plugin's instructions in step with the CLI and controls they describe. */
class ClaudePluginTest {

    private static final Path ROOT = Path.of("..");
    private static final Path PLUGIN = ROOT.resolve("claude-plugin");
    private static final Path SKILL = PLUGIN.resolve("skills/castle");
    private static final Pattern LINK = Pattern.compile("]\\((?!https?:|#)([^)#]+)");

    @Test
    void everyControlIsExplained() throws IOException {
        String findings = Files.readString(SKILL.resolve("references/findings.md"));
        List<String> missing = ControlCatalogue.builtIn().controls().stream().map(Control::id)
                .filter(id -> !findings.contains("| `" + id + "` |")).toList();
        assertEquals(List.of(), missing, "add these controls to " + SKILL.resolve("references/findings.md"));
    }

    @Test
    void exampleCommandsParse() throws IOException {
        int commands = 0;
        for (Path file : markdown()) {
            for (String line : Files.readAllLines(file)) {
                String command = line.strip();
                if (command.startsWith("castle ")) {
                    String[] args = command.substring("castle ".length()).split("\\s+");
                    assertDoesNotThrow(() -> new CommandLine(new CastleCli()).parseArgs(args), file + ": " + command);
                    commands++;
                }
            }
        }
        assertTrue(commands >= 10, "found only " + commands + " example commands");
    }

    @Test
    void linksPointAtFiles() throws IOException {
        for (Path file : markdown()) {
            Matcher m = LINK.matcher(Files.readString(file));
            while (m.find()) {
                assertTrue(Files.exists(file.resolveSibling(m.group(1))), file + " links to " + m.group(1));
            }
        }
    }

    @Test
    void marketplaceListsThePlugin() throws IOException {
        JsonNode entry = Inputs.JSON.readTree(ROOT.resolve(".claude-plugin/marketplace.json").toFile()).at("/plugins/0");
        assertEquals(PLUGIN.normalize(), ROOT.resolve(entry.path("source").asText()).normalize());
        JsonNode plugin = Inputs.JSON.readTree(PLUGIN.resolve(".claude-plugin/plugin.json").toFile());
        assertEquals(plugin.path("name").asText(), entry.path("name").asText());
    }

    private static List<Path> markdown() throws IOException {
        try (Stream<Path> files = Files.walk(PLUGIN)) {
            return files.filter(f -> f.toString().endsWith(".md")).toList();
        }
    }
}
