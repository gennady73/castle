package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.trial.Evidence;
import java.util.List;

/** Trial evidence as Markdown, for the merge request note that approvers read. */
final class EvidenceMarkdown {

    private EvidenceMarkdown() {
    }

    /** @param link where the full evidence is kept, such as the CI artifact URL; may be null */
    static String render(Evidence e, String link) {
        StringBuilder sb = new StringBuilder();
        sb.append("### Castle trial run: ").append(e.outcome()).append("\n\n");
        long passed = e.checks().stream().filter(c -> c.status() == Evidence.Status.PASS).count();
        sb.append("Model `").append(e.model()).append("` at `").append(short12(e.modelHash())).append("`, run `")
                .append(e.runId()).append("` in `").append(e.tier()).append("`, ")
                .append(e.startedAt()).append(" to ").append(e.finishedAt()).append(". ")
                .append(passed).append(" of ").append(e.checks().size()).append(" checks passed.\n\n");
        List<Evidence.Check> thresholds = e.checks().stream().filter(c -> !c.kind().equals("NEGATIVE")).toList();
        List<Evidence.Check> negatives = e.checks().stream().filter(c -> c.kind().equals("NEGATIVE")).toList();
        if (!thresholds.isEmpty()) {
            sb.append("| Threshold | Of | Expected | Measured | |\n|---|---|---|---|---|\n");
            for (Evidence.Check c : thresholds) {
                sb.append("| ").append(c.kind().toLowerCase().replace('_', ' ')).append(" | `").append(c.subject())
                        .append("` | ").append(c.expected()).append(" | ").append(c.actual()).append(" | ")
                        .append(mark(c.status())).append(" |\n");
            }
            sb.append('\n');
        }
        if (!negatives.isEmpty()) {
            sb.append("| Must be refused | Result | |\n|---|---|---|\n");
            for (Evidence.Check c : negatives) {
                sb.append("| ").append(c.source()).append(" | ").append(c.actual()).append(" | ")
                        .append(mark(c.status())).append(" |\n");
            }
            sb.append('\n');
        }
        for (String n : e.notes()) {
            sb.append("- ").append(n).append('\n');
        }
        sb.append("\nSynthetic data in the trial tier, not production. Evidence is tied to the model hash: "
                + "if the model changes, the trial must run again.");
        if (link != null && !link.isBlank()) {
            sb.append(" Full evidence: ").append(link).append('.');
        }
        sb.append('\n');
        return sb.toString();
    }

    private static String mark(Evidence.Status s) {
        return switch (s) {
            case PASS -> "pass";
            case FAIL -> "**FAIL**";
            case MISSING -> "**not measured**";
        };
    }

    private static String short12(String hash) {
        return hash != null && hash.length() > 19 ? hash.substring(0, 19) : String.valueOf(hash);
    }
}
