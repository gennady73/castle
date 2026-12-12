package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.topology.publish.TopologyPublisher;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * Writes the view to a file ({@code path}), for a CI artifact, a job summary or another tool to
 * pick up. {@code markdown: true} wraps it in a fenced block.
 */
public final class FilePublisher implements TopologyPublisher {

    @Override
    public String name() {
        return "file";
    }

    @Override
    public Result publish(Publication p, Map<String, String> settings) throws Exception {
        String path = settings.get("path");
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("The file publisher needs 'path'");
        }
        String text = Boolean.parseBoolean(settings.get("markdown")) ? TopologyCommand.fence(p.format(), p.text()) : p.text();
        Path file = Path.of(path);
        if (Files.exists(file) && Files.readString(file, StandardCharsets.UTF_8).equals(text)) {
            return new Result(path, false, "unchanged: " + path);
        }
        Inputs.write(file, text);
        return new Result(path, true, "wrote " + path);
    }
}
