package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.Castle;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "hash", mixinStandardHelpOptions = true,
        description = "Print the model hash that verdicts, approvals and evidence are tied to.")
final class HashCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "The model.")
    Path model;

    @Spec
    CommandSpec spec;

    @Override
    public Integer call() {
        spec.commandLine().getOut().println(new Castle().hash(Inputs.read(model)));
        spec.commandLine().getOut().flush();
        return CastleCli.EXIT_PASS;
    }
}
