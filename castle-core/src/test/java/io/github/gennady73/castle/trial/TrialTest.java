package io.github.gennady73.castle.trial;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.Fixtures;
import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.approval.Approvals;
import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.policy.Profile;
import io.github.gennady73.castle.policy.Verdict;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TrialTest {

    private final Castle castle = new Castle();
    private final Catalog catalog = Fixtures.catalog();

    private static Profile requiring() {
        return Profile.fromYaml(Fixtures.read("profile.yaml").replace("  roles:",
                "  trial: { required: true, durationSeconds: 30 }\n  roles:"));
    }

    @Test
    void plansLoadFromRatesAndPeakFactor() {
        TrialPlan plan = castle.trialPlan(Fixtures.orders(), Fixtures.profile());
        assertEquals(1, plan.producers().size());
        TrialPlan.Producer p = plan.producers().get(0);
        assertEquals("orders.order-created.v1", p.topic());
        assertEquals("orders-service", p.principal());
        assertEquals(600, p.messagesPerSecond(), 0.001); // 200 x peakFactor 3
        assertEquals(1024, p.messageBytes());
        TrialPlan.Threshold throughput = plan.thresholds().stream()
                .filter(t -> t.metric() == TrialPlan.Metric.THROUGHPUT).findFirst().orElseThrow();
        assertEquals(570, throughput.limit(), 0.001); // 95 % of 600
        assertEquals(12, plan.topics().get(0).partitions());
        assertEquals(castle.hash(Fixtures.orders()), plan.modelHash());
        assertTrue(plan.negatives().stream().anyMatch(n -> n.id().equals("writer-cannot-read:orders-service:orders.order-created.v1")
                && n.group() == null)); // without a group, so the topic permission is what is tested
        assertEquals(10, plan.warmupSeconds());
        assertTrue(plan.negatives().stream().anyMatch(n -> n.principal().equals(TrialPlan.NOBODY)
                && n.action() == TrialPlan.Action.WRITE));
    }

    @Test
    void readOnlyTopicGetsAFeedAndReaderNegativeTests() {
        TrialPlan plan = castle.trialPlan(Fixtures.warehouse(), Fixtures.profile());
        assertTrue(plan.producers().stream().anyMatch(p -> p.synthetic() && p.topic().equals("orders.order-created.v1")
                && p.principal().equals(TrialPlan.FEEDER)));
        assertTrue(plan.producers().stream().noneMatch(p -> p.synthetic()
                && p.topic().equals("warehouse.stock-reserved.v1")));
        TrialPlan.Consumer c = plan.consumers().get(0);
        assertEquals("warehouse-service", c.group());
        assertTrue(plan.negatives().stream().anyMatch(n -> n.id().equals(
                "reader-cannot-write:warehouse-service:orders.order-created.v1")));
        assertTrue(plan.negatives().stream().anyMatch(n -> n.group() != null
                && n.group().equals(TrialPlan.FOREIGN_GROUP)));
        // synthetic feeds carry no throughput threshold of their own
        assertTrue(plan.thresholds().stream().noneMatch(t -> t.subject().startsWith("feed:")));
        assertTrue(plan.notes().stream().anyMatch(n -> n.contains(TrialPlan.FEEDER)));
    }

    @Test
    void planHashIsStableAndChangesWithTheModel() {
        TrialPlan a = castle.trialPlan(Fixtures.orders(), Fixtures.profile());
        TrialPlan b = castle.trialPlan(Fixtures.orders(), Fixtures.profile());
        TrialPlan c = castle.trialPlan(Fixtures.orders().replace("messagesPerSecond: 200", "messagesPerSecond: 300"),
                Fixtures.profile());
        assertEquals(a.hash(), b.hash());
        assertFalse(a.hash().equals(c.hash()));
    }

    @Test
    void passingMeasurementsGivePassingEvidence() {
        TrialPlan plan = castle.trialPlan(Fixtures.warehouse(), requiring());
        Evidence e = castle.evidence(plan, measured(plan, 1.0, true));
        assertEquals(Evidence.Outcome.PASS, e.outcome(), e.failed().toString());
        assertEquals(plan.modelHash(), e.modelHash());
        assertEquals(plan.hash(), e.planHash());
    }

    @Test
    void slowProducerFailsThroughput() {
        TrialPlan plan = castle.trialPlan(Fixtures.orders(), Fixtures.profile());
        Evidence e = castle.evidence(plan, measured(plan, 0.5, true));
        assertEquals(Evidence.Outcome.FAIL, e.outcome());
        assertEquals(List.of("send:publishOrderCreated:throughput"), e.failed().stream().map(Evidence.Check::id).toList());
    }

    @Test
    void allowedNegativeTestFailsAndMissingMeasurementFails() {
        TrialPlan plan = castle.trialPlan(Fixtures.warehouse(), Fixtures.profile());
        Evidence allowed = castle.evidence(plan, measured(plan, 1.0, false));
        assertEquals(Evidence.Outcome.FAIL, allowed.outcome());
        assertTrue(allowed.failed().stream().allMatch(c -> c.kind().equals("NEGATIVE")));

        Measurements empty = new Measurements("r0", plan.hash(), "t", null, null, List.of(), List.of(), List.of(), List.of());
        Evidence missing = castle.evidence(plan, empty);
        assertEquals(Evidence.Outcome.FAIL, missing.outcome());
        assertTrue(missing.checks().stream().allMatch(c -> c.status() == Evidence.Status.MISSING));
    }

    @Test
    void trialIsNotRequiredUnlessTheProfileSaysSo() {
        Verdict v = castle.check("w", Fixtures.warehouse(), Fixtures.profile(), catalog);
        assertTrue(v.controls().stream().noneMatch(c -> c.id().equals("trial-run")));
        ApprovalResult r = castle.approvals(v, new Approvals("wen", null, List.of("olivia")), catalog, null);
        assertEquals(ApprovalResult.Outcome.MERGEABLE, r.outcome());
    }

    @Test
    void levelThreeWaitsForPassingEvidenceOfTheSameModel() {
        Profile profile = requiring();
        Verdict v = castle.check("w", Fixtures.warehouse(), profile, catalog);
        assertTrue(v.controls().stream().anyMatch(c -> c.id().equals("trial-run")
                && c.status() == Verdict.Status.AT_APPROVAL));
        Approvals owner = new Approvals("wen", null, List.of("olivia"));

        ApprovalResult none = castle.approvals(v, owner, catalog, null);
        assertEquals(ApprovalResult.Outcome.WAITING, none.outcome());
        ApprovalResult.Item trial = none.items().stream().filter(i -> i.control().equals("trial-run")).findFirst().orElseThrow();
        assertNull(trial.satisfiedBy());

        TrialPlan plan = castle.trialPlan(Fixtures.warehouse(), profile);
        Evidence pass = castle.evidence(plan, measured(plan, 1.0, true));
        ApprovalResult ok = castle.approvals(v, owner, catalog, pass);
        assertEquals(ApprovalResult.Outcome.MERGEABLE, ok.outcome(), ok.toString());
        assertEquals("trial run run-1", ok.items().stream().filter(i -> i.control().equals("trial-run"))
                .findFirst().orElseThrow().satisfiedBy());

        TrialPlan otherPlan = castle.trialPlan(Fixtures.orders(), profile);
        Evidence stale = castle.evidence(otherPlan, measured(otherPlan, 1.0, true));
        ApprovalResult staleResult = castle.approvals(v, owner, catalog, stale);
        assertEquals(ApprovalResult.Outcome.WAITING, staleResult.outcome());
        assertTrue(staleResult.messages().stream().anyMatch(m -> m.contains("Run the trial again")));

        Evidence failed = castle.evidence(plan, measured(plan, 0.1, true));
        assertEquals(ApprovalResult.Outcome.BLOCKED, castle.approvals(v, owner, catalog, failed).outcome());
    }

    @Test
    void failedEvidenceBlocksEvenWhenNotRequired() {
        Verdict v = castle.check("o", Fixtures.orders().replace("x-castle-environment: prod", "x-castle-environment: dev"),
                Fixtures.profile(), catalog);
        TrialPlan plan = castle.trialPlan(Fixtures.orders().replace("x-castle-environment: prod", "x-castle-environment: dev"),
                Fixtures.profile());
        Evidence failed = castle.evidence(plan, measured(plan, 0.1, true));
        assertEquals(ApprovalResult.Outcome.BLOCKED,
                castle.approvals(v, new Approvals("olivia", null, List.of()), catalog, failed).outcome());
    }

    @Test
    void profileRejectsOutOfRangeTrialSettings() {
        assertThrows(IllegalArgumentException.class, () -> Profile.fromYaml("trial: { minThroughputRatio: 2 }"));
        assertEquals(Profile.Trial.DEFAULT, Profile.fromYaml("default: 1").trial());
        assertEquals(45, Profile.fromYaml("trial: { durationSeconds: 45 }").trial().durationSeconds());
        assertThrows(IllegalArgumentException.class,
                () -> Profile.fromYaml("trial: { durationSeconds: 10, warmupSeconds: 10 }"));
    }

    /** Measurements that meet every threshold at {@code speed} = 1, with negatives denied or allowed. */
    static Measurements measured(TrialPlan plan, double speed, boolean denied) {
        List<Measurements.ProducerResult> producers = new ArrayList<>();
        for (TrialPlan.Producer p : plan.producers()) {
            long sent = Math.round(p.messagesPerSecond() * plan.durationSeconds() * speed);
            producers.add(new Measurements.ProducerResult(p.id(), sent, sent, 0, plan.durationSeconds(),
                    p.messagesPerSecond() * speed, 3, 12, null));
        }
        List<Measurements.ConsumerResult> consumers = plan.consumers().stream()
                .map(c -> new Measurements.ConsumerResult(c.id(), 1000, 1000, 5, 40, 20, null)).toList();
        List<Measurements.NegativeResult> negatives = plan.negatives().stream()
                .map(n -> new Measurements.NegativeResult(n.id(),
                        denied ? Measurements.Observed.DENIED : Measurements.Observed.ALLOWED, "test")).toList();
        return new Measurements("run-1", plan.hash(), "test-tier", "2026-12-15T00:00:00Z", "2026-12-15T00:01:00Z",
                producers, consumers, negatives, List.of());
    }
}
