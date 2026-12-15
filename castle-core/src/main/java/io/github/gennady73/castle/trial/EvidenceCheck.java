package io.github.gennady73.castle.trial;

/**
 * Whether trial evidence counts for a verdict: it must exist, be for the same model hash, and pass.
 */
public record EvidenceCheck(State state, String message) {

    public enum State {
        /** Passing evidence for this model hash. */
        PASSED,
        /** No evidence was given. */
        MISSING,
        /** Evidence for another model hash: the model changed after the run. */
        STALE,
        /** Evidence for this model hash, and the trial failed. */
        FAILED
    }

    public static EvidenceCheck of(Evidence evidence, String modelHash) {
        if (evidence == null) {
            return new EvidenceCheck(State.MISSING, "No trial evidence for " + modelHash + ". Run the trial.");
        }
        if (!modelHash.equals(evidence.modelHash())) {
            return new EvidenceCheck(State.STALE, "The trial evidence (run " + evidence.runId() + ") is for "
                    + evidence.modelHash() + ", but the model is now " + modelHash + ". Run the trial again.");
        }
        if (evidence.outcome() != Evidence.Outcome.PASS) {
            long failed = evidence.failed().size();
            return new EvidenceCheck(State.FAILED, "The trial run " + evidence.runId() + " failed " + failed + " of "
                    + evidence.checks().size() + " checks. Fix the design or its rates and run it again.");
        }
        return new EvidenceCheck(State.PASSED, "Trial run " + evidence.runId() + " passed " + evidence.checks().size()
                + " checks for this model.");
    }
}
