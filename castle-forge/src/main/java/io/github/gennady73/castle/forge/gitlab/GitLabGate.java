package io.github.gennady73.castle.forge.gitlab;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.approval.Approvals;
import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.policy.Verdict;
import io.github.gennady73.castle.trial.Evidence;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The approval gate for GitLab Free (ADR 0011). GitLab Free records approvals but does not
 * enforce approval rules, so Castle reads them through the API, decides with its own logic, and
 * the gate job's exit code fails the merge request pipeline until the approvals are enough.
 * With "Pipelines must succeed" turned on, that blocks the merge. A scheduled {@link #sweep}
 * retries waiting gate jobs once their approvals are complete.
 */
public final class GitLabGate {

    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /** Marker that lets Castle find and update its own note instead of adding a new one each run. */
    public static String marker(String name) {
        return "<!-- castle:" + name + " -->";
    }

    /** Approvals read from the merge request, and the ones ignored as stale. */
    public record Read(Approvals approvals, List<String> stale) {
    }

    /**
     * One line of a sweep: what happened to a merge request. {@code result} is the evaluation,
     * or null when the merge request was skipped.
     */
    public record SweepLine(long iid, String action, String detail, ApprovalResult result) {
        public SweepLine(long iid, String action, String detail) {
            this(iid, action, detail, null);
        }

        @Override
        public String toString() {
            return "!" + iid + " " + action + (detail.isEmpty() ? "" : ": " + detail);
        }
    }

    private final GitLabApi api;

    public GitLabGate(GitLabApi api) {
        this.api = api;
    }

    /**
     * The merge request's approvals for the given verdict. An approval given before the head
     * commit reached the merge request is stale and ignored, since the model may have changed
     * after it. The head time is the later of the commit's own date and the time GitLab
     * recorded the push, because the commit date alone can be backdated.
     */
    public Read read(long iid, Verdict verdict) throws IOException, InterruptedException {
        GitLabApi.MergeRequest mr = api.mergeRequest(iid);
        Instant head = api.commitDate(mr.sha());
        // Until GitLab records the push, nobody can tell when it happened: treat every approval
        // as stale. The gate waits and the next sweep looks again.
        Instant pushed = api.pushedAt(iid, mr.sha()).orElse(Instant.now());
        if (pushed.isAfter(head)) {
            head = pushed;
        }
        List<String> current = new ArrayList<>();
        List<String> stale = new ArrayList<>();
        for (GitLabApi.Approval a : api.approvals(iid)) {
            if (a.approvedAt() != null && a.approvedAt().isBefore(head)) {
                if (!a.username().equals(mr.author())) {
                    stale.add(a.username()); // the author's approval never counts anyway
                }
            } else {
                current.add(a.username());
            }
        }
        return new Read(new Approvals(mr.author(), verdict.modelHash(), current), stale);
    }

    public ApprovalResult evaluate(long iid, Verdict verdict, Catalog catalog) throws IOException, InterruptedException {
        return evaluate(iid, verdict, catalog, null);
    }

    /** @param evidence trial evidence of this pipeline, or null when there is none */
    public ApprovalResult evaluate(long iid, Verdict verdict, Catalog catalog, Evidence evidence)
            throws IOException, InterruptedException {
        Read r = read(iid, verdict);
        ApprovalResult result = new Castle().approvals(verdict, r.approvals(), catalog, evidence);
        if (r.stale().isEmpty()) {
            return result;
        }
        List<String> messages = new ArrayList<>(result.messages());
        messages.add("Ignored approvals given before the latest commit: " + String.join(", ", r.stale())
                + ". GitLab keeps them, so revoke your approval and approve again.");
        return new ApprovalResult(result.outcome(), result.modelHash(), result.items(), messages);
    }

    /** Adds Castle's note, or replaces the one it posted before. Returns false when it was already up to date. */
    public boolean upsertNote(long iid, String name, String body) throws IOException, InterruptedException {
        String marked = marker(name) + "\n" + body;
        for (GitLabApi.Note n : api.notes(iid)) {
            if (n.body().startsWith(marker(name))) {
                if (!n.body().equals(marked)) {
                    api.updateNote(iid, n.id(), marked);
                    return true;
                }
                return false;
            }
        }
        api.createNote(iid, marked);
        return true;
    }

    /**
     * For every open merge request whose newest pipeline has a failed gate job: evaluate the
     * approvals with the verdict from the check job's artifact, and retry the gate job when they
     * are now enough. Jobs that would still fail are left alone, so no CI minutes are spent.
     */
    public List<SweepLine> sweep(String checkJob, String gateJob, String verdictPath, Catalog catalog)
            throws IOException, InterruptedException {
        return sweep(checkJob, gateJob, verdictPath, catalog, null, null);
    }

    /**
     * As above, and with trial evidence read from {@code trialJob}'s artifact at {@code evidencePath}
     * of the same pipeline, when both are given. A missing artifact counts as no evidence.
     */
    public List<SweepLine> sweep(String checkJob, String gateJob, String verdictPath, Catalog catalog,
            String trialJob, String evidencePath) throws IOException, InterruptedException {
        List<SweepLine> out = new ArrayList<>();
        for (GitLabApi.MergeRequest mr : api.openMergeRequests()) {
            Optional<GitLabApi.Pipeline> pipeline = api.latestPipeline(mr.iid());
            if (pipeline.isEmpty()) {
                continue;
            }
            List<GitLabApi.Job> jobs = api.jobs(pipeline.get().id());
            Optional<GitLabApi.Job> gate = jobs.stream().filter(j -> j.name().equals(gateJob)).findFirst();
            Optional<GitLabApi.Job> check = jobs.stream().filter(j -> j.name().equals(checkJob)).findFirst();
            if (gate.isEmpty() || !"failed".equals(gate.get().status())) {
                continue;
            }
            if (check.isEmpty()) {
                out.add(new SweepLine(mr.iid(), "skipped", "no " + checkJob + " job in pipeline " + pipeline.get().id()));
                continue;
            }
            Verdict verdict;
            try {
                verdict = JSON.readValue(api.artifact(check.get().id(), verdictPath), Verdict.class);
            } catch (IOException e) {
                out.add(new SweepLine(mr.iid(), "skipped", "cannot read " + verdictPath + ": " + e.getMessage()));
                continue;
            }
            Evidence evidence = null;
            Optional<GitLabApi.Job> trial = trialJob == null ? Optional.empty()
                    : jobs.stream().filter(j -> j.name().equals(trialJob)).findFirst();
            if (trial.isPresent() && evidencePath != null) {
                try {
                    evidence = JSON.readValue(api.artifact(trial.get().id(), evidencePath), Evidence.class);
                } catch (IOException e) {
                    evidence = null; // no evidence yet: the trial item stays waiting
                }
            }
            ApprovalResult result = evaluate(mr.iid(), verdict, catalog, evidence);
            if (result.outcome() == ApprovalResult.Outcome.MERGEABLE) {
                api.retryJob(gate.get().id());
                out.add(new SweepLine(mr.iid(), "retried", gateJob + " job " + gate.get().id(), result));
            } else {
                out.add(new SweepLine(mr.iid(), result.outcome().name().toLowerCase(), describe(result), result));
            }
        }
        return out;
    }

    /** What a merge request is waiting for, in one line: missing teams first, then messages. */
    static String describe(ApprovalResult result) {
        List<String> parts = new ArrayList<>();
        for (ApprovalResult.Item i : result.items()) {
            if (!i.satisfied()) {
                parts.add("needs " + i.team() + " (" + i.control() + ")");
            }
        }
        parts.addAll(result.messages());
        return String.join("; ", parts);
    }
}
