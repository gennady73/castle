package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.atlassian.JiraApi;
import io.github.gennady73.castle.atlassian.JiraIssues;
import io.github.gennady73.castle.atlassian.JiraRequests;
import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.model.YamlLoader;
import io.github.gennady73.castle.policy.Verdict;
import java.util.EnumMap;
import java.util.Map;
import io.github.gennady73.castle.issues.ReportIssue;
import io.github.gennady73.castle.recertify.RecertifyRound;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Function;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

@Command(name = "jira", mixinStandardHelpOptions = true,
        description = {"Jira Cloud as the issue tracker for Castle's periodic controls (ADR 0016): the same rounds as",
                "'castle gitlab recertify' and 'castle gitlab issue', with Jira issues instead of GitLab issues.",
                "The site, account and token come from $CASTLE_JIRA_URL, $CASTLE_JIRA_USER and $CASTLE_JIRA_TOKEN."},
        subcommands = {JiraCommand.Recertify.class, JiraCommand.Issue.class, JiraCommand.Request.class})
final class JiraCommand implements Runnable {

    static Function<String, String> env = System::getenv;

    @Spec
    CommandSpec spec;

    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    static final class Connection {
        @Option(names = "--url", description = "Jira site, such as https://example.atlassian.net. Default: $CASTLE_JIRA_URL.")
        String url;

        @Option(names = "--project", description = "Jira project key, such as KAAS. Default: $CASTLE_JIRA_PROJECT.")
        String project;

        @Option(names = "--issue-type", defaultValue = "Task", description = "Issue type for new issues. Default: ${DEFAULT-VALUE}.")
        String issueType;

        @Option(names = "--user-env", defaultValue = "CASTLE_JIRA_USER",
                description = "Variable that holds the account email. Default: ${DEFAULT-VALUE}.")
        String userEnv;

        @Option(names = "--token-env", defaultValue = "CASTLE_JIRA_TOKEN",
                description = "Variable that holds the API token. Default: ${DEFAULT-VALUE}.")
        String tokenEnv;

        JiraApi api() {
            return new JiraApi(url != null ? url : required("CASTLE_JIRA_URL", "--url"), required(userEnv, null),
                    required(tokenEnv, null));
        }

        JiraIssues issues() {
            return new JiraIssues(api(), project != null ? project : required("CASTLE_JIRA_PROJECT", "--project"), issueType);
        }

        static String required(String var, String option) {
            String v = env.apply(var);
            if (v == null || v.isBlank()) {
                throw new IllegalArgumentException((option == null ? "" : option + " is missing and ") + "$" + var + " is not set");
            }
            return v;
        }
    }

