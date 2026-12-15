package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.trial.Evidence;
import io.github.gennady73.castle.trial.Measurements;
import io.github.gennady73.castle.trial.TrialPlan;
import io.github.gennady73.castle.trial.harness.ClientConfigs;
import io.github.gennady73.castle.trial.harness.TrialRunner;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "trial", mixinStandardHelpOptions = true,
        description = {"Evidence before approval: plan a trial run from the model, run it in the trial tier,",
                "and turn the measurements into evidence tied to the model hash."},
        subcommands = {TrialCommand.Plan.class, TrialCommand.Run.class, TrialCommand.EvidenceCmd.class})
final class TrialCommand implements Runnable {

    @Spec
    CommandSpec spec;

    @Override
    public void run() {
        spec.commandLine().usage(spec.commandLine().getOut());
    }

    @Command(name = "plan", mixinStandardHelpOptions = true,
            description = "Derive the trial plan: load from x-castle-rates, thresholds from the profile, negative tests from x-castle-access.")
    static final class Plan implements Callable<Integer> {
        @Parameters(index = "0", description = "The model.")
        Path model;

        @Option(names = "--profile", description = "Organization profile, for the trial thresholds.")
        Path profile;

        @Option(names = "--out", description = "Write the plan as JSON here. Default: print it.")
        Path out;

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() {
            TrialPlan plan = new Castle().trialPlan(Inputs.read(model), Inputs.profile(profile));
            String json = Inputs.json(plan);
            if (out != null) {
                Inputs.write(out, json);
            }
            PrintWriter w = spec.commandLine().getOut();
            if (out == null) {
                w.println(json);
            } else {
                w.printf("plan %s: %d producers, %d consumers, %d thresholds, %d negative tests, %d s%n",
                        plan.hash().substring(0, 19), plan.producers().size(), plan.consumers().size(),
                        plan.thresholds().size(), plan.negatives().size(), plan.durationSeconds());
                plan.notes().forEach(n -> w.println("  " + n));
            }
            w.flush();
            return CastleCli.EXIT_PASS;
        }
    }

    @Command(name = "run", mixinStandardHelpOptions = true,
            description = {"Run a plan in the trial tier with the Kafka Java client. Synthetic data only.",
                    "Credentials per principal come from --credentials: <principal>.properties, or a mounted",
                    "Strimzi user Secret folder <principal>/ (SCRAM sasl.jaas.config, or TLS user.p12 + user.password)."})
    static final class Run implements Callable<Integer> {
        @Option(names = "--plan", required = true, description = "plan.json from 'castle trial plan --out'.")
        Path plan;

        @Option(names = "--bootstrap", description = "Bootstrap servers of the trial tier's Kafka.")
        String bootstrap;

        @Option(names = "--client-config", description = "Common client properties: security.protocol, trust store, and so on.")
        Path clientConfig;

        @Option(names = "--credentials", description = "Folder with each principal's credentials.")
        Path credentials;

        @Option(names = "--run-id", description = "Run id. Default: $CI_PIPELINE_ID-$CI_JOB_ID, $GITHUB_RUN_ID, or the start time.")
        String runId;

        @Option(names = "--tier", description = "Where it runs, for the evidence. Default: $CASTLE_TRIAL_TIER or the bootstrap address.")
        String tier;

        @Option(names = "--duration", description = "Override the plan's duration, in seconds (for a smoke test; the evidence records it).")
        Integer duration;

        @Option(names = "--out", required = true, description = "Write the measurements as JSON here.")
        Path out;

