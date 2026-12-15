package io.github.gennady73.castle.cli;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.diagram.View;
import io.github.gennady73.castle.topology.Topology;
import io.github.gennady73.castle.topology.TopologyRenderers;
import io.github.gennady73.castle.topology.publish.PublishTarget;
import io.github.gennady73.castle.topology.publish.TopologyPublisher;
import io.github.gennady73.castle.topology.publish.TopologyPublishers;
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
                "Directories are searched for *.asyncapi.yaml and *.asyncapi.yml files.",
                "With --publish, every diagram.publish entry of the profile for the scope is rendered and",
                "published instead of printed."})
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

    @Option(names = "--publish",
            description = "Publish to the profile's diagram.publish targets for the scope, instead of printing.")
    boolean publish;

    @Option(names = "--profile", description = "Platform profile with diagram.publish, for --publish.")
    Path profile;

    @Option(names = "--scope",
            description = "change or catalog, for --publish. Default: change with --base, else catalog.")
    String scope;

    @Option(names = "--title", description = "Title for published views. Default: from the scope and services.")
    String title;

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
        if (publish) {
            return publish(castle, topology);
        }
        String text = castle.renderTopology(topology, format, View.valueOf(view.toUpperCase(Locale.ROOT)));
        if (markdown) {
            text = fence(format, text);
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

    private int publish(Castle castle, Topology topology) {
        PrintWriter w = spec.commandLine().getOut();
        PrintWriter e = spec.commandLine().getErr();
        if (profile == null) {
            e.println("castle: --publish needs --profile with diagram.publish");
            return CastleCli.EXIT_USAGE;
        }
        String s = scope != null ? scope : base != null ? PublishTarget.CHANGE : PublishTarget.CATALOG;
        List<PublishTarget> targets = PublishTarget.fromProfileYaml(Inputs.read(profile)).stream()
                .filter(t -> t.scope().equals(s)).toList();
        if (targets.isEmpty()) {
            w.println("No diagram.publish entries for scope " + s + " in " + profile + "; nothing published.");
            return CastleCli.EXIT_PASS;
        }
        for (PublishTarget t : targets) {
            if (TopologyPublishers.byName(t.to()).isEmpty()) {
                e.println("castle: no publisher named '" + t.to() + "'. Known: "
                        + String.join(", ", TopologyPublishers.names()));
                return CastleCli.EXIT_USAGE;
            }
            if (TopologyRenderers.byFormat(t.format()).isEmpty()) {
                e.println("castle: publisher '" + t.to() + "' asks for unknown format '" + t.format() + "'. Known: "
                        + String.join(", ", TopologyRenderers.formats()));
                return CastleCli.EXIT_USAGE;
            }
        }
        String heading = title != null ? title : defaultTitle(s, topology);
        int exit = CastleCli.EXIT_PASS;
        for (PublishTarget t : targets) {
            TopologyPublisher publisher = TopologyPublishers.byName(t.to()).orElseThrow();
            String text = castle.renderTopology(topology, t.format(), t.view());
            try {
                TopologyPublisher.Result r = publisher.publish(
                        new TopologyPublisher.Publication(s, t.format(), text, heading, topology), t.settings());
                String where = r.location() != null && (r.message() == null || !r.message().contains(r.location()))
                        ? " (" + r.location() + ")" : "";
                w.println(t.to() + ": " + r.message() + where);
            } catch (Exception ex) {
                // One failing target must not hide the others; the job still fails at the end.
                e.println("castle: " + t.to() + " failed: " + ex.getMessage());
                exit = CastleCli.EXIT_FAIL;
            }
        }
        w.flush();
        return exit;
    }

    private static String defaultTitle(String scope, Topology t) {
        if (PublishTarget.CHANGE.equals(scope)) {
            return "Topology: " + String.join(", ", t.services().stream()
                    .filter(x -> x.change() != Topology.Change.REMOVED).map(Topology.Service::id).toList());
        }
        return "Kafka topology" + (t.environment() == null ? "" : " (" + t.environment() + ")");
    }

    /** Wraps text in a fenced code block in the given language, ready for Markdown. */
    static String fence(String language, String text) {
        return "```" + language + "\n" + text + (text.endsWith("\n") ? "" : "\n") + "```\n";
    }

    /** Reads every model file, expanding directories, in a stable order. */
    static List<String> read(List<Path> paths) {
        return files(paths).stream().map(Inputs::read).toList();
    }

    /** Model files, expanding directories to their *.asyncapi.yaml and *.asyncapi.yml files, in a stable order. */
    static List<Path> files(List<Path> paths) {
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
        return files;
    }
}