    @Command(name = "recertify", mixinStandardHelpOptions = true,
            description = {"Run a round of the access-recertified control on Jira: one issue per owning team listing",
                    "the grants on its topics, opened when its period has passed since the last one was done;",
                    "an issue open longer than the period gets the castle-overdue label. Nothing is revoked."})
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
            var lines = new RecertifyRound(connection.issues()).run(reviews, Instant.now(), dryRun);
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
            description = {"Keep one open Jira issue per report, such as a castle scan report: the report's first line",
                    "(its marker) finds the open issue to update; otherwise a new issue is opened.",
                    "A report with nothing to fix (--clean-if) updates an open issue but opens none."})
    static final class Issue implements Callable<Integer> {
        @Mixin
        Connection connection;

        @Option(names = "--file", required = true, description = "Markdown report; its first line is the marker.")
        Path file;

        @Option(names = "--title", required = true, description = "Summary for a new issue.")
        String title;

        @Option(names = "--label", required = true, description = "Label of Castle's issues of this kind.")
        String label;

        @Option(names = "--clean-if", description = "Text that marks a report with nothing to fix.")
        String cleanIf;

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            PrintWriter w = spec.commandLine().getOut();
            w.println(ReportIssue.upsert(connection.issues(), Inputs.read(file), title, label, cleanIf));
            w.flush();
            return CastleCli.EXIT_PASS;
        }
    }

    @Command(name = "request", mixinStandardHelpOptions = true,
            description = {"Mirror a merge request on the developer's Jira request: every issue of the project whose key",
                    "is in the merge request's title or branch (or the merge commit's message) gets one Castle",
                    "comment, kept up to date, and moves to the status of the stage. The stage is --stage, or",
                    "follows the approval result or verdict: failing check = in-progress, otherwise",
                    "awaiting-approval. Statuses come from the profile's jira.statuses, else Jira's defaults.",
                    "A Jira problem is reported and exits 0, so it never fails the pipeline (unless --strict)."})
    static final class Request implements Callable<Integer> {
        @Mixin
        Connection connection;

        @Option(names = "--text", description = "Where to look for issue keys. Default: the merge request title and branch, "
                + "or the commit message on other pipelines.")
        String text;

        @Option(names = "--stage", description = "requested, in-progress, awaiting-approval, done or rejected.")
        String stage;

        @Option(names = "--approvals-result", description = "JSON from 'castle gitlab gate --out'.")
        Path approvalsResult;

        @Option(names = "--verdict", description = "verdict.json from 'castle check --out', when there is no approval result.")
        Path verdict;

        @Option(names = "--report", description = "Markdown to include in the comment, such as the approvals note.")
        Path report;

        @Option(names = "--mr-ref", description = "The merge request, such as group/project!7. Default: from CI variables "
                + "or the merge commit message.")
        String mrRef;

        @Option(names = "--mr-url", description = "Link to the merge request. Default: from CI variables.")
        String mrUrl;

        @Option(names = "--profile", description = "Organization profile, for jira.statuses.")
        Path profile;

        @Option(names = "--strict", description = "Exit 1 when Jira refuses something.")
        boolean strict;

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            PrintWriter w = spec.commandLine().getOut();
            String project = connection.project != null ? connection.project : Connection.required("CASTLE_JIRA_PROJECT", "--project");
            String where = text != null ? text : defaultText();
            List<String> keys = JiraRequests.keys(where, project);
            if (keys.isEmpty()) {
                w.println("no " + project + " issue key in: " + where.strip().replace('\n', ' '));
                if (text == null && env.apply("CI_MERGE_REQUEST_TITLE") != null) {
                    // The merge commit on the default branch carries the title and branch, not the
                    // description, so only those two can link the request through to Done.
                    w.println("Put the key in the merge request title or branch name; the description is not read.");
                }
                w.flush();
                return CastleCli.EXIT_PASS;
            }
            JiraRequests.Stage st = stage();
            String ref = mrRef != null ? mrRef : defaultRef(where);
            String url = mrUrl != null ? mrUrl : defaultUrl();
            StringBuilder md = new StringBuilder("**Castle:** merge request ");
            md.append(url != null ? "[" + ref + "](" + url + ")" : "`" + ref + "`").append(" is **")
                    .append(st.id().replace('-', ' ')).append("**.");
            if (st == JiraRequests.Stage.DONE) {
                md.append(" It is merged; GitOps provisions the change.");
            }
            md.append("\n");
            if (report != null) {
                md.append("\n").append(Inputs.read(report));
            }
            int exit = CastleCli.EXIT_PASS;
            JiraRequests requests;
            try {
                requests = new JiraRequests(connection.api(), statuses());
            } catch (IllegalArgumentException e) {
                spec.commandLine().getErr().println("castle: jira request: " + e.getMessage());
                return strict ? CastleCli.EXIT_FAIL : CastleCli.EXIT_PASS;
            }
            for (String key : keys) {
                try {
                    w.println(requests.sync(key, st, ref, md.toString()));
                } catch (Exception e) {
                    spec.commandLine().getErr().println("castle: jira request " + key + " failed: " + e.getMessage());
                    if (strict) {
                        exit = CastleCli.EXIT_FAIL;
                    }
                }
            }
            w.flush();
            return exit;
        }

        JiraRequests.Stage stage() throws Exception {
            if (stage != null) {
                return JiraRequests.Stage.parse(stage);
            }
            if (approvalsResult != null) {
                ApprovalResult r = Inputs.JSON.readValue(Inputs.read(approvalsResult), ApprovalResult.class);
                return r.outcome() == ApprovalResult.Outcome.BLOCKED ? JiraRequests.Stage.IN_PROGRESS
                        : JiraRequests.Stage.AWAITING_APPROVAL;
            }
            if (verdict != null) {
                Verdict v = Inputs.JSON.readValue(Inputs.read(verdict), Verdict.class);
                return v.verdict() == Verdict.Outcome.FAIL ? JiraRequests.Stage.IN_PROGRESS : JiraRequests.Stage.AWAITING_APPROVAL;
            }
            return JiraRequests.Stage.IN_PROGRESS;
        }

        @SuppressWarnings("unchecked")
        Map<JiraRequests.Stage, String> statuses() {
            Map<JiraRequests.Stage, String> out = new EnumMap<>(JiraRequests.Stage.class);
            if (profile == null) {
                return out;
            }
            Object root = YamlLoader.load(Inputs.read(profile)).root();
            if (root instanceof Map<?, ?> m && m.get("profile") instanceof Map<?, ?> nested) {
                root = nested;
            }
            if (root instanceof Map<?, ?> m && m.get("jira") instanceof Map<?, ?> jira
                    && jira.get("statuses") instanceof Map<?, ?> st) {
                st.forEach((k, v) -> out.put(JiraRequests.Stage.parse(String.valueOf(k)), String.valueOf(v)));
            }
            return out;
        }

        static String defaultText() {
            String title = env.apply("CI_MERGE_REQUEST_TITLE");
            if (title != null) {
                String branch = env.apply("CI_MERGE_REQUEST_SOURCE_BRANCH_NAME");
                return title + " " + (branch == null ? "" : branch);
            }
            String msg = env.apply("CI_COMMIT_MESSAGE");
            return msg == null ? "" : msg;
        }

        static String defaultRef(String text) {
            String iid = env.apply("CI_MERGE_REQUEST_IID");
            String path = env.apply("CI_PROJECT_PATH");
            if (iid != null) {
                return (path == null ? "" : path) + "!" + iid;
            }
            // GitLab's merge commit message ends with "See merge request group/project!7".
            var m = java.util.regex.Pattern.compile("See merge request (\\S+![0-9]+)").matcher(text);
            if (m.find()) {
                return m.group(1);
            }
            String sha = env.apply("CI_COMMIT_SHORT_SHA");
            return sha == null ? "unknown" : "commit " + sha;
        }

        static String defaultUrl() {
            String iid = env.apply("CI_MERGE_REQUEST_IID");
            String project = env.apply("CI_MERGE_REQUEST_PROJECT_URL");
            if (iid != null && project != null) {
                return project + "/-/merge_requests/" + iid;
            }
            return null;
        }
    }
}