        @Option(names = "--evidence", description = "Also evaluate and write evidence.json here.")
        Path evidence;

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            TrialPlan p = Inputs.JSON.readValue(Inputs.read(plan), TrialPlan.class);
            TrialPlan toRun = duration == null ? p : new TrialPlan(p.model(), p.modelHash(), p.profileHash(), duration,
                    Math.min(p.warmupSeconds(), Math.max(0, duration - 1)),
                    p.topics(), p.producers(), p.consumers(), p.thresholds(), p.negatives(), p.notes());
            Map<String, Object> common = new LinkedHashMap<>();
            if (clientConfig != null) {
                common.putAll(ClientConfigs.load(clientConfig));
            }
            if (bootstrap != null) {
                common.put("bootstrap.servers", bootstrap);
            }
            if (!common.containsKey("bootstrap.servers")) {
                throw new IllegalArgumentException("Give --bootstrap or bootstrap.servers in --client-config.");
            }
            String id = runId != null ? runId : defaultRunId();
            String where = tier != null ? tier
                    : System.getenv("CASTLE_TRIAL_TIER") != null ? System.getenv("CASTLE_TRIAL_TIER")
                    : String.valueOf(common.get("bootstrap.servers"));
            PrintWriter w = spec.commandLine().getOut();
            TrialRunner runner = new TrialRunner(new ClientConfigs(common, credentials),
                    TrialRunner.Settings.defaults(id, where), Clock.systemUTC(), m -> {
                        w.println("trial: " + m);
                        w.flush();
                    });
            Measurements m = runner.run(toRun);
            if (duration != null) {
                java.util.List<String> notes = new java.util.ArrayList<>(m.notes());
                notes.add("Run with --duration " + duration + " s instead of the plan's " + p.durationSeconds() + " s.");
                m = new Measurements(m.runId(), p.hash(), m.tier(), m.startedAt(), m.finishedAt(), m.producers(),
                        m.consumers(), m.negatives(), java.util.List.copyOf(notes));
            }
            Inputs.write(out, Inputs.json(m));
            if (evidence == null) {
                w.println("measurements written to " + out);
                w.flush();
                return CastleCli.EXIT_PASS;
            }
            Evidence e = new Castle().evidence(p, m);
            Inputs.write(evidence, Inputs.json(e));
            w.print(EvidenceMarkdown.render(e, null));
            w.flush();
            return e.outcome() == Evidence.Outcome.PASS ? CastleCli.EXIT_PASS : CastleCli.EXIT_FAIL;
        }

        private static String defaultRunId() {
            String pipeline = System.getenv("CI_PIPELINE_ID");
            String job = System.getenv("CI_JOB_ID");
            if (pipeline != null && job != null) {
                return pipeline + "-" + job;
            }
            String gh = System.getenv("GITHUB_RUN_ID");
            if (gh != null) {
                return gh + "-" + String.valueOf(System.getenv("GITHUB_RUN_ATTEMPT"));
            }
            return "local-" + Clock.systemUTC().instant().toString().replaceAll("[^0-9TZ]", "");
        }
    }

    @Command(name = "evidence", mixinStandardHelpOptions = true,
            description = {"Turn a plan and measurements into evidence: pass or fail per threshold and negative test.",
                    "Exit codes: 0 PASS, 1 FAIL, 2 bad input."})
    static final class EvidenceCmd implements Callable<Integer> {
        @Option(names = "--plan", required = true, description = "plan.json.")
        Path plan;

        @Option(names = "--measurements", required = true, description = "measurements.json from 'castle trial run'.")
        Path measurements;

        @Option(names = "--out", description = "Write evidence.json here.")
        Path out;

        @Option(names = "--format", defaultValue = "markdown", description = "markdown or json. Default: ${DEFAULT-VALUE}.")
        String format;

        @Option(names = "--link", description = "Where the full evidence is kept, such as the CI artifact URL.")
        String link;

        @Spec
        CommandSpec spec;

        @Override
        public Integer call() throws Exception {
            TrialPlan p = Inputs.JSON.readValue(Inputs.read(plan), TrialPlan.class);
            Measurements m = Inputs.JSON.readValue(Inputs.read(measurements), Measurements.class);
            Evidence e = new Castle().evidence(p, m);
            if (out != null) {
                Inputs.write(out, Inputs.json(e));
            }
            PrintWriter w = spec.commandLine().getOut();
            w.print("json".equals(format) ? Inputs.json(e) + "\n" : EvidenceMarkdown.render(e, link));
            w.flush();
            return e.outcome() == Evidence.Outcome.PASS ? CastleCli.EXIT_PASS : CastleCli.EXIT_FAIL;
        }
    }
}
