package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.atlassian.JiraApi;
import io.github.gennady73.castle.atlassian.JiraIssues;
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
        subcommands = {JiraCommand.Recertify.class, JiraCommand.Issue.class})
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
}
