package io.github.gennady73.castle.cli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Keeps the reference documentation and the schemas honest: generated pages must match their
 * sources, every CASTLE_* variable must be documented, and the examples and the CLI's own JSON
 * output must validate against the schemas in {@code schema/}.
 */
class ReferenceDocsTest {

    private static final boolean UPDATE = Boolean.getBoolean("castle.docs.update");
    private static final Path EX = ReferenceDocs.ROOT.resolve("examples/orders-warehouse");
    private static final String HOW = "Run ./mvnw -pl castle-cli test -Dtest=ReferenceDocsTest -Dcastle.docs.update=true"
            + " and commit the result.";

    // ---------------------------------------------------------------- generated pages

    @Test
    void cliReferenceIsCurrent() {
        current("cli.md", ReferenceDocs.cliReference());
    }

    @Test
    void configReferenceIsCurrent() {
        current("config-files.md", ReferenceDocs.schemaReference("Configuration files",
                "The files a platform team keeps in the platform project (ADR 0014). Each has a JSON Schema in\n"
                        + "`schema/` for completion and validation in the editor; see [the reference index](README.md).",
                ReferenceDocs.CONFIG));
    }

    @Test
    void dataReferenceIsCurrent() {
        current("data-formats.md", ReferenceDocs.schemaReference("Data formats",
                "The JSON files Castle reads and writes between steps: the catalog snapshot, the verdict, the\n"
                        + "approvals in and out, and trial evidence. Castle ignores fields it does not know when reading.",
                ReferenceDocs.DATA));
    }

    @Test
    void githubInputsAreCurrent() {
        Path page = ReferenceDocs.REFERENCE.resolve("ci-variables.md");
        String text = ReferenceDocs.read(page);
        String start = "<!-- github-inputs:start -->\n";
        String end = "<!-- github-inputs:end -->";
        int s = text.indexOf(start);
        int e = text.indexOf(end);
        assertTrue(s >= 0 && e > s, "ci-variables.md needs the github-inputs markers");
        String updated = text.substring(0, s + start.length()) + ReferenceDocs.githubInputsTable() + text.substring(e);
        if (UPDATE) {
            ReferenceDocs.write(page, updated);
        } else {
            assertEquals(updated, text, "The GitHub inputs in docs/reference/ci-variables.md are out of date. " + HOW);
        }
    }

    private static void current(String name, String generated) {
        Path page = ReferenceDocs.REFERENCE.resolve(name);
        if (UPDATE) {
            ReferenceDocs.write(page, generated);
            return;
        }
        assertTrue(Files.exists(page), "docs/reference/" + name + " is missing. " + HOW);
        assertEquals(generated, ReferenceDocs.read(page), "docs/reference/" + name + " is out of date. " + HOW);
    }

    // ---------------------------------------------------------------- CASTLE_* variables

    @Test
    void everyCastleVariableIsDocumented() throws IOException {
        Set<String> used = new TreeSet<>();
        used.addAll(ReferenceDocs.castleVariables(
                ReferenceDocs.read(ReferenceDocs.ROOT.resolve("integrations/gitlab/castle.gitlab-ci.yml"))));
        used.addAll(ReferenceDocs.castleVariables(
                ReferenceDocs.read(ReferenceDocs.ROOT.resolve("integrations/github/action.yml"))));
        try (Stream<Path> files = Files.walk(ReferenceDocs.ROOT)) {
            files.filter(p -> p.toString().endsWith(".java"))
                    .filter(p -> p.toString().contains("src" + java.io.File.separator + "main"))
                    .forEach(p -> used.addAll(ReferenceDocs.castleVariables(ReferenceDocs.read(p))));
        }
        Set<String> documented = ReferenceDocs.castleVariables(
                ReferenceDocs.read(ReferenceDocs.REFERENCE.resolve("ci-variables.md")));

        Set<String> missing = new TreeSet<>(used);
        missing.removeAll(documented);
        assertTrue(missing.isEmpty(), "Add these to docs/reference/ci-variables.md: " + missing);

        Set<String> stale = new TreeSet<>(documented);
        stale.removeAll(used);
        assertTrue(stale.isEmpty(), "docs/reference/ci-variables.md names variables nothing uses: " + stale);
    }

    // ---------------------------------------------------------------- schemas

