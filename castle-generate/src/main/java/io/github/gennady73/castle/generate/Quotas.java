package io.github.gennady73.castle.generate;

import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.policy.Profile;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Strimzi {@code KafkaUser} quotas from the rates a model declares ({@code x-castle-rates} on
 * each operation): {@code producerByteRate} is the principal's peak write load over its
 * {@code send} operations, {@code consumerByteRate} its peak read load over its {@code receive}
 * operations, each messagesPerSecond x avgMessageBytes x peakFactor (default 1), times the
 * headroom. A side with an operation whose rates are incomplete gets no quota, and the generated
 * file says why: a guessed quota would throttle a client by surprise.
 *
 * <p>Off unless the profile sets {@code generators.strimzi.quotas}: {@code true} for every
 * environment, or {@code {environments: [test, prod], headroom: 1.5}}.
 */
final class Quotas {

    static final double DEFAULT_HEADROOM = 1.5;

    private final boolean enabled;
    private final List<String> environments;
    private final double headroom;

    private Quotas(boolean enabled, List<String> environments, double headroom) {
        this.enabled = enabled;
        this.environments = environments;
        this.headroom = headroom;
    }

    static Quotas from(Object setting) {
        if (setting == null || Boolean.FALSE.equals(setting)) {
            return new Quotas(false, List.of(), DEFAULT_HEADROOM);
        }
        if (Boolean.TRUE.equals(setting)) {
            return new Quotas(true, List.of(), DEFAULT_HEADROOM);
        }
        if (!(setting instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException("generators.strimzi.quotas must be true, false or an object");
        }
        List<String> envs = m.get("environments") instanceof List<?> l ? l.stream().map(String::valueOf).toList() : List.of();
        double headroom = DEFAULT_HEADROOM;
        if (m.get("headroom") != null) {
            if (!(m.get("headroom") instanceof Number n) || n.doubleValue() < 1) {
                throw new IllegalArgumentException("generators.strimzi.quotas.headroom must be a number of at least 1");
            }
            headroom = n.doubleValue();
        }
        boolean enabled = !Boolean.FALSE.equals(m.get("enabled"));
        return new Quotas(enabled, envs, headroom);
    }

    /** Whether quotas are generated for a model in this environment. */
    boolean applies(String environment) {
        return enabled && (environments.isEmpty() || environments.contains(environment));
    }

    record Result(Map<String, Object> values, List<String> notes) {
    }

    Result forPrincipal(CastleModel model, String principal, Profile.Rates assumed) {
        Map<String, Object> values = new LinkedHashMap<>();
        List<String> notes = new ArrayList<>();
        side(model, principal, true, "producerByteRate", values, notes, assumed);
        side(model, principal, false, "consumerByteRate", values, notes, assumed);
        return new Result(values, notes);
    }

    private void side(CastleModel model, String principal, boolean send, String key, Map<String, Object> values,
            List<String> notes, Profile.Rates assumed) {
        double total = 0;
        boolean any = false;
        for (CastleModel.Operation op : model.operations()) {
            if (!principal.equals(op.principal()) || (send ? !op.isSend() : !op.isReceive())) {
                continue;
            }
            any = true;
            Double bytes = peakBytes(op);
            if (bytes == null && assumed != null) {
                bytes = assumed.peakBytesPerSecond();
                notes.add(key + ": default rate assumed for operation '" + op.id() + "'");
            }
            if (bytes == null) {
                notes.add("No " + key + ": operation '" + op.id()
                        + "' needs x-castle-rates messagesPerSecond and avgMessageBytes");
                return;
            }
            total += bytes;
        }
        if (any) {
            values.put(key, (long) Math.ceil(total * headroom));
        }
    }

    /** messagesPerSecond x avgMessageBytes x peakFactor, or null when a value is missing. */
    static Double peakBytes(CastleModel.Operation op) {
        Double rate = num(op.rates().get("messagesPerSecond"));
        Double size = num(op.rates().get("avgMessageBytes"));
        Object pf = op.rates().get("peakFactor");
        Double factor = pf == null ? Double.valueOf(1) : num(pf);
        return rate == null || size == null || factor == null ? null : rate * size * factor;
    }

    private static Double num(Object v) {
        return v instanceof Number n ? n.doubleValue() : null;
    }

    @Override
    public String toString() {
        return String.format(Locale.ROOT, "quotas(enabled=%s, environments=%s, headroom=%s)", enabled, environments, headroom);
    }
}
