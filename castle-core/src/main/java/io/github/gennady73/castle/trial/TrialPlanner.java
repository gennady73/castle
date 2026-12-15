package io.github.gennady73.castle.trial;

import io.github.gennady73.castle.model.AsyncApiReader;
import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.policy.Profile;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Derives a {@link TrialPlan} from a model and the profile. Pure: no files, no network.
 *
 * <ul>
 *   <li>Each {@code send} operation becomes a producer at {@code messagesPerSecond x peakFactor}
 *       with {@code avgMessageBytes} messages. Thresholds: throughput, p99 produce latency, error rate.</li>
 *   <li>Each {@code receive} operation becomes a consumer with its group. Thresholds: p99 end-to-end
 *       latency, consumer lag ({@code maxConsumerLag}), and that it received what was sent.</li>
 *   <li>A topic the model reads but does not write gets a synthetic feed, so its consumer has data.</li>
 *   <li>Negative tests: a reader cannot write, a reader cannot use a group it was not granted, a
 *       writer cannot read, and a principal with no grants can neither read nor write.</li>
 * </ul>
 */
public final class TrialPlanner {

    private static final int DEFAULT_MESSAGE_BYTES = 512;

    private TrialPlanner() {
    }

    public static TrialPlan plan(String modelText, Profile profile) {
        return plan(AsyncApiReader.read(modelText).model(), profile);
    }

    public static TrialPlan plan(CastleModel model, Profile profile) {
        Profile.Trial t = profile.trial();
        List<String> notes = new ArrayList<>();
        Map<String, TrialPlan.Topic> topics = new LinkedHashMap<>();
        List<TrialPlan.Producer> producers = new ArrayList<>();
        List<TrialPlan.Consumer> consumers = new ArrayList<>();
        List<TrialPlan.Threshold> thresholds = new ArrayList<>();
        List<TrialPlan.NegativeTest> negatives = new ArrayList<>();

        Set<String> written = new LinkedHashSet<>();
        Map<String, Set<String>> writersByTopic = new LinkedHashMap<>();
        Map<String, Set<String>> readersByTopic = new LinkedHashMap<>();

        for (CastleModel.Operation op : model.operations()) {
            Optional<CastleModel.Channel> ch = model.channel(op.channelId());
            if (ch.isEmpty() || ch.get().address() == null) {
                notes.add("Operation " + op.id() + " has no channel address and is not part of the trial.");
                continue;
            }
            String topic = ch.get().address();
            if (op.principal() == null) {
                notes.add("Operation " + op.id() + " names no principal and is not part of the trial.");
                continue;
            }
            topics.putIfAbsent(topic, new TrialPlan.Topic(topic, partitions(ch.get()), owned(model, ch.get())));
            if (op.isSend()) {
                written.add(topic);
                writersByTopic.computeIfAbsent(topic, k -> new LinkedHashSet<>()).add(op.principal());
                Rate r = rate(op, profile, notes);
                String id = "send:" + op.id();
                producers.add(new TrialPlan.Producer(id, topic, op.principal(), r.perSecond, r.bytes, false,
                        op.pointer()));
                thresholds.add(new TrialPlan.Threshold(id + ":throughput", TrialPlan.Metric.THROUGHPUT, id,
                        round(r.perSecond * t.minThroughputRatio()),
                        r.source + " x profile trial.minThroughputRatio " + t.minThroughputRatio(), op.pointer()));
                thresholds.add(new TrialPlan.Threshold(id + ":produce-p99", TrialPlan.Metric.PRODUCE_P99_MS, id,
                        t.maxProduceP99Ms(), "profile trial.maxProduceP99Ms", op.pointer()));
                thresholds.add(new TrialPlan.Threshold(id + ":errors", TrialPlan.Metric.ERROR_RATE, id,
                        t.maxErrorRate(), "profile trial.maxErrorRate", op.pointer()));
            } else if (op.isReceive()) {
                readersByTopic.computeIfAbsent(topic, k -> new LinkedHashSet<>()).add(op.principal());
                String group = op.group() != null ? op.group() : op.principal();
                String id = "receive:" + op.id();
                consumers.add(new TrialPlan.Consumer(id, topic, op.principal(), group, op.pointer()));
                long lag = op.rates() != null && op.rates().get("maxConsumerLag") instanceof Number n
                        ? n.longValue() : t.maxConsumerLag();
                String lagSource = op.rates() != null && op.rates().get("maxConsumerLag") instanceof Number
                        ? "x-castle-rates.maxConsumerLag" : "profile trial.maxConsumerLag";
                thresholds.add(new TrialPlan.Threshold(id + ":end-to-end-p99", TrialPlan.Metric.END_TO_END_P99_MS, id,
                        t.maxEndToEndP99Ms(), "profile trial.maxEndToEndP99Ms", op.pointer()));
                thresholds.add(new TrialPlan.Threshold(id + ":lag", TrialPlan.Metric.CONSUMER_LAG, id, lag,
                        lagSource, op.pointer()));
                thresholds.add(new TrialPlan.Threshold(id + ":delivered", TrialPlan.Metric.DELIVERED, id, 0.99,
                        "Castle: a consumer receives at least 99% of what was sent during the run", op.pointer()));
            }
        }

        // Topics the model only reads get a synthetic feed, so their consumers have something to read.
        for (String topic : readersByTopic.keySet()) {
            if (!written.contains(topic)) {
                producers.add(new TrialPlan.Producer("feed:" + topic, topic, TrialPlan.FEEDER,
                        t.feedMessagesPerSecond(), DEFAULT_MESSAGE_BYTES, true, null));
                notes.add("The model only reads " + topic + ", so " + TrialPlan.FEEDER + " feeds it with synthetic"
                        + " messages at " + fmt(t.feedMessagesPerSecond()) + " msg/s (profile trial.feedMessagesPerSecond).");
            }
        }

        // Negative tests: the access design must refuse these.
        readersByTopic.forEach((topic, readers) -> {
            for (String p : readers) {
                if (!writersByTopic.getOrDefault(topic, Set.of()).contains(p)) {
                    negatives.add(new TrialPlan.NegativeTest("reader-cannot-write:" + p + ":" + topic,
                            p + " reads " + topic + " but cannot write to it", p, TrialPlan.Action.WRITE, topic, null));
                }
                negatives.add(new TrialPlan.NegativeTest("foreign-group-refused:" + p + ":" + topic,
                        p + " cannot read " + topic + " with a group it was not granted", p, TrialPlan.Action.READ,
                        topic, TrialPlan.FOREIGN_GROUP));
            }
        });
        writersByTopic.forEach((topic, writers) -> {
            for (String p : writers) {
                if (!readersByTopic.getOrDefault(topic, Set.of()).contains(p)) {
                    negatives.add(new TrialPlan.NegativeTest("writer-cannot-read:" + p + ":" + topic,
                            p + " writes " + topic + " but cannot read it", p, TrialPlan.Action.READ, topic, null));
                }
            }
        });
        for (String topic : topics.keySet()) {
            negatives.add(new TrialPlan.NegativeTest("unknown-cannot-write:" + topic,
                    "a principal with no grants cannot write to " + topic, TrialPlan.NOBODY, TrialPlan.Action.WRITE,
                    topic, null));
            negatives.add(new TrialPlan.NegativeTest("unknown-cannot-read:" + topic,
                    "a principal with no grants cannot read " + topic, TrialPlan.NOBODY, TrialPlan.Action.READ, topic,
                    null));
        }

        if (producers.isEmpty() && consumers.isEmpty()) {
            notes.add("The model has no operation with a channel and a principal, so there is no load to run.");
        }
        return new TrialPlan(model.info().title(), model.hash(), profile.contentHash(), t.durationSeconds(), t.warmupSeconds(),
                List.copyOf(topics.values()), List.copyOf(producers), List.copyOf(consumers), List.copyOf(thresholds),
                List.copyOf(negatives), List.copyOf(notes));
    }