    private static JsonSchema schema(String file) {
        JsonNode node = ReferenceDocs.readJson(ReferenceDocs.SCHEMAS.resolve(file));
        return JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7).getSchema(node);
    }

    private static void valid(String schemaFile, JsonNode doc, String what) {
        Set<ValidationMessage> errors = schema(schemaFile).validate(doc);
        assertTrue(errors.isEmpty(), what + " does not match " + schemaFile + ": " + errors);
    }

    @Test
    void examplesMatchTheirSchemas() {
        valid("castle-profile.schema.json", ReferenceDocs.yamlAsJson(EX.resolve("profile.yaml")), "profile.yaml");
        valid("castle-teams.schema.json", ReferenceDocs.yamlAsJson(EX.resolve("platform/teams.yaml")), "teams.yaml");
        valid("castle-catalog-sources.schema.json",
                ReferenceDocs.yamlAsJson(EX.resolve("platform/catalog-sources.yaml")), "catalog-sources.yaml");
        valid("castle-break-glass.schema.json",
                ReferenceDocs.yamlAsJson(EX.resolve("platform/catalog-break-glass.example.yaml")), "break-glass example");
        valid("castle-catalog.schema.json", ReferenceDocs.readJson(EX.resolve("catalog.json")), "catalog.json");
        valid("castle-approvals.schema.json", ReferenceDocs.readJson(EX.resolve("approvals-owner.json")), "approvals-owner.json");
        valid("castle-approvals.schema.json", ReferenceDocs.readJson(EX.resolve("approvals-teammate-only.json")),
                "approvals-teammate-only.json");
        for (String model : new String[] {"orders-service.asyncapi.yaml", "warehouse-service.asyncapi.yaml",
                "warehouse-service.base.asyncapi.yaml"}) {
            valid("castle-model.schema.json", ReferenceDocs.yamlAsJson(EX.resolve(model)), model);
        }
    }

    @Test
    void theProfileSchemaAcceptsTheFlatFormAndCatchesTypos() {
        valid("castle-profile.schema.json", ReferenceDocs.yamlAsJson(write("default: 2\nraise_if: { env=prod: 3 }\n")),
                "flat profile with shorthand rules");
        Set<ValidationMessage> typo = schema("castle-profile.schema.json")
                .validate(ReferenceDocs.yamlAsJson(write("profile:\n  default: 1\n  raiseIf: []\n")));
        assertFalse(typo.isEmpty(), "raiseIf (instead of raise_if) must be reported");
        Set<ValidationMessage> level = schema("castle-profile.schema.json")
                .validate(ReferenceDocs.yamlAsJson(write("profile:\n  default: 7\n")));
        assertFalse(level.isEmpty(), "default: 7 must be reported");
    }

    @Test
    void cliOutputMatchesTheDataSchemas(@TempDir Path tmp) {
        Path verdict = tmp.resolve("verdict.json");
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        CastleCli.run(new PrintWriter(out, true), new PrintWriter(err, true), "check",
                EX.resolve("warehouse-service.asyncapi.yaml").toString(), "--profile", EX.resolve("profile.yaml").toString(),
                "--catalog", EX.resolve("catalog.json").toString(), "--out", verdict.toString());
        valid("castle-verdict.schema.json", ReferenceDocs.readJson(verdict), "castle check --out");

        for (String approvals : new String[] {"approvals-owner.json", "approvals-teammate-only.json"}) {
            StringWriter json = new StringWriter();
            CastleCli.run(new PrintWriter(json, true), new PrintWriter(err, true), "approvals", "--verdict",
                    verdict.toString(), "--approvals", EX.resolve(approvals).toString(), "--catalog",
                    EX.resolve("catalog.json").toString(), "--format", "json");
            try {
                valid("castle-approval-result.schema.json",
                        new com.fasterxml.jackson.databind.ObjectMapper().readTree(json.toString()),
                        "castle approvals --format json with " + approvals);
            } catch (IOException e) {
                throw new AssertionError("castle approvals did not print JSON: " + json, e);
            }
        }
    }

    /**
     * The data schemas describe Java records that Jackson writes as is. Their properties must be
     * exactly the record components, so adding a field to a record without the schema fails here.
     */
    @Test
    void dataSchemasMatchTheRecords() {
        same("castle-verdict.schema.json", "", io.github.gennady73.castle.policy.Verdict.class);
        same("castle-verdict.schema.json", "/properties/controls/items", io.github.gennady73.castle.policy.Verdict.ControlResult.class);
        same("castle-verdict.schema.json", "/properties/requiredApprovals/items",
                io.github.gennady73.castle.policy.Verdict.RequiredApproval.class);
        same("castle-verdict.schema.json", "/definitions/finding", io.github.gennady73.castle.model.Finding.class);
        same("castle-verdict.schema.json", "/definitions/range", io.github.gennady73.castle.model.SourceRange.class);
        same("castle-approval-result.schema.json", "", io.github.gennady73.castle.approval.ApprovalResult.class);
        same("castle-approval-result.schema.json", "/properties/items/items",
                io.github.gennady73.castle.approval.ApprovalResult.Item.class);
        same("castle-approvals.schema.json", "", io.github.gennady73.castle.approval.Approvals.class);
        same("castle-catalog.schema.json", "", io.github.gennady73.castle.catalog.Catalog.class);
        same("castle-catalog.schema.json", "/properties/teams/items", io.github.gennady73.castle.catalog.Catalog.Team.class);
        same("castle-catalog.schema.json", "/properties/topics/items", io.github.gennady73.castle.catalog.Catalog.Topic.class);
        same("castle-catalog.schema.json", "/properties/breakGlass/items",
                io.github.gennady73.castle.catalog.Catalog.BreakGlass.class);
        same("castle-evidence.schema.json", "", io.github.gennady73.castle.trial.Evidence.class);
        same("castle-evidence.schema.json", "/properties/checks/items", io.github.gennady73.castle.trial.Evidence.Check.class);
    }

    private static void same(String schemaFile, String pointer, Class<? extends Record> type) {
        JsonNode node = ReferenceDocs.readJson(ReferenceDocs.SCHEMAS.resolve(schemaFile)).at(pointer);
        Set<String> inSchema = new TreeSet<>();
        node.path("properties").fieldNames().forEachRemaining(inSchema::add);
        Set<String> inRecord = new TreeSet<>();
        for (var c : type.getRecordComponents()) {
            inRecord.add(c.getName());
        }
        assertEquals(inRecord, inSchema, schemaFile + pointer + " does not match " + type.getSimpleName());
    }

    private static Path write(String yaml) {
        try {
            Path p = Files.createTempFile("castle-profile", ".yaml");
            Files.writeString(p, yaml);
            p.toFile().deleteOnExit();
            return p;
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
