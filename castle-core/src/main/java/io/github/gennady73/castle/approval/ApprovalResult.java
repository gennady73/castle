package io.github.gennady73.castle.approval;

import java.util.List;

/** Whether a merge request may be merged, given its verdict and the approvals so far. */
public record ApprovalResult(Outcome outcome, String modelHash, List<Item> items, List<String> messages) {

    public enum Outcome {
        /** The verdict passed and every required approval is recorded. */
        MERGEABLE,
        /** Approvals are still missing. */
        WAITING,
        /** The check failed, or the approvals belong to another model version. */
        BLOCKED
    }

    /** One required approval and who satisfied it, if anyone. */
    public record Item(String control, String team, String reason, String satisfiedBy) {
        public boolean satisfied() {
            return satisfiedBy != null;
        }
    }
}