    private record Rate(double perSecond, int bytes, String source) {
    }

    private static Rate rate(CastleModel.Operation op, Profile profile, List<String> notes) {
        Map<String, Object> r = op.rates();
        if (r != null && r.get("messagesPerSecond") instanceof Number mps) {
            double peak = r.get("peakFactor") instanceof Number pf ? pf.doubleValue() : 1;
            int bytes = r.get("avgMessageBytes") instanceof Number b ? b.intValue() : DEFAULT_MESSAGE_BYTES;
            if (!(r.get("avgMessageBytes") instanceof Number)) {
                notes.add("Operation " + op.id() + " sets no avgMessageBytes; the trial sends " + DEFAULT_MESSAGE_BYTES
                        + "-byte messages.");
            }
            return new Rate(round(mps.doubleValue() * peak), bytes,
                    "x-castle-rates " + fmt(mps.doubleValue()) + " msg/s x peakFactor " + fmt(peak));
        }
        Profile.Rates d = profile.defaultRates();
        if (d != null) {
            notes.add("Operation " + op.id() + " declares no rates; the trial uses the profile's defaults.rates.");
            return new Rate(round(d.messagesPerSecond() * d.peakFactor()), (int) d.avgMessageBytes(),
                    "profile defaults.rates " + fmt(d.messagesPerSecond()) + " msg/s x peakFactor " + fmt(d.peakFactor()));
        }
        notes.add("Operation " + op.id() + " declares no rates and the profile has no defaults.rates; the trial"
                + " sends 1 msg/s, which proves access but not capacity.");
        return new Rate(1, DEFAULT_MESSAGE_BYTES, "no rates declared: 1 msg/s");
    }

    private static int partitions(CastleModel.Channel ch) {
        Object p = ch.topicSettings().get("partitions");
        return p instanceof Number n && n.intValue() > 0 ? n.intValue() : 1;
    }

    /** Whether the model provisions the topic: it writes to it or sets its settings. Informational only. */
    private static boolean owned(CastleModel model, CastleModel.Channel ch) {
        return model.operationsOn(ch.id()).stream().anyMatch(CastleModel.Operation::isSend)
                || !ch.topicSettings().isEmpty();
    }

    static double round(double d) {
        return Math.round(d * 100) / 100.0;
    }

    static String fmt(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }
}
