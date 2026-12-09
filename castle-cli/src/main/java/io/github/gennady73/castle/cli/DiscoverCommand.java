package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.discover.ClusterView;
import io.github.gennady73.castle.discover.DraftModelGenerator;
import io.github.gennady73.castle.discover.KafkaClusterView;
import io.github.gennady73.castle.discover.RegistryView;
import java.io.PrintWriter;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

@Command(name = "discover", mixinStandardHelpOptions = true,
        description = {"Draft a model from what a dev or staging cluster shows about one service:",
                "the topics its ACLs allow it to read or write, their settings, and registry subjects.",
                "The draft is a baseline for promotion, not a request. Owner, purpose and",
                "classification are left as TODOs, so castle check fails until a person fills them in.",
                "Production clusters are refused: production is described by Git (ADR 0009)."})
final class DiscoverCommand implements Callable<Integer> {

    @Option(names = "--bootstrap", required = true, description = "Kafka bootstrap servers of the dev or staging cluster")
    String bootstrap;

    @Option(names = "--command-config", description = "Admin client properties (security.protocol, sasl.*, ssl.*)")
    Path commandConfig;

    @Option(names = "--environment", required = true, description = "Name of the cluster's environment, such as dev or staging")
    String environment;

    @Option(names = "--target-environment", defaultValue = "prod",
            description = "Environment the draft will be requested for (default: ${DEFAULT-VALUE})")
    String targetEnvironment;

    @Option(names = "--principal", required = true, description = "The service's Kafka principal, such as User:warehouse-service")
    String principal;

    @Option(names = "--title", description = "Service name for info.title. Default: the principal's name.")
    String title;

    @Option(names = "--registry", description = "Schema registry URL (Confluent-compatible API)")
    String registry;

    @Option(names = "--produces", split = ",", description = "Topics the service writes, when the cluster has no ACLs")
    List<String> produces = new ArrayList<>();

    @Option(names = "--consumes", split = ",", description = "Topics the service reads, when the cluster has no ACLs")
    List<String> consumes = new ArrayList<>();

    @Option(names = "--out", description = "File to write the draft to. Default: standard output.")
    Path out;

    @Spec
    CommandSpec spec;

    /** Seam for tests: builds the cluster view from the options. */
    static java.util.function.Function<Properties, ClusterView> clusterFactory = KafkaClusterView::new;

    @Override
    public Integer call() throws Exception {
        PrintWriter err = spec.commandLine().getErr();
        if (DraftModelGenerator.isProduction(environment)) {
            err.println("castle: discover reads only dev or staging clusters, not '" + environment
                    + "'. Production is described by Git (ADR 0009).");
            err.flush();
            return CastleCli.EXIT_USAGE;
        }
        Properties props = new Properties();
        if (commandConfig != null) {
            try (Reader r = Files.newBufferedReader(commandConfig)) {
                props.load(r);
            }
        }
        props.put("bootstrap.servers", bootstrap);
        props.putIfAbsent("client.id", "castle-discover");

        String name = title != null ? title : principal.substring(principal.indexOf(':') + 1);
        DraftModelGenerator.Request req = new DraftModelGenerator.Request(name, principal, environment,
                targetEnvironment, produces, consumes);
        ClusterView cluster = clusterFactory.apply(props);
        DraftModelGenerator.Draft draft;
        try {
            draft = DraftModelGenerator.generate(req, cluster,
                    registry != null ? RegistryView.http(registry) : RegistryView.NONE);
        } finally {
            if (cluster instanceof AutoCloseable c) {
                c.close();
            }
        }
        draft.warnings().forEach(w -> err.println("warning: " + w));
        err.flush();
        PrintWriter w = spec.commandLine().getOut();
        if (out != null) {
            Inputs.write(out, draft.yaml());
            w.printf("wrote %s: %d topics, %d operations. Fill in the TODOs, then run castle check.%n",
                    out, draft.channels(), draft.operations());
        } else {
            w.print(draft.yaml());
        }
        w.flush();
        return CastleCli.EXIT_PASS;
    }
}
