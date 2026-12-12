package io.github.gennady73.castle.cli;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.diagram.View;
import io.github.gennady73.castle.topology.Topology;
import io.github.gennady73.castle.topology.TopologyRenderers;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "topology", mixinStandardHelpOptions = true,
        description = {
                "Render who produces and consumes what across several models: services, topics, owning teams,",
                "principals and groups, what a change adds or removes, and where its approvals stand (ADR 0015).",
                "Directories are searched for *.asyncapi.yaml and *.asyncapi.yml files."})
final class TopologyCommand implements Callable<Integer> {

    @Parameters(arity = "1..*", description = "Models, or directories that hold them.")
    List<Path> models;

    @Option(names = "--base", arity = "1..*",
            description = "The models before the change (files or directories), to mark additions and removals.")
    List<Path> base;

    @Option(names = "--catalog", description = "Catalog snapshot (JSON), for owners, team names and existing topics.")
    Path catalog;

    @Option(names = "--catalog-topics",
            description = "Also show topics that only the catalog knows, without clients.")
    boolean catalogTopics;

    @Option(names = "--approvals-result",
            description = "Approval result written by 'castle approvals --format json', to show approval state.")
    Path approvalsResult;

    @Option(names = "--format", defaultValue = "mermaid", completionCandidates = Formats.class,
            description = "Output format: ${COMPLETION-CANDIDATES}. Default: ${DEFAULT-VALUE}.")
    String format;

    @Option(names = "--view", defaultValue = "simple", description = "simple or decisions. Default: ${DEFAULT-VALUE}.")
    String view;

    @Option(names = "--markdown", description = "Wrap the output in a fenced code block, ready for an MR comment.")
    boolean markdown;

    @Option(names = "--out", description = "Write to this file instead of standard output.")
    Path out;

    @Spec
    CommandSpec spec;

    static final class Formats implements Iterable<String> {
        @Override
        public Iterator<String> iterator() {
            return TopologyRenderers.formats().iterator();
        }
    }

    private static final ObjectMapper LENIENT = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Override
    public Integer call() throws IOException {
        if (TopologyRenderers.byFormat(format).isEmpty()) {
            spec.commandLine().getErr().println("castle: unknown format '" + format + "'. Known: "
                    + String.join(", ", TopologyRenderers.formats()));
            return CastleCli.EXIT_USAGE;
        }
        List<String> texts = read(models);
        if (texts.isEmpty()) {
            spec.commandLine().getErr().println("castle: no models found in " + models);
            return CastleCli.EXIT_USAGE;
        }
        ApprovalResult approvals = approvalsResult == null ? null
                : LENIENT.readValue(Inputs.read(approvalsResult), ApprovalResult.class);
        Castle castle = new Castle();
        Topology topology = castle.topology(texts, base == null ? null : read(base), Inputs.catalog(catalog),
                approvals, catalogTopics);
        String text = castle.renderTopology(topology, format, View.valueOf(view.toUpperCase(Locale.ROOT)));
        if (markdown) {
            text = "```" + format + "\n" + text + (text.endsWith("\n") ? "" : "\n") + "```\n";
        }
        if (out != null) {
            Inputs.write(out, text);
        } else {
            PrintWriter w = spec.commandLine().getOut();
            w.print(text);
            w.flush();
        }
        return CastleCli.EXIT_PASS;
    }

    /** Reads every model file, expanding directories, in a stable order. */
    static List<String> read(List<Path> paths) {
        List<Path> files = new ArrayList<>();
        for (Path p : paths) {
            if (Files.isDirectory(p)) {
                try (Stream<Path> walk = Files.walk(p)) {
                    walk.filter(Files::isRegularFile)
                            .filter(f -> {
                                String n = f.getFileName().toString();
                                return n.endsWith(".asyncapi.yaml") || n.endsWith(".asyncapi.yml");
                            })
                            .sorted()
                            .forEach(files::add);
                } catch (IOException e) {
                    throw new UncheckedIOException("Cannot read " + p + ": " + e.getMessage(), e);
                }
            } else {
                files.add(p);
            }
        }
        return files.stream().map(Inputs::read).toList();
    }
}
