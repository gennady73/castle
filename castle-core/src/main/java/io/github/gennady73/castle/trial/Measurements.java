package io.github.gennady73.castle.trial;

import java.util.List;

/**
 * What the harness observed in the trial tier. Produced by the harness, read by
 * {@link TrialEvaluator}. Times are ISO-8601 strings, so the core reads no clock.
 *
 * @param runId unique per run, such as the CI pipeline and job ids
 * @param planHash the plan the run followed
 * @param tier where it ran: bootstrap address, namespace or cluster name
 */
public record Measurements(
        String runId,
        String planHash,
        String tier,
        String startedAt,
        String finishedAt,
        List<ProducerResult> producers,
        List<ConsumerResult> consumers,
        List<NegativeResult> negatives,
        List<String> notes) {

    /**
     * @param achievedPerSecond acknowledged messages per second over the send window
     * @param produceP99Ms p99 of send to acknowledgement; -1 when nothing was acknowledged
     */
    public record ProducerResult(String id, long sent, long acked, long errors, double seconds,
            double achievedPerSecond, double produceP50Ms, double produceP99Ms, String firstError) {
    }

    /**
     * @param sentToTopic messages acknowledged on the topic during the run, by every producer of the plan
     * @param endToEndP99Ms p99 of send to receipt; -1 when nothing was received
     * @param maxLag highest lag sampled while the load ran
     */
    public record ConsumerResult(String id, long received, long sentToTopic, double endToEndP50Ms,
            double endToEndP99Ms, long maxLag, String firstError) {
    }

    public enum Observed {
        /** The broker refused: an authorization or authentication error. */
        DENIED,
        /** The access worked. */
        ALLOWED,
        /** The test could not tell, for example missing credentials or a timeout. */
        ERROR
    }

    public record NegativeResult(String id, Observed observed, String detail) {
    }
}
