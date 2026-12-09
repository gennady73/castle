package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.complete.CompletionItem;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "complete", mixinStandardHelpOptions = true,
        description = "List value completions at a position. The same call a web editor will make over HTTP.")
final class CompleteCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "The model.")
    Path model;

    @Option(names = "--line", required = true, description = "1-based line.")
    int line;

    @Option(names = "--column", required = true, description = "1-based column of the cursor.")
    int column;

    @Option(names = "--profile", description = "Organization profile (YAML).")
    Path profile;

    @Option(names = "--catalog", description = "Catalog snapshot (JSON).")
    Path catalog;

    @Spec
    CommandSpec spec;

    @Override
    public Integer call() {
        List<CompletionItem> items = new Castle().complete(Inputs.read(model), line, column,
                Inputs.profile(profile), Inputs.catalog(catalog));
        PrintWriter w = spec.commandLine().getOut();
        w.println(Inputs.json(items));
        w.flush();
        return CastleCli.EXIT_PASS;
    }
}
