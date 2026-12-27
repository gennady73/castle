package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.generate.GenerationInput;
import io.github.gennady73.castle.generate.Generator;
import io.github.gennady73.castle.generate.Generators;
import io.github.gennady73.castle.model.AsyncApiReader;
import io.github.gennady73.castle.model.ModelDocument;
import io.github.gennady73.castle.model.YamlLoader;
import io.github.gennady73.castle.policy.CheckSources;
import io.github.gennady73.castle.policy.Verdict;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

@Command(name = "generate", mixinStandardHelpOptions = true,
        description = {"Generate platform resources from a model (ADR 0010).",
                "Runs the check first and refuses a model that fails it.",
                "Target strimzi writes KafkaTopic and KafkaUser resources; target registry writes",
                "a schema registration Job. Settings come from the profile's generators.<target>",
                "section. Files are only written, never applied. With --check, nothing is written:",
                "exit 1 if the files under --out differ from what would be generated, or, with --base,",
                "when a file the model no longer generates is still there."})
final class GenerateCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "The model: an AsyncAPI 3 file with x-castle extensions.")
    Path model;

    @Option(names = "--profile", required = true, description = "Organization profile (YAML) with a generators section.")
    Path profile;

    @Option(names = "--catalog", description = "Catalog snapshot (JSON). Topics another team owns get ACLs only.")
    Path catalog;

    @Option(names = "--target", defaultValue = "strimzi", description = "Target: ${COMPLETION-CANDIDATES}. Default: ${DEFAULT-VALUE}.",
            completionCandidates = Targets.class)
    String target;

    @Option(names = "--out", description = "Directory to write to. Default: print all files to standard output.")
    Path out;

    @Option(names = "--check", description = "Compare with the files under --out instead of writing; exit 1 when any is missing or different.")
    boolean check;

    @Option(names = "--base", description = {
            "With --check: the model before the change, such as the merge request's base version.",
            "A file it generated that the model no longer generates must be deleted from --out;",
            "a file left behind keeps the topic or user on the cluster. A missing file means a new model."})
    Path base;

    @Spec
    CommandSpec spec;

    static final class Targets implements Iterable<String> {
        @Override
        public java.util.Iterator<String> iterator() {
            return Generators.targets().iterator();
        }
    }

    @Override
    public Integer call() {
        PrintWriter err = spec.commandLine().getErr();
        PrintWriter w = spec.commandLine().getOut();
        Generator generator = Generators.byTarget(target).orElse(null);
        if (generator == null) {
            err.println("castle: unknown target '" + target + "'. Known targets: " + String.join(", ", Generators.targets()));
            err.flush();
            return CastleCli.EXIT_USAGE;
        }
        String text = Inputs.read(model);
        String profileText = Inputs.read(profile);
        Catalog cat = Inputs.catalog(catalog);
        var parsedProfile = Inputs.profile(profile);
        Verdict verdict = new Castle().check(model.toString(), text, parsedProfile, cat,
                new CheckSources(null, null, null, List.of(), Inputs.defaultPartitions(profileText), false));
        if (verdict.verdict() == Verdict.Outcome.FAIL) {
            err.println("castle: " + model + " fails the check, so nothing was generated. Run castle check for details.");
            err.flush();
            return CastleCli.EXIT_FAIL;
        }
        ModelDocument doc = YamlLoader.load(text);
        List<Generator.GeneratedFile> files = generator.generate(new GenerationInput(
                AsyncApiReader.read(doc).model(), doc, cat, Generators.settings(profileText, target),
                model.toAbsolutePath().getParent(), verdict.level() < 3 ? parsedProfile.defaultRates() : null));
        if (check) {
            if (out == null) {
                err.println("castle: --check needs --out, the directory that holds the committed files");
                err.flush();
                return CastleCli.EXIT_USAGE;
            }
            int differ = 0;
            for (Generator.GeneratedFile f : files) {
                Path path = out.resolve(f.path());
                String existing = java.nio.file.Files.exists(path) ? Inputs.read(path) : null;
                if (existing == null) {
                    w.println("missing: " + path);
                    differ++;
                } else if (!existing.equals(f.content())) {
                    w.println("differs: " + path);
                    firstDifference(w, existing, f.content());
                    differ++;
                }
            }
            int leftBehind = 0;
            for (Path path : leftBehind(generator, cat, profileText, parsedProfile, files)) {
                w.println("left behind: " + path + " (the model no longer generates it; delete it in this change)");
                leftBehind++;
            }
            if (leftBehind > 0) {
                w.printf("%d files under %s are no longer generated by %s. Delete them, or the cluster keeps them.%n",
                        leftBehind, out, model);
            }
            if (differ > 0) {
                w.printf("%d of %d generated files are out of date. Run: castle generate %s --profile %s%s --target %s --out %s%n",
                        differ, files.size(), model, profile, catalog == null ? "" : " --catalog " + catalog, target, out);
                w.flush();
                return CastleCli.EXIT_FAIL;
            }
            if (leftBehind > 0) {
                w.flush();
                return CastleCli.EXIT_FAIL;
            }
            w.printf("%d files for target %s match %s%n", files.size(), target, out);
            w.flush();
            return CastleCli.EXIT_PASS;
        }
        if (out == null) {
            for (int i = 0; i < files.size(); i++) {
                if (i > 0) {
                    w.println("---");
                }
                w.print(files.get(i).content());
            }
        } else {
            for (Generator.GeneratedFile f : files) {
                Inputs.write(out.resolve(f.path()), f.content());
                w.println("wrote " + out.resolve(f.path()));
            }
            w.printf("%d files for target %s, model %s%n", files.size(), target, verdict.modelHash());
        }
        w.flush();
        return CastleCli.EXIT_PASS;
    }

    /** The first differing line, so the CI log shows what changed without a diff tool. */
    private static void firstDifference(PrintWriter w, String committed, String generated) {
        String[] a = committed.split("\n", -1);
        String[] b = generated.split("\n", -1);
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            String x = i < a.length ? a[i] : "<end of file>";
            String y = i < b.length ? b[i] : "<end of file>";
            if (!x.equals(y)) {
                w.printf("  line %d%n  committed: %s%n  generated: %s%n", i + 1, x, y);
                return;
            }
        }
    }

    /**
     * Files under --out that the base model generated and the model no longer does. The base is
     * generated without the check, since it already passed when it was merged.
     */
    private List<Path> leftBehind(Generator generator, Catalog cat, String profileText,
            io.github.gennady73.castle.policy.Profile parsedProfile, List<Generator.GeneratedFile> files) {
        if (base == null || !java.nio.file.Files.isRegularFile(base)) {
            return List.of();
        }
        List<Generator.GeneratedFile> before;
        try {
            ModelDocument baseDoc = YamlLoader.load(Inputs.read(base));
            // Schema files are resolved next to the model: the base copy usually sits elsewhere.
            before = generator.generate(new GenerationInput(
                    AsyncApiReader.read(baseDoc).model(), baseDoc, cat, Generators.settings(profileText, target),
                    model.toAbsolutePath().getParent(), parsedProfile.defaultRates()));
        } catch (RuntimeException e) {
            spec.commandLine().getErr().println("castle: warning: cannot generate from the base model " + base + " ("
                    + e.getMessage() + "), so files left behind are not checked");
            return List.of();
        }
        java.util.Set<String> now = new java.util.HashSet<>();
        files.forEach(f -> now.add(f.path()));
        return before.stream().map(Generator.GeneratedFile::path).filter(p -> !now.contains(p)).distinct().sorted()
                .map(out::resolve).filter(java.nio.file.Files::exists).toList();
    }
}
