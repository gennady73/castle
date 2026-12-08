package io.github.gennady73.castle.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CastleCliTest {

    private static final Path EX = Path.of("..", "examples", "orders-warehouse");

    private static String ex(String name) {
        return EX.resolve(name).toString();
    }

    @Test
    void exitCodesFollowTheVerdict(@TempDir Path tmp) throws IOException {
        Path verdict = tmp.resolve("verdict.json");
        assertEquals(CastleCli.EXIT_NEEDS_APPROVAL, CastleCli.run("check", ex("warehouse-service.asyncapi.yaml"),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json"), "--out", verdict.toString()));
        assertTrue(Files.readString(verdict).contains("\"requiredApprovals\""));
        assertEquals(CastleCli.EXIT_PASS, CastleCli.run("check", ex("orders-service.asyncapi.yaml"),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json")));

        assertEquals(CastleCli.EXIT_NEEDS_APPROVAL, CastleCli.run("approvals", "--verdict", verdict.toString(),
                "--approvals", ex("approvals-teammate-only.json"), "--catalog", ex("catalog.json")));
        assertEquals(CastleCli.EXIT_PASS, CastleCli.run("approvals", "--verdict", verdict.toString(),
                "--approvals", ex("approvals-owner.json"), "--catalog", ex("catalog.json")));
    }

    @Test
    void failingModelExitsOne(@TempDir Path tmp) throws IOException {
        Path model = tmp.resolve("bad.yaml");
        Files.writeString(model, Files.readString(EX.resolve("warehouse-service.asyncapi.yaml"))
                .replace("team-warehouse", "team-nobody"));
        assertEquals(CastleCli.EXIT_FAIL, CastleCli.run("check", model.toString(),
                "--profile", ex("profile.yaml"), "--catalog", ex("catalog.json")));
    }

    @Test
    void missingFileIsBadInput() {
        assertEquals(CastleCli.EXIT_USAGE, CastleCli.run("check", "does-not-exist.yaml"));
    }

    @Test
    void otherCommandsRun() {
        assertEquals(0, CastleCli.run("hash", ex("orders-service.asyncapi.yaml")));
        assertEquals(0, CastleCli.run("diagram", ex("warehouse-service.asyncapi.yaml"), "--markdown"));
        assertEquals(0, CastleCli.run("complete", ex("warehouse-service.asyncapi.yaml"), "--line", "6",
                "--column", "20", "--catalog", ex("catalog.json")));
    }
}
