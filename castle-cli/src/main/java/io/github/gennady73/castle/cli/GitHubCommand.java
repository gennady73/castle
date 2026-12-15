package io.github.gennady73.castle.cli;

import com.fasterxml.jackson.databind.JsonNode;
import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.forge.github.GitHubApi;
import io.github.gennady73.castle.forge.github.GitHubGate;
import io.github.gennady73.castle.policy.Verdict;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.function.Function;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

@Command(name = "github", mixinStandardHelpOptions = true,
        description = {"GitHub adapter. Defaults come from GitHub Actions variables: GITHUB_API_URL,",
                "GITHUB_REPOSITORY, and the pull request number from GITHUB_EVENT_PATH. The token is",
                "read from the variable named by --token-env (default GITHUB_TOKEN)."},
        subcommands = {GitHubCommand.Gate.class, GitHubCommand.Note.class})
final class GitHubCommand implements Runnable {

    /** Seam for tests: where Actions variables and the token come from. */
    static Function<String, String> env = System::getenv;

    @Spec
    CommandSpec spec;

    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    static final class Connection {
        @Option(names = "--api-url", description = "GitHub REST root. Default: $GITHUB_API_URL or https://api.github.com.")
        String apiUrl;

        @Option(names = "--repo", description = "owner/name. Default: $GITHUB_REPOSITORY.")
        String repo;

        @Option(names = "--pr", description = "Pull request number. Default: from the event in $GITHUB_EVENT_PATH.")
        Long pr;

        @Option(names = "--token-env", defaultValue = "GITHUB_TOKEN",
                description = "Variable that holds the token. Default: ${DEFAULT-VALUE}.")
        String tokenEnv;

        GitHubApi api() {
            String url = apiUrl != null ? apiUrl : orElse(env.apply("GITHUB_API_URL"), "https://api.github.com");
            String r = repo != null ? repo : required("GITHUB_REPOSITORY", "--repo");
            String token = env.apply(tokenEnv);
            if (token == null || token.isBlank()) {
                throw new IllegalArgumentException("No GitHub token: pass ${{ github.token }} as " + tokenEnv);
            }
            return new GitHubApi(url, r, token);
        }

        long pr() throws java.io.IOException {
            if (pr != null) {
                return pr;
            }
            return Long.parseLong(prFromEvent(required("GITHUB_EVENT_PATH", "--pr")));
        }

        private static String orElse(String v, String fallback) {
            return v == null || v.isBlank() ? fallback : v;
        }

        private static String required(String var, String option) {
            String v = env.apply(var);
            if (v == null || v.isBlank()) {
                throw new IllegalArgumentException(option + " is missing and $" + var + " is not set");
            }
            return v;
        }
    }

    @Command(name = "gate", mixinStandardHelpOptions = true,
            description = {"The approval gate: read the pull request's reviews, decide with Castle's rules,",
                    "update Castle's approvals comment, and exit 0 MERGEABLE, 3 WAITING or 1 BLOCKED.",
                    "Only a reviewer's latest decision on the head commit counts."})
    static final class Gate implements Callable<Integer> {
        @Mixin
        Connection connection;

        @Option(names = "--verdict", required = true, description = "verdict.json from 'castle check --out'.")
        Path verdict;

        @Option(names = "--catalog", description = "Catalog snapshot (JSON), for team membership.")
        Path catalog;

        @Option(names = "--evidence", description = "evidence.json from 'castle trial evidence', when the pipeline ran a trial.")
        Path evidence;

        @Option(names = "--no-comment", negatable = true, defaultValue = "true", fallbackValue = "true",
                description = "Post or update the approvals comment. Default: on.")
        boolean comment;

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            Verdict v = Inputs.JSON.readValue(Inputs.read(verdict), Verdict.class);
            long number = connection.pr();
            GitHubGate gate = new GitHubGate(connection.api());
            ApprovalResult result = gate.evaluate(number, v, Inputs.catalog(catalog), Inputs.evidence(evidence));
            String report = ApprovalsMarkdown.render(result,
                    "Approve with a pull request review. The gate runs again on every review.");
            if (comment) {
                gate.upsertComment(number, "approvals", report);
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
            description = "Post a file, such as the Markdown check report, as Castle's comment; later runs update it.")
    static final class Note implements Callable<Integer> {
        @Mixin
        Connection connection;

        @Option(names = "--file", required = true, description = "Markdown file to post.")
        Path file;

        @Option(names = "--name", defaultValue = "check", description = "Which Castle comment to update. Default: ${DEFAULT-VALUE}.")
        String name;

        @Override
        public Integer call() throws Exception {
            new GitHubGate(connection.api()).upsertComment(connection.pr(), name, Inputs.read(file));
            return CastleCli.EXIT_PASS;
        }
    }

    /** The pull request number from the Actions event file. */
    static String prFromEvent(String path) throws java.io.IOException {
        JsonNode event = Inputs.JSON.readTree(Inputs.read(Path.of(path)));
        JsonNode n = event.path("pull_request").path("number");
        if (!n.canConvertToLong()) {
            throw new IllegalArgumentException("The event in $GITHUB_EVENT_PATH is not about a pull request; pass --pr");
        }
        return String.valueOf(n.asLong());
    }
}
