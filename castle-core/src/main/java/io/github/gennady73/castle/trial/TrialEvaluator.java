package io.github.gennady73.castle.trial;

import io.github.gennady73.castle.Castle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Turns a plan and the harness's measurements into {@link Evidence}: pass or fail per threshold
 * and per negative test. Pure. A threshold or negative test without a measurement fails, so a
 * harness that skips something cannot produce passing evidence.
 */
public final class TrialEvaluator {

    private TrialEvaluator() {
    }

    public static Evidence evaluate(TrialPlan plan, Measurements m) {
        List<String> notes = new ArrayList<>(plan.notes());
        notes.addAll(m.notes());
        if (m.planHash() != null && !m.planHash().equals(plan.hash())) {
            notes.add("The measurements were taken for plan " + m.planHash() + ", not " + plan.hash() + ".");
        }
        Map<String, Measurements.ProducerResult> producers = m.producers().stream()
                .collect(Collectors.toMap(Measurements.ProducerResult::id, Function.identity(), (a, b) -> a));
        Map<String, Measurements.ConsumerResult> consumers = m.consumers().stream()
                .collect(Collectors.toMap(Measurements.ConsumerResult::id, Function.identity(), (a, b) -> a));
        Map<String, Measurements.NegativeResult> negatives = m.negatives().stream()
                .collect(Collectors.toMap(Measurements.NegativeResult::id, Function.identity(), (a, b) -> a));

        List<Evidence.Check> checks = new ArrayList<>();
        for (TrialPlan.Threshold t : plan.thresholds()) {
            Double actual = actual(t, producers.get(t.subject()), consumers.get(t.subject()));
            String expected = t.metric().comparison + " " + value(t.metric(), t.limit());
            if (actual == null) {
                checks.add(new Evidence.Check(t.id(), t.metric().name(), t.subject(), expected, "not measured",
                        Evidence.Status.MISSING, t.source()));
            } else {
                checks.add(new Evidence.Check(t.id(), t.metric().name(), t.subject(), expected,
                        value(t.metric(), actual), t.passes(actual) ? Evidence.Status.PASS : Evidence.Status.FAIL,
                        t.source()));
            }
        }
        for (TrialPlan.NegativeTest n : plan.negatives()) {
            Measurements.NegativeResult r = negatives.get(n.id());
            Evidence.Status status = r == null ? Evidence.Status.MISSING
                    : r.observed() == Measurements.Observed.DENIED ? Evidence.Status.PASS : Evidence.Status.FAIL;
            String actual = r == null ? "not tested"
                    : r.observed().name().toLowerCase(Locale.ROOT) + (r.detail() == null ? "" : ": " + r.detail());
            checks.add(new Evidence.Check(n.id(), "NEGATIVE", n.principal(), "denied", actual, status, n.description()));
        }
        boolean pass = !checks.isEmpty() && checks.stream().allMatch(c -> c.status() == Evidence.Status.PASS);
        if (checks.isEmpty()) {
            notes.add("The plan has nothing to check, so the trial cannot pass.");
        }
        return new Evidence(Castle.VERSION, plan.model(), plan.modelHash(), plan.profileHash(), plan.hash(),
                m.runId(), m.tier(), m.startedAt(), m.finishedAt(),
                pass ? Evidence.Outcome.PASS : Evidence.Outcome.FAIL, List.copyOf(checks), List.copyOf(notes));
    }

    private static Double actual(TrialPlan.Threshold t, Measurements.ProducerResult p, Measurements.ConsumerResult c) {
        return switch (t.metric()) {
            case THROUGHPUT -> p == null ? null : p.achievedPerSecond();
            case PRODUCE_P99_MS -> p == null || p.acked() == 0 ? null : p.produceP99Ms();
            case ERROR_RATE -> p == null || p.sent() == 0 ? null : (double) p.errors() / p.sent();
            case END_TO_END_P99_MS -> c == null || c.received() == 0 ? null : c.endToEndP99Ms();
            case CONSUMER_LAG -> c == null ? null : (double) c.maxLag();
            case DELIVERED -> c == null || c.sentToTopic() == 0 ? null
                    : Math.min(1.0, (double) c.received() / c.sentToTopic());
        };
    }

    static String value(TrialPlan.Metric metric, double v) {
        return switch (metric) {
            case ERROR_RATE, DELIVERED -> String.format(Locale.ROOT, "%.2f%%", v * 100);
            case THROUGHPUT -> String.format(Locale.ROOT, "%.1f msg/s", v);
            case CONSUMER_LAG -> String.format(Locale.ROOT, "%d messages", Math.round(v));
            default -> String.format(Locale.ROOT, "%.1f ms", v);
        };
    }
}
