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
        subcommands = {GitLabCommand.Gate.class, GitLabCommand.Note.class, GitLabCommand.Sweep.class})
final class GitLabCommand implements Runnable {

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

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            Verdict v = Inputs.JSON.readValue(Inputs.read(verdict), Verdict.class);
            long iid = Connection.mr(mr);
            GitLabGate gate = new GitLabGate(connection.api());
            ApprovalResult result = gate.evaluate(iid, v, Inputs.catalog(catalog));
            String report = markdown(result);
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

    static String markdown(ApprovalResult result) {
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
        if (result.outcome() == ApprovalResult.Outcome.WAITING) {
            sb.append("\nApprove with GitLab's Approve button. The gate is checked again within minutes.\n");
        }
        return sb.toString();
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

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            List<GitLabGate.SweepLine> lines = new GitLabGate(connection.api())
                    .sweep(checkJob, gateJob, verdictArtifact, Inputs.catalog(catalog));
            PrintWriter w = spec.commandLine().getOut();
            lines.forEach(w::println);
            w.printf("%d merge requests waiting on the gate, %d retried%n", lines.size(),
                    lines.stream().filter(l -> l.action().equals("retried")).count());
            w.flush();
            return CastleCli.EXIT_PASS;
        }
    }
}
