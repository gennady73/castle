package io.github.gennady73.castle.trial;

import java.util.List;

/**
 * The result of a trial run, tied to the model hash. Stored as a CI artifact and summarized in
 * the merge request at levels 0 to 3 (ADR 0005); kept in an S3 store with Object Lock at levels 4
 * and 5. If the model changes, the evidence is stale and the trial must run again.
 */
public record Evidence(
        String castleVersion,
        String model,
        String modelHash,
        String profileHash,
        String planHash,
        String runId,
        String tier,
        String startedAt,
        String finishedAt,
        Outcome outcome,
        List<Check> checks,
        List<String> notes) {

    public enum Outcome { PASS, FAIL }

    public enum Status {
        PASS,
        FAIL,
        /** The run has no measurement for this check, which counts as a failure. */
        MISSING
    }

    /**
     * One threshold or negative test.
     *
     * @param kind the metric, or {@code NEGATIVE} for an access test
     * @param expected the condition, such as {@code >= 570 msg/s} or {@code denied}
     * @param actual what the run measured
     */
    public record Check(String id, String kind, String subject, String expected, String actual, Status status,
            String source) {
    }

    public List<Check> failed() {
        return checks.stream().filter(c -> c.status() != Status.PASS).toList();
    }
}
