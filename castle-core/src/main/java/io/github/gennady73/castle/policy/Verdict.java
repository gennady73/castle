package io.github.gennady73.castle.policy;

import io.github.gennady73.castle.model.Finding;
import java.util.List;

/**
 * The result of the request check. The same JSON is written by the CLI, posted by CI and read by
 * editors to show markers.
 */
public record Verdict(
        String castleVersion,
        String model,
        String modelHash,
        String catalogHash,
        String profileHash,
        Outcome verdict,
        int level,
        List<String> levelReasons,
        List<ControlResult> controls,
        List<RequiredApproval> requiredApprovals,
        List<String> notices) {

    public enum Outcome { PASS, FAIL, NEEDS_APPROVAL }

    public enum Status {
        /** A machine control passed. */
        PASS,
        /** A machine control failed. */
        FAIL,
        /** A human control applies and adds required approvals. */
        NEEDS_APPROVAL,
        /** The control applies at this level but has nothing to check in this model. */
        NOT_APPLICABLE,
        /** The control is enforced later, when approvals are evaluated. */
        AT_APPROVAL
    }

    public record ControlResult(
            String id,
            String intent,
            int level,
            String by,
            Status status,
            List<Finding> findings,
            String evidence) {
    }

    /** One sign-off the merge needs. {@code team} is the catalog team whose members can give it. */
    public record RequiredApproval(String control, String role, String team, String reason, String pointer) {
    }

    public List<Finding> allFindings() {
        return controls.stream().flatMap(c -> c.findings().stream()).toList();
    }
}
