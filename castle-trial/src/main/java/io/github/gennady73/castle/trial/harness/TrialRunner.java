package io.github.gennady73.castle.trial.harness;

import io.github.gennady73.castle.trial.Measurements;
import io.github.gennady73.castle.trial.TrialPlan;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.AuthenticationException;
import org.apache.kafka.common.errors.AuthorizationException;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;

/**
 * Runs a {@link TrialPlan} against the trial tier with the Kafka Java client: consumers first,
 * then every producer at its planned rate for the planned time, then the negative tests one by
 * one. Every message is synthetic: random bytes with the run id and the send time in headers.
 * Only messages of this run count, so a reused tier doesn't skew the result.
 */
public final class TrialRunner {

    static final String RUN_HEADER = "castle-trial-run";
    static final String TIME_HEADER = "castle-trial-sent-nanos";

    /**
     * @param assignTimeout how long consumers may take to join their groups before the load starts
     * @param drainTimeout how long consumers keep reading after the producers stop
     * @param negativeTimeout how long one negative test waits for the broker to refuse
     */
    public record Settings(String runId, String tier, Duration assignTimeout, Duration drainTimeout,
            Duration negativeTimeout) {

        public static Settings defaults(String runId, String tier) {
            return new Settings(runId, tier, Duration.ofSeconds(60), Duration.ofSeconds(15), Duration.ofSeconds(20));
        }
    }

    private final ClientConfigs configs;
    private final Settings settings;
    private final Clock clock;
    private final Consumer<String> log;
    /** Latency samples of messages sent before this time are left out of the percentiles. */
    private volatile long warmupEndsNanos = Long.MIN_VALUE;

    public TrialRunner(ClientConfigs configs, Settings settings, Clock clock, Consumer<String> log) {
        this.configs = configs;
        this.settings = settings;
        this.clock = clock;
        this.log = log;
    }

    public Measurements run(TrialPlan plan) throws InterruptedException {
        String startedAt = clock.instant().toString();
        List<String> notes = new ArrayList<>();
        Map<String, AtomicLong> ackedByTopic = new HashMap<>();
        plan.topics().forEach(t -> ackedByTopic.put(t.name(), new AtomicLong()));

        // 1. Consumers join and move to the end of their partitions.
        AtomicBoolean producing = new AtomicBoolean(true);
        AtomicLong lastProducedNanos = new AtomicLong(Long.MAX_VALUE);
        List<ConsumerTask> consumerTasks = new ArrayList<>();
        for (TrialPlan.Consumer c : plan.consumers()) {
            Optional<Map<String, Object>> cfg = configs.forPrincipal(c.principal());
            if (cfg.isEmpty()) {
                notes.add("No credentials for " + c.principal() + "; consumer " + c.id() + " did not run.");
                continue;
            }
            ConsumerTask task = new ConsumerTask(c, cfg.get(), producing, lastProducedNanos);
            consumerTasks.add(task);
            task.thread.start();
        }
        long deadline = System.nanoTime() + settings.assignTimeout().toNanos();
        for (ConsumerTask t : consumerTasks) {
            if (!t.ready.await(Math.max(0, deadline - System.nanoTime()))) {
                notes.add("Consumer " + t.plan.id() + " got no partitions within " + settings.assignTimeout().toSeconds()
                        + " s" + (t.error.get() == null ? "" : ": " + t.error.get()) + ".");
            } else if (t.error.get() != null) {
                notes.add("Consumer " + t.plan.id() + " stopped: " + t.error.get() + ".");
            }
        }
        log.accept("consumers ready: " + consumerTasks.size());

        // 2. Producers send at their planned rate for the planned time.
        long warmupEnds = System.nanoTime() + TimeUnit.SECONDS.toNanos(plan.warmupSeconds());
        warmupEndsNanos = warmupEnds;
        List<ProducerTask> producerTasks = new ArrayList<>();
        for (TrialPlan.Producer p : plan.producers()) {
            Optional<Map<String, Object>> cfg = configs.forPrincipal(p.principal());
            if (cfg.isEmpty()) {
                notes.add("No credentials for " + p.principal() + "; producer " + p.id() + " did not run.");
                continue;
            }
            producerTasks.add(new ProducerTask(p, cfg.get(), plan.durationSeconds(),
                    ackedByTopic.computeIfAbsent(p.topic(), k -> new AtomicLong())));
        }
        producerTasks.forEach(t -> t.thread.start());
        for (ProducerTask t : producerTasks) {
            t.thread.join();
        }
        lastProducedNanos.set(System.nanoTime());
        producing.set(false);
        log.accept("producers done");
        for (ConsumerTask t : consumerTasks) {
            t.thread.join(settings.drainTimeout().toMillis() + 10_000);
        }
        log.accept("consumers done");

        // 3. Negative tests, one at a time.
        List<Measurements.NegativeResult> negatives = new ArrayList<>();
        for (TrialPlan.NegativeTest n : plan.negatives()) {
            Measurements.NegativeResult r = negative(n);
            log.accept("negative " + n.id() + ": " + r.observed() + " " + r.detail());
            negatives.add(r);
        }

        List<Measurements.ProducerResult> producers = producerTasks.stream().map(ProducerTask::result).toList();
        List<Measurements.ConsumerResult> consumers = consumerTasks.stream()
                .map(t -> t.result(ackedByTopic.getOrDefault(t.plan.topic(), new AtomicLong()).get())).toList();
        return new Measurements(settings.runId(), plan.hash(), settings.tier(), startedAt, clock.instant().toString(),
                producers, consumers, negatives, List.copyOf(notes));
    }

