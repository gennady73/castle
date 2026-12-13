package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.catalog.build.StrimziGrants;
import io.github.gennady73.castle.discover.ClusterView;
import io.github.gennady73.castle.runtime.RuntimeScan;
import java.io.PrintWriter;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

@Command(name = "scan", mixinStandardHelpOptions = true,
        description = {"Scheduled runtime controls. They read the cluster through the Kafka Admin API and",
                "Git's GitOps folders, write a Markdown report, and change nothing."},
        subcommands = {ScanCommand.Drift.class, ScanCommand.Unused.class})
final class ScanCommand implements Runnable {

    @Spec
    CommandSpec spec;

    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    static final class Cluster {
        @Option(names = "--bootstrap", required = true, description = "Kafka bootstrap servers.")
        String bootstrap;

        @Option(names = "--command-config", description = "Admin client properties (security.protocol, sasl.*, ssl.*).")
        Path commandConfig;

        @Option(names = "--gitops", required = true, split = ",", description = "GitOps folders with KafkaTopic and KafkaUser resources.")
        List<Path> gitops;

        @Option(names = "--name", description = "Cluster name for the report. Default: the bootstrap servers.")
        String name;

        @Option(names = "--out", description = "Write the report here. Default: standard output.")
        Path out;

        ClusterView open() throws Exception {
            Properties props = new Properties();
            if (commandConfig != null) {
                try (Reader r = Files.newBufferedReader(commandConfig)) {
                    props.load(r);
                }
            }
            props.put("bootstrap.servers", bootstrap);
            props.putIfAbsent("client.id", "castle-scan");
            return DiscoverCommand.clusterFactory.apply(props);
        }

        String name() {
            return name != null ? name : bootstrap;
        }

        void write(CommandSpec spec, String markdown) {
            PrintWriter w = spec.commandLine().getOut();
            if (out != null) {
                Inputs.write(out, markdown);
                w.println("wrote " + out);
            } else {
                w.print(markdown);
            }
            w.flush();
        }

        static void close(ClusterView c) throws Exception {
            if (c instanceof AutoCloseable a) {
                a.close();
            }
        }
    }

    @Command(name = "drift", mixinStandardHelpOptions = true,
            description = "no-drift: topics and ALLOW ACLs on the cluster that no KafkaTopic or KafkaUser in Git declares.")
    static final class Drift implements Callable<Integer> {
        @Mixin
        Cluster cluster;

        @Option(names = "--ignore-prefix", split = ",", defaultValue = "__,_,strimzi-,strimzi.",
                description = "Topic name prefixes to skip, such as internal and operator topics. Default: ${DEFAULT-VALUE}.")
        List<String> ignore;

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            ClusterView c = cluster.open();
            RuntimeScan.DriftReport report;
            try {
                List<String> topics = c.topics().stream().map(ClusterView.TopicInfo::name).toList();
                List<RuntimeScan.ClusterAcl> acls = c.acls().stream().map(a -> new RuntimeScan.ClusterAcl(a.principal(),
                        a.resourceType(), a.patternType(), a.resourceName(), a.operation(), a.permission())).toList();
                report = RuntimeScan.drift(topics, acls, StrimziGrants.topics(cluster.gitops, null),
                        StrimziGrants.read(cluster.gitops, null), ignore);
            } finally {
                Cluster.close(c);
            }
            cluster.write(spec, RuntimeScan.driftMarkdown(report, cluster.name()));
            return CastleCli.EXIT_PASS;
        }
    }

    @Command(name = "unused", mixinStandardHelpOptions = true,
            description = {"unused-resources: topics in Git with no write within the window and no active consumer,",
                    "and not in the prod catalog. For dev and test clusters; a warning only."})
    static final class Unused implements Callable<Integer> {
        @Mixin
        Cluster cluster;

        @Option(names = "--prod-catalog", description = "The prod catalog: topics in it are never candidates.")
        Path prodCatalog;

        @Option(names = "--days", defaultValue = "30", description = "Window without writes. Default: ${DEFAULT-VALUE}.")
        int days;

        @Spec
        CommandSpec spec;

        static Instant now = null; // seam for tests

        @Override
        public Integer call() throws Exception {
            List<RuntimeScan.GitTopic> git = StrimziGrants.topics(cluster.gitops, null);
            ClusterView c = cluster.open();
            List<RuntimeScan.Activity> activity = new java.util.ArrayList<>();
            try {
                Set<String> onCluster = new java.util.HashSet<>(c.topics().stream().map(ClusterView.TopicInfo::name).toList());
                List<String> present = git.stream().map(RuntimeScan.GitTopic::name).filter(onCluster::contains).toList();
                Map<String, Instant> writes = present.isEmpty() ? Map.of() : c.lastWrites(present);
                Set<String> consumed = c.consumedTopics();
                for (String t : present) {
                    activity.add(new RuntimeScan.Activity(t, writes.get(t), consumed.contains(t)));
                }
            } finally {
                Cluster.close(c);
            }
            Instant at = now != null ? now : Instant.now();
            var unused = RuntimeScan.unused(git, activity, prodCatalog == null ? null : Inputs.catalog(prodCatalog), days, at);
            cluster.write(spec, RuntimeScan.unusedMarkdown(unused, cluster.name(), at));
            return CastleCli.EXIT_PASS;
        }
    }
}
