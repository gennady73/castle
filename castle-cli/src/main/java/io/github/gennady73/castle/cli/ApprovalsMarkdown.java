package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.approval.ApprovalResult;

/** The approvals state as Markdown, for a merge request note or pull request comment. */
final class ApprovalsMarkdown {

    private ApprovalsMarkdown() {
    }

    /** {@code waitingHint} tells people how to approve on this forge; shown only while waiting. */
    static String render(ApprovalResult result, String waitingHint) {
        StringBuilder sb = new StringBuilder();
        sb.append("### Castle approvals: ").append(result.outcome()).append("\n\n");
        if (!result.items().isEmpty()) {
            sb.append("| Control | Team | Status |\n|---|---|---|\n");
            for (ApprovalResult.Item i : result.items()) {
                sb.append("| ").append(i.control()).append(" | ").append(i.team()).append(" | ")
                        .append(i.satisfied() ? "approved by " + i.satisfiedBy() : "waiting: " + i.reason())
                        .append(" |\n");
            }
            sb.append('\n');
        }
        for (String m : result.messages()) {
            sb.append("- ").append(m).append('\n');
        }
        if (result.outcome() == ApprovalResult.Outcome.MERGEABLE) {
            // This note covers approvals only; a failing check or stale generated files still block the merge.
            sb.append('\n').append("Approvals are complete. The merge also needs the rest of the pipeline to pass.\n");
        }
        if (result.outcome() == ApprovalResult.Outcome.WAITING && waitingHint != null) {
            sb.append('\n').append(waitingHint).append('\n');
        }
        return sb.toString();
    }
}
