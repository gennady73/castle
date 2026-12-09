package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.diagram.View;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "diagram", mixinStandardHelpOptions = true,
        description = "Render the model as a Mermaid diagram, optionally marking changes against a base model.")
final class DiagramCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "The model.")
    Path model;

    @Option(names = "--base", description = "The model before the change, to mark additions and removals.")
    Path base;

    @Option(names = "--view", defaultValue = "simple", description = "simple or decisions. Default: ${DEFAULT-VALUE}.")
    String view;

    @Option(names = "--catalog", description = "Catalog snapshot (JSON), to show owners of existing topics.")
    Path catalog;

    @Option(names = "--markdown", description = "Wrap the diagram in a ```mermaid block, ready for an MR comment.")
    boolean markdown;

    @Spec
    CommandSpec spec;

    @Override
    public Integer call() {
        String text = new Castle().diagram(Inputs.read(model), base == null ? null : Inputs.read(base),
                View.valueOf(view.toUpperCase(Locale.ROOT)), Inputs.catalog(catalog));
        PrintWriter w = spec.commandLine().getOut();
        if (markdown) {
            w.println("```mermaid");
            w.print(text);
            w.println("```");
        } else {
            w.print(text);
        }
        w.flush();
        return CastleCli.EXIT_PASS;
    }
}
