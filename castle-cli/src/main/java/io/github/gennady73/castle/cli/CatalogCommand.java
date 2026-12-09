package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.catalog.build.CatalogSourcesConfig;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

@Command(name = "catalog", mixinStandardHelpOptions = true,
        description = "Work with the catalog snapshot.",
        subcommands = CatalogCommand.Build.class)
final class CatalogCommand implements Runnable {

    @Spec
    CommandSpec spec;

    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    @Command(name = "build", mixinStandardHelpOptions = true,
            description = {"Build catalog.json from the sources in catalog-sources.yaml:",
                    "teams.yaml, forge group members, Strimzi KafkaTopic resources in Git,",
                    "the schema registry, and break-glass overrides.",
                    "The file is only rewritten when its content changes."})
    static final class Build implements Callable<Integer> {

        @Option(names = "--config", required = true, description = "catalog-sources.yaml")
        Path config;

        @Option(names = "--out", required = true, description = "catalog.json to write")
        Path out;

        @Option(names = "--now", description = "Build time (ISO-8601), for reproducible builds. Default: now.")
        String now;

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            String at = now != null ? Instant.parse(now).toString() : Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
            Catalog catalog = CatalogSourcesConfig.load(config, System::getenv).build(at);
            PrintWriter err = spec.commandLine().getErr();
            catalog.warnings().forEach(w -> err.println("warning: " + w));
            catalog.breakGlass().forEach(b -> err.println("BREAK-GLASS active: " + b.id() + " until " + b.expires()
                    + " (" + b.approvedBy() + "): " + b.reason()));
            err.flush();

            PrintWriter w = spec.commandLine().getOut();
            if (Files.exists(out)) {
                Catalog previous = Catalog.fromJson(Inputs.read(out));
                if (previous.contentHash().equals(catalog.contentHash())) {
                    w.println("unchanged " + catalog.contentHash());
                    w.flush();
                    return CastleCli.EXIT_PASS;
                }
            }
            Inputs.write(out, Inputs.json(catalog) + System.lineSeparator());
            w.printf("wrote %s: %d teams, %d topics, %d subjects, %s%n", out, catalog.teams().size(),
                    catalog.topics().size(), catalog.subjects().size(), catalog.contentHash());
            w.flush();
            return CastleCli.EXIT_PASS;
        }
    }
}
