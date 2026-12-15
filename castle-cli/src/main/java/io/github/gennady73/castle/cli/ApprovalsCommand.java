package io.github.gennady73.castle.cli;

import com.fasterxml.jackson.core.JsonProcessingException;
import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.approval.Approvals;
import io.github.gennady73.castle.policy.Verdict;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

@Command(name = "approvals", mixinStandardHelpOptions = true,
        description = {"Decide whether a merge request's approvals satisfy its verdict.",
                "The requester never counts. Exit codes: 0 MERGEABLE, 3 WAITING, 1 BLOCKED, 2 bad input."})
final class ApprovalsCommand implements Callable<Integer> {

    @Option(names = "--verdict", required = true, description = "verdict.json written by 'castle check --out'.")
    Path verdict;

    @Option(names = "--approvals", required = true,
            description = "JSON: {\"requester\": \"login\", \"modelHash\": \"sha256:...\", \"approvers\": [\"login\"]}")
    Path approvals;

    @Option(names = "--catalog", description = "Catalog snapshot (JSON), for team membership.")
    Path catalog;

    @Option(names = "--evidence", description = "evidence.json from 'castle trial evidence'. Needed from level 3 when the profile sets trial.required.")
    Path evidence;

    @Option(names = "--format", defaultValue = "text", description = "text or json.")
    String format;

    @Spec
    CommandSpec spec;

    @Override
    public Integer call() throws JsonProcessingException {
        Verdict v = Inputs.JSON.readValue(Inputs.read(verdict), Verdict.class);
        ApprovalResult result = new Castle().approvals(v, Approvals.fromJson(Inputs.read(approvals)),
                Inputs.catalog(catalog), Inputs.evidence(evidence));
        PrintWriter w = spec.commandLine().getOut();
        if ("json".equals(format)) {
            w.println(Inputs.json(result));
        } else {
            w.println(result.outcome());
            for (ApprovalResult.Item i : result.items()) {
                w.printf("%s %-22s %-24s %s%n", i.satisfied() ? "+" : "o", i.control(), i.team(),
                        i.satisfied() ? "approved by " + i.satisfiedBy() : "waiting: " + i.reason());
            }
            result.messages().forEach(m -> w.println("  " + m));
        }
        w.flush();
        return switch (result.outcome()) {
            case MERGEABLE -> CastleCli.EXIT_PASS;
            case WAITING -> CastleCli.EXIT_NEEDS_APPROVAL;
            case BLOCKED -> CastleCli.EXIT_FAIL;
        };
    }
}
