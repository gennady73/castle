package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.Castle;
import java.io.PrintWriter;
import picocli.CommandLine;
import picocli.CommandLine.Command;

/** Entry point: {@code castle <command>}. */
@Command(name = "castle",
        mixinStandardHelpOptions = true,
        version = "castle " + Castle.VERSION,
        description = "Design-time governance for event streaming on Apache Kafka.",
        subcommands = {
                CheckCommand.class,
                ApprovalsCommand.class,
                DiagramCommand.class,
                TopologyCommand.class,
                CompleteCommand.class,
                HashCommand.class,
                CatalogCommand.class,
                DiscoverCommand.class,
                GenerateCommand.class,
                GitLabCommand.class,
                GitHubCommand.class,
                JiraCommand.class,
                RecertifyCommand.class,
                ScanCommand.class,
                TrialCommand.class
        })
public final class CastleCli implements Runnable {

    /** The check passed. */
    public static final int EXIT_PASS = 0;
    /** The check failed. */
    public static final int EXIT_FAIL = 1;
    /** Bad input: a file is missing or cannot be parsed. */
    public static final int EXIT_USAGE = 2;
    /** The check passed its machine controls but needs approvals. */
    public static final int EXIT_NEEDS_APPROVAL = 3;

    @CommandLine.Spec
    CommandLine.Model.CommandSpec spec;

    @Override
    public void run() {
        spec.commandLine().usage(System.out);
    }

    public static void main(String[] args) {
        System.exit(run(args));
    }

    public static int run(String... args) {
        return run(new PrintWriter(System.out, true), new PrintWriter(System.err, true), args);
    }

    /** Runs a command with the given output streams, so tests and embedders can capture them. */
    public static int run(PrintWriter out, PrintWriter err, String... args) {
        CommandLine cli = new CommandLine(new CastleCli());
        cli.setOut(out);
        cli.setErr(err);
        cli.setExecutionExceptionHandler((ex, cmd, parseResult) -> {
            cmd.getErr().println("castle: " + ex.getMessage());
            return EXIT_USAGE;
        });
        return cli.execute(args);
    }
}
