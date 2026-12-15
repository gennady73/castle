package io.github.gennady73.castle.approval;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.policy.PolicyEngine;
import io.github.gennady73.castle.policy.Verdict;
import io.github.gennady73.castle.trial.Evidence;
import io.github.gennady73.castle.trial.EvidenceCheck;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Decides whether the approvals on a merge request satisfy its verdict. Forge independent: an
 * adapter for GitHub or GitLab reads who approved and calls this.
 *
 * <p>Rules: the requester never counts as an approver, at any level. At level 4 and above
 * ({@code not-self-approved}) at least one approval from someone other than the requester is
 * required even when no other control asks for one.
 *
 * <p>Trial evidence: when the verdict carries {@code trial-run} (level 3 and up, with the
 * profile's {@code trial.required}), the merge also waits for passing evidence for the same model
 * hash. Evidence that is given always counts: a failed trial for this model blocks the merge at
 * any level.
 */
public final class ApprovalEvaluator {

    private ApprovalEvaluator() {
    }

    public static ApprovalResult evaluate(Verdict verdict, Approvals approvals, Catalog catalog) {
        return evaluate(verdict, approvals, catalog, null);
    }

    /** @param evidence trial evidence for the merge request, or null when there is none */
    public static ApprovalResult evaluate(Verdict verdict, Approvals approvals, Catalog catalog, Evidence evidence) {
        List<String> messages = new ArrayList<>();
        if (verdict.verdict() == Verdict.Outcome.FAIL) {
            messages.add("The request check failed. Fix the findings before approvals count.");
            return new ApprovalResult(ApprovalResult.Outcome.BLOCKED, verdict.modelHash(), List.of(), messages);
        }
        if (approvals.modelHash() != null && !approvals.modelHash().equals(verdict.modelHash())) {
            messages.add("The approvals were given for " + approvals.modelHash() + ", but the model is now "
                    + verdict.modelHash() + ". The model changed, so it must be approved again.");
            return new ApprovalResult(ApprovalResult.Outcome.BLOCKED, verdict.modelHash(), List.of(), messages);
        }

        List<String> eligible = approvals.approvers().stream()
                .filter(a -> !a.equalsIgnoreCase(String.valueOf(approvals.requester())))
                .distinct()
                .toList();
        if (eligible.size() < approvals.approvers().size()) {
            messages.add("The requester's own approval does not count.");
        }

        List<ApprovalResult.Item> items = new ArrayList<>();
        for (Verdict.RequiredApproval req : verdict.requiredApprovals()) {
            Optional<Catalog.Team> team = catalog.team(req.team());
            String by = team.flatMap(t -> eligible.stream().filter(t::hasMember).findFirst()).orElse(null);
            if (team.isEmpty()) {
                messages.add("Team '" + req.team() + "' for " + req.control() + " is not in the catalog.");
            }
            items.add(new ApprovalResult.Item(req.control(), req.team(), req.reason(), by));
        }

        boolean needsIndependent = verdict.controls().stream()
                .anyMatch(c -> c.id().equals("not-self-approved") && c.status() == Verdict.Status.AT_APPROVAL);
        if (needsIndependent) {
            String by = eligible.isEmpty() ? null : eligible.get(0);
            items.add(new ApprovalResult.Item("not-self-approved", "anyone but the requester",
                    "Level " + verdict.level() + " needs at least one independent approval", by));
        }

        // Say which approvals counted for nothing, so a teammate's Approve doesn't look like
        // progress (found in the end-to-end sandbox run: the note only kept saying "waiting").
        if (!needsIndependent && !verdict.requiredApprovals().isEmpty()) {
            List<String> required = verdict.requiredApprovals().stream()
                    .map(Verdict.RequiredApproval::team).distinct().toList();
            List<String> unused = eligible.stream()
                    .filter(a -> required.stream().noneMatch(t -> catalog.team(t).map(x -> x.hasMember(a)).orElse(false)))
                    .toList();
            if (!unused.isEmpty()) {
                messages.add("Not counted, not a member of " + String.join(" or ", required) + ": "
                        + String.join(", ", unused) + ".");
            }
        }

        boolean trialRequired = verdict.controls().stream()
                .anyMatch(c -> c.id().equals(PolicyEngine.TRIAL_RUN) && c.status() == Verdict.Status.AT_APPROVAL);
        if (trialRequired || evidence != null) {
            EvidenceCheck trial = EvidenceCheck.of(evidence, verdict.modelHash());
            if (trial.state() == EvidenceCheck.State.FAILED) {
                messages.add(trial.message());
                return new ApprovalResult(ApprovalResult.Outcome.BLOCKED, verdict.modelHash(), List.copyOf(items),
                        List.copyOf(messages));
            }
            if (trialRequired) {
                items.add(new ApprovalResult.Item(PolicyEngine.TRIAL_RUN, "trial tier",
                        "Level " + verdict.level() + " needs a passing trial run for this model",
                        trial.state() == EvidenceCheck.State.PASSED ? "trial run " + evidence.runId() : null));
            }
            if (trial.state() != EvidenceCheck.State.MISSING || trialRequired) {
                messages.add(trial.message());
            }
        }

        boolean all = items.stream().allMatch(ApprovalResult.Item::satisfied);
        return new ApprovalResult(all ? ApprovalResult.Outcome.MERGEABLE : ApprovalResult.Outcome.WAITING,
                verdict.modelHash(), List.copyOf(items), List.copyOf(messages));
    }
}
