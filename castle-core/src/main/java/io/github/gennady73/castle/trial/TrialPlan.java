package io.github.gennady73.castle.trial;

import io.github.gennady73.castle.model.Canonical;
import java.util.List;

/**
 * What a trial run must do and what it must prove, derived from the model and the profile. The
 * harness reads the plan, runs it in the trial tier and returns {@link Measurements}; the
 * {@link TrialEvaluator} turns both into {@link Evidence}.
 *
 * @param modelHash the model hash the evidence will be tied to
 * @param profileHash the profile the thresholds came from
 * @param durationSeconds how long producers send
 * @param warmupSeconds the first seconds of sending, left out of the latency percentiles
 * @param topics topics the trial tier must have, with the model's partition count
 * @param producers load to generate, one per send operation plus synthetic feeds for read-only topics
 * @param consumers consumers to run, one per receive operation
 * @param thresholds pass conditions, each tied to a producer or consumer
 * @param negatives access the design must refuse
 * @param notes what the plan could not derive and how it filled the gap
 */
public record TrialPlan(
        String model,
        String modelHash,
        String profileHash,
        int durationSeconds,
        int warmupSeconds,
        List<Topic> topics,
        List<Producer> producers,
        List<Consumer> consumers,
        List<Threshold> thresholds,
        List<NegativeTest> negatives,
        List<String> notes) {

    /** The principal with no grants that negative tests use. The trial tier creates it. */
    public static final String NOBODY = "castle-trial-nobody";
    /** The principal that feeds topics the model only reads. The trial tier grants it write on every topic. */
    public static final String FEEDER = "castle-trial-feeder";
    /** A consumer group no model grants, for "another group is refused". */
    public static final String FOREIGN_GROUP = "castle-trial-foreign-group";

    /** @param owned whether the model owns the topic, rather than reading another team's */
    public record Topic(String name, int partitions, boolean owned) {
    }

    /**
     * @param messagesPerSecond the rate to send: the model's rate times its peak factor
     * @param synthetic true for a feed of a topic the model only reads; no throughput threshold applies
     */
    public record Producer(String id, String topic, String principal, double messagesPerSecond, int messageBytes,
            boolean synthetic, String pointer) {
    }

    public record Consumer(String id, String topic, String principal, String group, String pointer) {
    }

    public enum Metric {
        /** Messages per second a producer achieved. */
        THROUGHPUT(">=", "msg/s"),
        /** p99 of send to acknowledgement. */
        PRODUCE_P99_MS("<=", "ms"),
        /** Failed sends over all sends. */
        ERROR_RATE("<=", ""),
        /** p99 of send to receipt. */
        END_TO_END_P99_MS("<=", "ms"),
        /** Highest consumer lag seen, in messages. */
        CONSUMER_LAG("<=", "messages"),
        /** Share of the messages sent to the topic that the consumer received. */
        DELIVERED(">=", "");

        public final String comparison;
        public final String unit;

        Metric(String comparison, String unit) {
            this.comparison = comparison;
            this.unit = unit;
        }
    }

    /**
     * @param subject the producer or consumer id
     * @param source where the limit came from, such as {@code x-castle-rates} or {@code profile trial.maxErrorRate}
     */
    public record Threshold(String id, Metric metric, String subject, double limit, String source, String pointer) {

        public boolean passes(double actual) {
            return metric.comparison.equals(">=") ? actual >= limit : actual <= limit;
        }
    }

    public enum Action { WRITE, READ }

    /**
     * One access the design must refuse: {@code principal} doing {@code action} on {@code topic}.
     * A read with a {@code group} joins that group, so the broker may refuse the group; a read
     * without one reads the partitions directly, so only the topic permission is tested.
     */
    public record NegativeTest(String id, String description, String principal, Action action, String topic,
            String group) {
    }

    /** The hash recorded in evidence, so a reader can tell which plan a run followed. */
    public String hash() {
        return Canonical.hash(this);
    }
}