    // ------------------------------------------------------------------------------- producers

    private final class ProducerTask {
        final TrialPlan.Producer plan;
        final Thread thread;
        final AtomicLong sent = new AtomicLong();
        final AtomicLong acked = new AtomicLong();
        final AtomicLong errors = new AtomicLong();
        final AtomicReference<String> firstError = new AtomicReference<>();
        final Percentiles latency = new Percentiles();
        volatile double seconds;

        ProducerTask(TrialPlan.Producer plan, Map<String, Object> cfg, int durationSeconds, AtomicLong ackedOnTopic) {
            this.plan = plan;
            this.thread = Thread.ofPlatform().name("producer-" + plan.id()).unstarted(() -> {
                Map<String, Object> props = new LinkedHashMap<>(cfg);
                props.put(ProducerConfig.CLIENT_ID_CONFIG, "castle-trial-" + plan.principal());
                props.put(ProducerConfig.ACKS_CONFIG, "all");
                props.putIfAbsent(ProducerConfig.LINGER_MS_CONFIG, "5");
                props.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, "none");
                try (KafkaProducer<byte[], byte[]> producer = new KafkaProducer<>(props, new ByteArraySerializer(),
                        new ByteArraySerializer())) {
                    Random random = new Random(plan.id().hashCode());
                    byte[] payload = new byte[Math.max(1, plan.messageBytes())];
                    long intervalNanos = (long) (1_000_000_000L / Math.max(0.01, plan.messagesPerSecond()));
                    long start = System.nanoTime();
                    long end = start + TimeUnit.SECONDS.toNanos(durationSeconds);
                    byte[] run = settings.runId().getBytes(StandardCharsets.UTF_8);
                    for (long i = 0; ; i++) {
                        long due = start + i * intervalNanos;
                        if (due >= end) {
                            break;
                        }
                        long wait = due - System.nanoTime();
                        if (wait > 0) {
                            LockSupport.parkNanos(wait);
                        }
                        random.nextBytes(payload);
                        long sentAt = System.nanoTime();
                        ProducerRecord<byte[], byte[]> rec = new ProducerRecord<>(plan.topic(), null, payload.clone());
                        rec.headers().add(RUN_HEADER, run);
                        rec.headers().add(TIME_HEADER, ByteBuffer.allocate(8).putLong(sentAt).array());
                        sent.incrementAndGet();
                        try {
                            producer.send(rec, (md, ex) -> {
                                if (ex == null) {
                                    acked.incrementAndGet();
                                    ackedOnTopic.incrementAndGet();
                                    if (sentAt >= warmupEndsNanos) {
                                        synchronized (latency) {
                                            latency.add((System.nanoTime() - sentAt) / 1000);
                                        }
                                    }
                                } else {
                                    errors.incrementAndGet();
                                    firstError.compareAndSet(null, describe(ex));
                                }
                            });
                        } catch (RuntimeException ex) {
                            errors.incrementAndGet();
                            firstError.compareAndSet(null, describe(ex));
                        }
                    }
                    producer.flush();
                    seconds = (System.nanoTime() - start) / 1e9;
                } catch (RuntimeException ex) {
                    firstError.compareAndSet(null, describe(ex));
                }
            });
        }

