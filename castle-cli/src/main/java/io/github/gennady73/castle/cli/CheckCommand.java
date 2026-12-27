package io.github.gennady73.castle.cli;

import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.model.AsyncApiReader;
import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.model.Finding;
import io.github.gennady73.castle.model.YamlLoader;
import io.github.gennady73.castle.model.ModelParseException;
import io.github.gennady73.castle.policy.CheckSources;
import io.github.gennady73.castle.policy.Profile;
import io.github.gennady73.castle.policy.Verdict;
import io.github.gennady73.castle.schema.HttpSchemaRegistry;
import io.github.gennady73.castle.schema.SchemaRegistry;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;
import picocli.CommandLine.Model.CommandSpec;

@Command(name = "check", mixinStandardHelpOptions = true,
        description = {"Run the request check on a model.",
                "Exit codes: 0 PASS, 1 FAIL, 3 NEEDS_APPROVAL, 2 bad input."})
final class CheckCommand implements Callable<Integer> {

    @Parameters(index = "0", description = "The model: an AsyncAPI 3 file with x-castle extensions.")
    Path model;

    @Option(names = "--profile", description = "Organization profile (YAML). Default: level 1, no limits.")
    Path profile;

    @Option(names = "--catalog", description = "Catalog snapshot (JSON). Default: empty.")
    Path catalog;

    @Option(names = "--format", defaultValue = "text",
            description = "text, json or markdown (for a merge request comment). Default: ${DEFAULT-VALUE}.")
    String format;

    @Option(names = "--out", description = "Also write the verdict JSON to this file.")
    Path out;

    @Option(names = "--registry-url", description = {
            "Schema registry (Confluent-compatible API root) for schema-compatible. Default: the profile's registry.url.",
            "Credentials, if any, come from CASTLE_REGISTRY_USER and CASTLE_REGISTRY_PASSWORD."})
    String registryUrl;

    @Option(names = "--base", description = {
            "The model before the change, such as the merge request's base version. With it,",
            "the check sees topics the change removes and partition counts it changes.",
            "A missing file means a new model."})
    Path base;

    @Option(names = "--readers", split = ",", description = {
            "Other services' models (files or directories), to find who reads a removed or repartitioned topic.",
            "The model being checked is skipped."})
    List<Path> readers;

    @Option(names = "--offline", description = "Don't call the schema registry; schema-compatible is not checked.")
    boolean offline;

    @Spec
    CommandSpec spec;

    @Override
    public Integer call() {
        PrintWriter w = spec.commandLine().getOut();
        Verdict verdict;
        try {
            Profile p = Inputs.profile(profile);
            String url = registryUrl != null ? registryUrl : p.registryUrl();
            SchemaRegistry registry = offline || url == null ? null
                    : new HttpSchemaRegistry(url, System.getenv("CASTLE_REGISTRY_USER"), System.getenv("CASTLE_REGISTRY_PASSWORD"));
            Path dir = model.toAbsolutePath().getParent();
            verdict = new Castle().check(model.toString(), Inputs.read(model), p, Inputs.catalog(catalog),
                    new CheckSources(dir, registry, baseModel(), readerModels(),
                            profile == null ? null : Inputs.defaultPartitions(Inputs.read(profile)),
                            profile != null && Inputs.registersSchemas(Inputs.read(profile))));
        } catch (ModelParseException e) {
            spec.commandLine().getErr().printf("%s:%d:%d: not valid YAML: %s%n", model, e.range().startLine(),
                    e.range().startColumn(), e.getMessage());
            return CastleCli.EXIT_FAIL;
        }
        String json = Inputs.json(verdict);
        if (out != null) {
            Inputs.write(out, json + System.lineSeparator());
        }
        if ("json".equals(format)) {
            w.println(json);
        } else if ("markdown".equals(format)) {
            printMarkdown(w, verdict);
        } else {
            printText(w, verdict);
        }
        w.flush();
        return switch (verdict.verdict()) {
            case PASS -> CastleCli.EXIT_PASS;
            case FAIL -> CastleCli.EXIT_FAIL;
            case NEEDS_APPROVAL -> CastleCli.EXIT_NEEDS_APPROVAL;
        };
    }

