package io.github.gennady73.castle.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CastleCliTest {

    private static final Path EX = Path.of("..", "examples", "orders-warehouse");

    private final StringWriter out = new StringWriter();
    private final StringWriter err = new StringWriter();

    private static String ex(String name) {
        return EX.resolve(name).toString();
    }

    /** Runs the CLI with captured output, so the build log stays clean. */
    private int run(String... args) {
        out.getBuffer().setLength(0);
        err.getBuffer().setLength(0);
        return CastleCli.run(new PrintWriter(out, true), new PrintWriter(err, true), args);
    }

    @Test
    void exitCodesFollowTheVerdict(@TempDir Path tmp) throws IOException {
        Path verdict = tmp.resolve("verdict.json");
        assertEquals(CastleCli.EXIT_NEEDS_APPROVAL, run("check", ex("warehouse-service.asyncapi.yaml"),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json"), "--out", verdict.toString()));
        assertTrue(out.toString().startsWith("NEEDS_APPROVAL  level 3"), out.toString());
        assertTrue(Files.readString(verdict).contains("\"requiredApprovals\""));

        assertEquals(CastleCli.EXIT_PASS, run("check", ex("orders-service.asyncapi.yaml"),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json")));

        assertEquals(CastleCli.EXIT_NEEDS_APPROVAL, run("approvals", "--verdict", verdict.toString(),
                "--approvals", ex("approvals-teammate-only.json"), "--catalog", ex("catalog.json")));
        assertTrue(out.toString().contains("requester's own approval does not count"));
        assertEquals(CastleCli.EXIT_PASS, run("approvals", "--verdict", verdict.toString(),
                "--approvals", ex("approvals-owner.json"), "--catalog", ex("catalog.json")));
        assertTrue(out.toString().contains("approved by olivia"));
    }

    @Test
    void failingModelExitsOneAndNamesTheLine(@TempDir Path tmp) throws IOException {
        Path model = tmp.resolve("bad.yaml");
        Files.writeString(model, Files.readString(EX.resolve("warehouse-service.asyncapi.yaml"))
                .replace("team-warehouse", "team-nobody"));
        assertEquals(CastleCli.EXIT_FAIL, run("check", model.toString(),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json")));
        assertTrue(out.toString().contains("bad.yaml:7:19: Owner team 'team-nobody' does not exist"), out.toString());
    }

    @Test
    void markdownFormatIsAReadableReport() {
        assertEquals(CastleCli.EXIT_NEEDS_APPROVAL, run("check", ex("warehouse-service.asyncapi.yaml"),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json"), "--format", "markdown"));
        String md = out.toString();
        assertTrue(md.startsWith("### Castle check: NEEDS_APPROVAL at level 3"), md);
        assertTrue(md.chars().allMatch(c -> c < 0x2000), "no icons or emoji in the report");
        assertTrue(md.contains("| `owner-exists` | ownership | 1 | PASS |"), md);
        assertTrue(md.contains("- [ ] **team-orders** (`owner-approves-access`)"), md);
    }

    @Test
    void catalogBuildWritesOnceThenReportsUnchanged(@TempDir Path tmp) {
        Path out = tmp.resolve("catalog.json");
        String[] args = {"catalog", "build", "--config", ex("platform/catalog-sources.yaml"), "--out", out.toString()};
        assertEquals(0, run(args));
        assertTrue(this.out.toString().startsWith("wrote"), this.out.toString());
        assertEquals(0, run(args));
        assertTrue(this.out.toString().startsWith("unchanged sha256:"), this.out.toString());
    }

    @Test
    void missingFileIsBadInput() {
        assertEquals(CastleCli.EXIT_USAGE, run("check", "does-not-exist.yaml"));
        assertTrue(err.toString().contains("Cannot read does-not-exist.yaml"));
        assertEquals("", out.toString());
    }

    @Test
    void otherCommandsRun() {
        assertEquals(0, run("hash", ex("orders-service.asyncapi.yaml")));
        assertTrue(out.toString().startsWith("sha256:"));
        assertEquals(0, run("diagram", ex("warehouse-service.asyncapi.yaml"), "--markdown"));
        assertTrue(out.toString().startsWith("```mermaid"));
        assertEquals(0, run("complete", ex("warehouse-service.asyncapi.yaml"), "--line", "6",
                "--column", "20", "--catalog", ex("catalog.json")));
    }
}