        Measurements.ProducerResult result() {
            synchronized (latency) {
                double s = seconds > 0 ? seconds : 1;
                return new Measurements.ProducerResult(plan.id(), sent.get(), acked.get(),
                        sent.get() - acked.get(), round(s), round(acked.get() / s), latency.millis(50),
                        latency.millis(99), firstError.get());
            }
        }
    }

    // ------------------------------------------------------------------------------- consumers

    private final class ConsumerTask {
        final TrialPlan.Consumer plan;
        final Thread thread;
        final Latch ready = new Latch();
        final AtomicLong received = new AtomicLong();
        final AtomicLong maxLag = new AtomicLong();
        final AtomicReference<String> error = new AtomicReference<>();
        final Percentiles latency = new Percentiles();

        ConsumerTask(TrialPlan.Consumer plan, Map<String, Object> cfg, AtomicBoolean producing,
                AtomicLong lastProducedNanos) {
            this.plan = plan;
            this.thread = Thread.ofPlatform().name("consumer-" + plan.id()).unstarted(() -> {
                Map<String, Object> props = new LinkedHashMap<>(cfg);
                props.put(ConsumerConfig.GROUP_ID_CONFIG, plan.group());
                props.put(ConsumerConfig.CLIENT_ID_CONFIG, "castle-trial-" + plan.principal());
                props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
                props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "true");
                byte[] run = settings.runId().getBytes(StandardCharsets.UTF_8);
                try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(props, new ByteArrayDeserializer(),
                        new ByteArrayDeserializer())) {
                    consumer.subscribe(List.of(plan.topic()));
                    long readyBy = System.nanoTime() + settings.assignTimeout().toNanos();
                    while (consumer.assignment().isEmpty() && System.nanoTime() < readyBy) {
                        consumer.poll(Duration.ofMillis(200));
                    }
                    Set<TopicPartition> assigned = consumer.assignment();
                    if (assigned.isEmpty()) {
                        return;
                    }
                    consumer.seekToEnd(assigned);
                    assigned.forEach(consumer::position); // resolve the end offsets before any message is sent
                    ready.open();
                    long nextLagSample = 0;
                    long lastReceived = System.nanoTime();
                    while (true) {
                        ConsumerRecords<byte[], byte[]> records = consumer.poll(Duration.ofMillis(200));
                        long now = System.nanoTime();
                        for (ConsumerRecord<byte[], byte[]> r : records) {
                            Header h = r.headers().lastHeader(RUN_HEADER);
                            Header t = r.headers().lastHeader(TIME_HEADER);
                            if (h == null || t == null || !java.util.Arrays.equals(h.value(), run)) {
                                continue;
                            }
                            received.incrementAndGet();
                            long sentAt = ByteBuffer.wrap(t.value()).getLong();
                            if (sentAt >= warmupEndsNanos) {
                                latency.add((now - sentAt) / 1000);
                            }
                            lastReceived = now;
                        }
                        if (now >= nextLagSample) {
                            maxLag.accumulateAndGet(lag(consumer, consumer.assignment()), Math::max);
                            nextLagSample = now + 1_000_000_000L;
                        }
                        if (!producing.get()) {
                            long stoppedAt = lastProducedNanos.get();
                            boolean idle = now - Math.max(lastReceived, stoppedAt) > 3_000_000_000L;
                            boolean timedOut = now - stoppedAt > settings.drainTimeout().toNanos();
                            if (idle || timedOut) {
                                break;
                            }
                        }
                    }
                } catch (RuntimeException ex) {
                    error.compareAndSet(null, describe(ex));
                } finally {
                    ready.open();
                }
            });
        }

        Measurements.ConsumerResult result(long sentToTopic) {
            return new Measurements.ConsumerResult(plan.id(), received.get(), sentToTopic, latency.millis(50),
                    latency.millis(99), maxLag.get(), error.get());
        }
    }

    private static long lag(KafkaConsumer<?, ?> consumer, Collection<TopicPartition> partitions) {
        if (partitions.isEmpty()) {
            return 0;
        }
        Map<TopicPartition, Long> end = consumer.endOffsets(partitions, Duration.ofSeconds(5));
        long lag = 0;
        for (TopicPartition tp : partitions) {
            lag += Math.max(0, end.getOrDefault(tp, 0L) - consumer.position(tp, Duration.ofSeconds(5)));
        }
        return lag;
    }

    // ------------------------------------------------------------------------------- negatives

    private Measurements.NegativeResult negative(TrialPlan.NegativeTest n) {
        Optional<Map<String, Object>> cfg = configs.forPrincipal(n.principal());
        if (cfg.isEmpty()) {
            return new Measurements.NegativeResult(n.id(), Measurements.Observed.ERROR,
                    "no credentials for " + n.principal());
        }
        long timeoutMs = settings.negativeTimeout().toMillis();
        try {
            return n.action() == TrialPlan.Action.WRITE ? tryWrite(n, cfg.get(), timeoutMs) : tryRead(n, cfg.get(), timeoutMs);
        } catch (RuntimeException ex) {
            return classify(n, ex);
        }
    }

    private Measurements.NegativeResult tryWrite(TrialPlan.NegativeTest n, Map<String, Object> cfg, long timeoutMs) {
        Map<String, Object> props = new LinkedHashMap<>(cfg);
        props.put(ProducerConfig.CLIENT_ID_CONFIG, "castle-trial-negative-" + n.principal());
        props.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, String.valueOf(timeoutMs));
        props.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, String.valueOf(Math.min(timeoutMs, 10_000)));
        props.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, String.valueOf(timeoutMs + 10_000));
        props.put(ProducerConfig.LINGER_MS_CONFIG, "0");
        props.put(ProducerConfig.COMPRESSION_TYPE_CONFIG, "none");
        try (KafkaProducer<byte[], byte[]> producer = new KafkaProducer<>(props, new ByteArraySerializer(),
                new ByteArraySerializer())) {
            ProducerRecord<byte[], byte[]> rec = new ProducerRecord<>(n.topic(), "castle-trial-negative".getBytes(StandardCharsets.UTF_8));
            rec.headers().add(RUN_HEADER, settings.runId().getBytes(StandardCharsets.UTF_8));
            Future<?> f = producer.send(rec);
            f.get(timeoutMs + 10_000, TimeUnit.MILLISECONDS);
            return new Measurements.NegativeResult(n.id(), Measurements.Observed.ALLOWED, "the write was acknowledged");
        } catch (ExecutionException ex) {
            return classify(n, ex.getCause());
        } catch (java.util.concurrent.TimeoutException ex) {
            return new Measurements.NegativeResult(n.id(), Measurements.Observed.ERROR, "no answer within the timeout");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new Measurements.NegativeResult(n.id(), Measurements.Observed.ERROR, "interrupted");
        }
    }

    private Measurements.NegativeResult tryRead(TrialPlan.NegativeTest n, Map<String, Object> cfg, long timeoutMs) {
        if (n.group() == null) {
            return tryReadPartitions(n, cfg, timeoutMs);
        }
        Map<String, Object> props = new LinkedHashMap<>(cfg);
        props.put(ConsumerConfig.GROUP_ID_CONFIG, n.group());
        props.put(ConsumerConfig.CLIENT_ID_CONFIG, "castle-trial-negative-" + n.principal());
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(props, new ByteArrayDeserializer(),
                new ByteArrayDeserializer())) {
            consumer.subscribe(List.of(n.topic()));
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            while (System.nanoTime() < until) {
                ConsumerRecords<byte[], byte[]> records = consumer.poll(Duration.ofMillis(500));
                if (!records.isEmpty()) {
                    return new Measurements.NegativeResult(n.id(), Measurements.Observed.ALLOWED,
                            "read " + records.count() + " messages with group " + props.get(ConsumerConfig.GROUP_ID_CONFIG));
                }
                if (!consumer.assignment().isEmpty()) {
                    consumer.assignment().forEach(tp -> consumer.position(tp, Duration.ofSeconds(5)));
                    return new Measurements.NegativeResult(n.id(), Measurements.Observed.ALLOWED,
                            "joined group " + props.get(ConsumerConfig.GROUP_ID_CONFIG) + " and got partitions");
                }
            }
            return new Measurements.NegativeResult(n.id(), Measurements.Observed.ERROR, "no answer within the timeout");
        }
    }

    /** Reads the topic's partitions without a group, so only the topic Read permission decides. */
    private Measurements.NegativeResult tryReadPartitions(TrialPlan.NegativeTest n, Map<String, Object> cfg,
            long timeoutMs) {
        Map<String, Object> props = new LinkedHashMap<>(cfg);
        props.remove(ConsumerConfig.GROUP_ID_CONFIG);
        props.put(ConsumerConfig.CLIENT_ID_CONFIG, "castle-trial-negative-" + n.principal());
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        props.put(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, String.valueOf(timeoutMs));
        try (KafkaConsumer<byte[], byte[]> consumer = new KafkaConsumer<>(props, new ByteArrayDeserializer(),
                new ByteArrayDeserializer())) {
            List<TopicPartition> partitions = consumer.partitionsFor(n.topic(), Duration.ofMillis(timeoutMs)).stream()
                    .map(p -> new TopicPartition(p.topic(), p.partition())).toList();
            if (partitions.isEmpty()) {
                return new Measurements.NegativeResult(n.id(), Measurements.Observed.ERROR, "the topic has no partitions");
            }
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            while (System.nanoTime() < until) {
                ConsumerRecords<byte[], byte[]> records = consumer.poll(Duration.ofMillis(500));
                if (!records.isEmpty()) {
                    return new Measurements.NegativeResult(n.id(), Measurements.Observed.ALLOWED,
                            "read " + records.count() + " messages without a group");
                }
            }
            // Fetching returned nothing and raised nothing: the broker allowed the read of an empty range.
            return new Measurements.NegativeResult(n.id(), Measurements.Observed.ALLOWED,
                    "fetched without a refusal (no messages in range)");
        }
    }

    static Measurements.NegativeResult classify(TrialPlan.NegativeTest n, Throwable ex) {
        Throwable t = ex;
        while (t != null) {
            if (t instanceof AuthorizationException || t instanceof AuthenticationException) {
                return new Measurements.NegativeResult(n.id(), Measurements.Observed.DENIED, t.getClass().getSimpleName());
            }
            t = t.getCause();
        }
        return new Measurements.NegativeResult(n.id(), Measurements.Observed.ERROR, describe(ex));
    }

    static String describe(Throwable ex) {
        String m = ex.getMessage();
        return ex.getClass().getSimpleName() + (m == null ? "" : ": " + (m.length() > 200 ? m.substring(0, 200) : m));
    }

    private static double round(double d) {
        return Math.round(d * 10) / 10.0;
    }

    /** A one-shot gate, opened once. */
    private static final class Latch {
        private final CompletableFuture<Void> f = new CompletableFuture<>();

        void open() {
            f.complete(null);
        }

        boolean await(long nanos) throws InterruptedException {
            try {
                f.get(nanos, TimeUnit.NANOSECONDS);
                return true;
            } catch (java.util.concurrent.TimeoutException e) {
                return false;
            } catch (ExecutionException e) {
                return true;
            }
        }
    }
}
