package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.forge.gitlab.GitLabApi;
import io.github.gennady73.castle.forge.gitlab.GitLabGate;
import io.github.gennady73.castle.policy.Verdict;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Function;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

@Command(name = "gitlab", mixinStandardHelpOptions = true,
        description = {"GitLab adapter (ADR 0011). Defaults come from GitLab CI variables:",
                "CI_API_V4_URL, CI_PROJECT_ID, CI_MERGE_REQUEST_IID. The token is read from the",
                "variable named by --token-env (default CASTLE_GITLAB_TOKEN); it needs the api scope."},
        subcommands = {GitLabCommand.Gate.class, GitLabCommand.Note.class, GitLabCommand.Sweep.class,
                GitLabCommand.Commit.class, GitLabCommand.Recertify.class, GitLabCommand.Issue.class})
final class GitLabCommand implements Runnable {

    static final String WAITING_HINT =
            "Approve with GitLab's Approve button. The gate is checked again by the next scheduled sweep.";

    /** Seam for tests: where CI variables and the token come from. */
    static Function<String, String> env = System::getenv;

    @Spec
    CommandSpec spec;

    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    static final class Connection {
        @Option(names = "--api-url", description = "GitLab API v4 root. Default: $CI_API_V4_URL.")
        String apiUrl;

        @Option(names = "--project", description = "Project id or path. Default: $CI_PROJECT_ID.")
        String project;

        @Option(names = "--token-env", defaultValue = "CASTLE_GITLAB_TOKEN",
                description = "Variable that holds the access token. Default: ${DEFAULT-VALUE}.")
        String tokenEnv;

        GitLabApi api() {
            String url = apiUrl != null ? apiUrl : required("CI_API_V4_URL", "--api-url");
            String proj = project != null ? project : required("CI_PROJECT_ID", "--project");
            String token = env.apply(tokenEnv);
            if (token == null || token.isBlank()) {
                throw new IllegalArgumentException("No GitLab token: set the " + tokenEnv
                        + " CI/CD variable to a project access token with the api scope");
            }
            return new GitLabApi(url, proj, token);
        }

        static long mr(Long option) {
            return option != null ? option : Long.parseLong(required("CI_MERGE_REQUEST_IID", "--mr"));
        }

        static String required(String var, String option) {
            String v = env.apply(var);
            if (v == null || v.isBlank()) {
                throw new IllegalArgumentException(option + " is missing and $" + var + " is not set");
            }
            return v;
        }
    }

    @Command(name = "gate", mixinStandardHelpOptions = true,
            description = {"The approval gate job: read the merge request's approvals, decide with",
                    "Castle's rules, update Castle's approvals note, and exit 0 MERGEABLE,",
                    "3 WAITING or 1 BLOCKED. Approvals older than the head commit are ignored."})
    static final class Gate implements Callable<Integer> {
        @Mixin
        Connection connection;

        @Option(names = "--mr", description = "Merge request IID. Default: $CI_MERGE_REQUEST_IID.")
        Long mr;

        @Option(names = "--verdict", required = true, description = "verdict.json from 'castle check --out'.")
        Path verdict;

        @Option(names = "--catalog", description = "Catalog snapshot (JSON), for team membership.")
        Path catalog;

        @Option(names = "--no-note", negatable = true, defaultValue = "true", fallbackValue = "true",
                description = "Post or update the approvals note on the merge request. Default: on.")
        boolean note;

        @Option(names = "--out", description = "Also write the approval result as JSON here (for 'castle jira request').")
        Path out;

