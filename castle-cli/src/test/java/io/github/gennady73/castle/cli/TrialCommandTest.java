package io.github.gennady73.castle.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.trial.Measurements;
import io.github.gennady73.castle.trial.TrialPlan;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TrialCommandTest {

    private static final Path EX = Path.of("..", "examples", "orders-warehouse");

    private final StringWriter out = new StringWriter();

    private int run(String... args) {
        out.getBuffer().setLength(0);
        return CastleCli.run(new PrintWriter(out, true), new PrintWriter(new StringWriter(), true), args);
    }

    private static String ex(String name) {
        return EX.resolve(name).toString();
    }

    @Test
    void planEvidenceAndApprovalsFitTogether(@TempDir Path tmp) throws Exception {
        Path profile = tmp.resolve("profile.yaml");
        Files.writeString(profile, Files.readString(EX.resolve("profile.yaml"))
                .replace("  roles:", "  trial: { required: true }\n  roles:"));
        Path verdict = tmp.resolve("verdict.json");
        assertEquals(CastleCli.EXIT_NEEDS_APPROVAL, run("check", ex("warehouse-service.asyncapi.yaml"),
                "--profile", profile.toString(), "--catalog", ex("catalog.json"), "--out", verdict.toString()));

        Path plan = tmp.resolve("plan.json");
        assertEquals(CastleCli.EXIT_PASS, run("trial", "plan", ex("warehouse-service.asyncapi.yaml"),
                "--profile", profile.toString(), "--out", plan.toString()));
        assertTrue(out.toString().contains("2 producers, 1 consumers"), out.toString());

        // Without evidence the owner's approval is not enough.
        assertEquals(CastleCli.EXIT_NEEDS_APPROVAL, run("approvals", "--verdict", verdict.toString(),
                "--approvals", ex("approvals-owner.json"), "--catalog", ex("catalog.json")));
        assertTrue(out.toString().contains("trial-run"), out.toString());

        TrialPlan p = Inputs.JSON.readValue(Files.readString(plan), TrialPlan.class);
        Path measurements = tmp.resolve("measurements.json");
        Files.writeString(measurements, Inputs.json(measured(p)));
        Path evidence = tmp.resolve("evidence.json");
        assertEquals(CastleCli.EXIT_PASS, run("trial", "evidence", "--plan", plan.toString(),
                "--measurements", measurements.toString(), "--out", evidence.toString(), "--link", "https://ci/artifact"));
        assertTrue(out.toString().startsWith("### Castle trial run: PASS"), out.toString());
        assertTrue(out.toString().contains("Full evidence: https://ci/artifact."));

        assertEquals(CastleCli.EXIT_PASS, run("approvals", "--verdict", verdict.toString(),
                "--approvals", ex("approvals-owner.json"), "--catalog", ex("catalog.json"),
                "--evidence", evidence.toString()));
        assertTrue(out.toString().contains("trial run ci-1"), out.toString());
    }

    private static Measurements measured(TrialPlan plan) {
        List<Measurements.ProducerResult> producers = plan.producers().stream()
                .map(p -> new Measurements.ProducerResult(p.id(), 100, 100, 0, 60, p.messagesPerSecond(), 2, 9, null))
                .toList();
        List<Measurements.ConsumerResult> consumers = plan.consumers().stream()
                .map(c -> new Measurements.ConsumerResult(c.id(), 100, 100, 4, 30, 5, null)).toList();
        List<Measurements.NegativeResult> negatives = plan.negatives().stream()
                .map(n -> new Measurements.NegativeResult(n.id(), Measurements.Observed.DENIED,
                        "TopicAuthorizationException")).toList();
        return new Measurements("ci-1", plan.hash(), "castle-trial-test", "2026-12-15T06:00:00Z",
                "2026-12-15T06:01:00Z", producers, consumers, negatives, List.of());
    }
}