    private void printMarkdown(PrintWriter w, Verdict v) {
        w.printf("### Castle check: %s at level %d%n%n", v.verdict(), v.level());
        w.printf("Level reasons: %s%n%n", String.join("; ", v.levelReasons()));
        w.printf("Model `%s`, hash `%s`%n%n", model, v.modelHash());
        w.printf("Rules: profile `%s`, catalog `%s`%n%n", v.profileHash(), v.catalogHash());
        for (String n : v.notices()) {
            w.printf("> **Notice:** %s%n%n", md(n));
        }
        w.println("| Control | Intent | Level | Result |");
        w.println("|---|---|---|---|");
        for (Verdict.ControlResult c : v.controls()) {
            w.printf("| `%s` | %s | %d | %s |%n", c.id(), c.intent(), c.level(), c.status());
        }
        boolean any = v.controls().stream().anyMatch(c -> !c.findings().isEmpty());
        if (any) {
            w.printf("%n**Findings**%n%n");
            for (Verdict.ControlResult c : v.controls()) {
                for (Finding f : c.findings()) {
                    w.printf("- `%s` line %d, column %d: %s%n", c.id(), f.range().startLine(),
                            f.range().startColumn(), md(f.message()));
                }
            }
        }
        if (!v.requiredApprovals().isEmpty()) {
            w.printf("%n**Required approvals**%n%n");
            for (Verdict.RequiredApproval a : v.requiredApprovals()) {
                w.printf("- [ ] **%s** (`%s`): %s%n", a.team(), a.control(), md(a.reason()));
            }
        }
    }

    private static String md(String s) {
        return s.replace("|", "\\|");
    }

    private void printText(PrintWriter w, Verdict v) {
        w.printf("%s  level %d  (%s)%n", v.verdict(), v.level(), String.join("; ", v.levelReasons()));
        w.printf("model %s%n", v.modelHash());
        w.printf("profile %s  catalog %s%n", v.profileHash(), v.catalogHash());
        v.notices().forEach(n -> w.printf("! %s%n", n));
        for (Verdict.ControlResult c : v.controls()) {
            String mark = switch (c.status()) {
                case PASS -> "+";
                case FAIL -> "x";
                case NEEDS_APPROVAL -> "o";
                case NOT_APPLICABLE -> "-";
                case AT_APPROVAL -> "~";
            };
            w.printf("%s %-24s %-22s %s%n", mark, c.id(), c.intent(), c.status());
            for (Finding f : c.findings()) {
                w.printf("    %s:%d:%d: %s%n", model, f.range().startLine(), f.range().startColumn(), f.message());
            }
        }
        if (!v.requiredApprovals().isEmpty()) {
            w.println("Required approvals:");
            for (Verdict.RequiredApproval a : v.requiredApprovals()) {
                w.printf("  o %s (%s): %s%n", a.team(), a.control(), a.reason());
            }
        }
    }

    private CastleModel baseModel() {
        if (base == null || !Files.isRegularFile(base)) {
            return null;
        }
        return AsyncApiReader.read(YamlLoader.load(Inputs.read(base))).model();
    }

    /** Every reader model but the one being checked; an unreadable one is named on stderr, not skipped silently. */
    private List<CastleModel> readerModels() {
        if (readers == null || readers.isEmpty()) {
            return List.of();
        }
        List<CastleModel> out = new ArrayList<>();
        for (Path file : TopologyCommand.files(readers)) {
            try {
                if (Files.exists(model) && Files.isSameFile(file, model)) {
                    continue;
                }
                out.add(AsyncApiReader.read(YamlLoader.load(Inputs.read(file))).model());
            } catch (java.io.IOException | RuntimeException e) {
                spec.commandLine().getErr().println("castle: warning: cannot read reader model " + file + ": "
                        + e.getMessage() + "; its reads are not counted by readers-approve-removal or readers-approve-partitions");
            }
        }
        return out;
    }
}