        @Option(names = "--evidence", description = "evidence.json from 'castle trial evidence', when the pipeline ran a trial.")
        Path evidence;

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            Verdict v = Inputs.JSON.readValue(Inputs.read(verdict), Verdict.class);
            long iid = Connection.mr(mr);
            GitLabGate gate = new GitLabGate(connection.api());
            ApprovalResult result = gate.evaluate(iid, v, Inputs.catalog(catalog), Inputs.evidence(evidence));
            String report = ApprovalsMarkdown.render(result, WAITING_HINT);
            if (out != null) {
                java.nio.file.Files.writeString(out, Inputs.JSON.writeValueAsString(result));
            }
            if (note) {
                gate.upsertNote(iid, "approvals", report);
            }
            PrintWriter w = spec.commandLine().getOut();
            w.print(report);
            w.flush();
            return switch (result.outcome()) {
                case MERGEABLE -> CastleCli.EXIT_PASS;
                case WAITING -> CastleCli.EXIT_NEEDS_APPROVAL;
                case BLOCKED -> CastleCli.EXIT_FAIL;
            };
        }
    }

    @Command(name = "note", mixinStandardHelpOptions = true,
            description = "Post a file, such as the Markdown check report, as Castle's note; later runs update it.")
    static final class Note implements Callable<Integer> {
        @Mixin
        Connection connection;

        @Option(names = "--mr", description = "Merge request IID. Default: $CI_MERGE_REQUEST_IID.")
        Long mr;

        @Option(names = "--file", required = true, description = "Markdown file to post.")
        Path file;

        @Option(names = "--name", defaultValue = "check", description = "Which Castle note to update. Default: ${DEFAULT-VALUE}.")
        String name;

        @Override
        public Integer call() throws Exception {
            new GitLabGate(connection.api()).upsertNote(Connection.mr(mr), name, Inputs.read(file));
            return CastleCli.EXIT_PASS;
        }
    }

    @Command(name = "commit", mixinStandardHelpOptions = true,
            description = {"Commit one file, such as catalog.json after 'castle catalog build', to a branch",
                    "through the API, only when its content differs from the branch. Needs no git in the",
                    "image. A file changed on the branch in the meantime makes the commit fail, not overwrite."})
    static final class Commit implements Callable<Integer> {
        @Mixin
        Connection connection;

        @Option(names = "--file", required = true, description = "Local file to commit.")
        Path file;

        @Option(names = "--path", description = "Path in the repository. Default: the --file path.")
        String path;

        @Option(names = "--branch", description = "Branch to commit to. Default: $CI_DEFAULT_BRANCH.")
        String branch;

        @Option(names = "--message", description = "Commit message. Default: Update <path> (castle).")
        String message;

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            String target = path != null ? path : file.toString().replace('\\', '/');
            String ref = branch != null ? branch : Connection.required("CI_DEFAULT_BRANCH", "--branch");
            String content = Inputs.read(file);
            var api = connection.api();
            var previous = api.file(ref, target);
            PrintWriter w = spec.commandLine().getOut();
            if (previous.isPresent() && previous.get().content().equals(content)) {
                w.printf("unchanged %s on %s%n", target, ref);
            } else {
                String msg = message != null ? message : "Update " + target + " (castle)";
                String id = api.commitFile(ref, target, content, msg, previous.orElse(null));
                w.printf("committed %s to %s: %s%n", target, ref, id);
            }
            w.flush();
            return CastleCli.EXIT_PASS;
        }
    }

    @Command(name = "recertify", mixinStandardHelpOptions = true,
            description = {"Run a round of the access-recertified control from a schedule: one issue per",
                    "owning team listing the grants on its topics, opened when its period has passed since",
                    "the last one was closed; an issue open longer than the period is labelled overdue.",
                    "Nothing is revoked."})
    static final class Recertify implements Callable<Integer> {
        @Mixin
        Connection connection;

        @Option(names = "--gitops", required = true, split = ",", description = "GitOps folders with KafkaUser resources.")
        List<Path> gitops;

        @Option(names = "--catalog", required = true, description = "Catalog snapshot (JSON), for topic owners.")
        Path catalog;

        @Option(names = "--profile", description = "Organization profile, for the recertify periods.")
        Path profile;

        @Option(names = "--dry-run", description = "Say what would happen without changing issues.")
        boolean dryRun;

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            var reviews = RecertifyCommand.reviews(gitops, catalog, profile);
            var lines = new io.github.gennady73.castle.forge.gitlab.GitLabRecertify(connection.api())
                    .run(reviews, java.time.Instant.now(), dryRun);
            PrintWriter w = spec.commandLine().getOut();
            if (lines.isEmpty()) {
                w.println("no grants found in " + gitops + ": nothing to recertify (are these the folders with the KafkaUser resources?)");
            }
            lines.forEach(w::println);
            w.flush();
            return CastleCli.EXIT_PASS;
        }
    }

    @Command(name = "issue", mixinStandardHelpOptions = true,
            description = {"Keep one open issue per report, such as a castle scan report: the report's first line",
                    "(its marker) finds the open issue to update; otherwise a new issue is opened.",
                    "A report with nothing to fix (--clean-if) updates an open issue but opens none."})
    static final class Issue implements Callable<Integer> {
        @Mixin
        Connection connection;

        @Option(names = "--file", required = true, description = "Markdown report; its first line is the marker.")
        Path file;

        @Option(names = "--title", required = true, description = "Title for a new issue.")
        String title;

        @Option(names = "--label", required = true, description = "Label of Castle's issues of this kind.")
        String label;

        @Option(names = "--clean-if", description = "Text that marks a report with nothing to fix.")
        String cleanIf;

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            String body = Inputs.read(file);
            PrintWriter w = spec.commandLine().getOut();
            w.println(io.github.gennady73.castle.issues.ReportIssue.upsert(
                    new io.github.gennady73.castle.forge.gitlab.GitLabIssues(connection.api()), body, title, label, cleanIf));
            w.flush();
            return CastleCli.EXIT_PASS;
        }
    }

    @Command(name = "sweep", mixinStandardHelpOptions = true,
            description = {"Run from a scheduled pipeline: for each open merge request whose newest",
                    "pipeline has a failed gate job, re-evaluate the approvals and retry the job",
                    "when they are now enough."})
    static final class Sweep implements Callable<Integer> {
        @Mixin
        Connection connection;

        @Option(names = "--catalog", description = "Catalog snapshot (JSON), for team membership.")
        Path catalog;

        @Option(names = "--check-job", defaultValue = "castle-check", description = "Name of the check job. Default: ${DEFAULT-VALUE}.")
        String checkJob;

        @Option(names = "--gate-job", defaultValue = "castle-approvals", description = "Name of the gate job. Default: ${DEFAULT-VALUE}.")
        String gateJob;

        @Option(names = "--verdict-artifact", defaultValue = "castle/verdict.json",
                description = "Path of verdict.json in the check job's artifacts. Default: ${DEFAULT-VALUE}.")
        String verdictArtifact;

        @Option(names = "--trial-job", description = "Name of the trial job, when pipelines run one (for example castle-trial).")
        String trialJob;

        @Option(names = "--evidence-artifact", defaultValue = "castle/evidence.json",
                description = "Path of evidence.json in the trial job's artifacts. Default: ${DEFAULT-VALUE}.")
        String evidenceArtifact;

        @Option(names = "--no-note", negatable = true, defaultValue = "true", fallbackValue = "true",
                description = "Update the approvals note of each merge request it evaluates. Default: on.")
        boolean note;

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            GitLabGate gate = new GitLabGate(connection.api());
            List<GitLabGate.SweepLine> lines = gate.sweep(checkJob, gateJob, verdictArtifact, Inputs.catalog(catalog),
                    trialJob, evidenceArtifact);
            if (note) {
                for (GitLabGate.SweepLine l : lines) {
                    if (l.result() != null) {
                        gate.upsertNote(l.iid(), "approvals", ApprovalsMarkdown.render(l.result(), WAITING_HINT));
                    }
                }
            }
            PrintWriter w = spec.commandLine().getOut();
            lines.forEach(w::println);
            w.printf("%d merge requests waiting on the gate, %d retried%n", lines.size(),
                    lines.stream().filter(l -> l.action().equals("retried")).count());
            w.flush();
            return CastleCli.EXIT_PASS;
        }
    }
}
