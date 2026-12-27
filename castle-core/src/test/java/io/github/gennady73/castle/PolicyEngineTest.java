package io.github.gennady73.castle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.policy.Profile;
import io.github.gennady73.castle.policy.Verdict;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class PolicyEngineTest {

    private final Castle castle = new Castle();
    private final Profile profile = Fixtures.profile();
    private final Catalog catalog = Fixtures.catalog();

    private Verdict check(String model) {
        return castle.check("model.yaml", model, profile, catalog);
    }

    private static Optional<Verdict.ControlResult> control(Verdict v, String id) {
        return v.controls().stream().filter(c -> c.id().equals(id)).findFirst();
    }

    @Test
    void crossTeamReadInProdNeedsTheDataOwner() {
        Verdict v = check(Fixtures.warehouse());
        assertEquals(Verdict.Outcome.NEEDS_APPROVAL, v.verdict());
        assertEquals(3, v.level());
        assertEquals(1, v.requiredApprovals().size());
        Verdict.RequiredApproval a = v.requiredApprovals().get(0);
        assertEquals("team-orders", a.team());
        assertEquals("owner-approves-access", a.control());
        assertTrue(v.levelReasons().stream().anyMatch(r -> r.contains("environment=prod")));
    }

    @Test
    void ownTopicInProdPassesWithoutApprovals() {
        Verdict v = check(Fixtures.orders());
        assertEquals(Verdict.Outcome.PASS, v.verdict());
        assertEquals(Verdict.Status.NOT_APPLICABLE, control(v, "owner-approves-access").orElseThrow().status());
    }

    @Test
    void devEnvironmentStaysAtLevelOneAndSkipsHumanControls() {
        Verdict v = check(Fixtures.warehouse().replace("x-castle-environment: prod", "x-castle-environment: dev"));
        assertEquals(1, v.level());
        assertEquals(Verdict.Outcome.PASS, v.verdict());
        assertTrue(control(v, "owner-approves-access").isEmpty());
        assertTrue(control(v, "purpose-and-schema").isEmpty(), "purpose is a level 2 control");
    }

    @Test
    void missingOwnerFailsAtTheInfoSection() {
        Verdict v = check(Fixtures.warehouse().replace("  x-castle-owner: team-warehouse\n", ""));
        assertEquals(Verdict.Outcome.FAIL, v.verdict());
        Verdict.ControlResult owner = control(v, "owner-exists").orElseThrow();
        assertEquals(Verdict.Status.FAIL, owner.status());
        assertEquals(3, owner.findings().get(0).range().startLine());
    }

    @Test
    void unknownOwnerFails() {
        Verdict v = check(Fixtures.warehouse().replace("team-warehouse", "team-nobody"));
        assertEquals(Verdict.Status.FAIL, control(v, "owner-exists").orElseThrow().status());
    }

    @Test
    void partitionsOverTheLimitFailOnTheirLine() {
        String model = Fixtures.warehouse().replace("partitions: 6", "partitions: 48");
        Verdict v = check(model);
        Verdict.ControlResult cap = control(v, "capacity-limits").orElseThrow();
        assertEquals(Verdict.Status.FAIL, cap.status());
        int line = cap.findings().get(0).range().startLine();
        assertTrue(model.lines().toList().get(line - 1).contains("partitions: 48"));
    }

    @Test
    void capacityLimitsIgnoreOtherTeamsTopics() {
        // The warehouse model references orders' topic; its settings are not warehouse's to decide.
        String model = Fixtures.warehouse().replace("""
                    address: orders.order-created.v1
                """, """
                    address: orders.order-created.v1
                    x-castle-overrides:
                      partitions: 999
                """);
        assertEquals(Verdict.Status.PASS, control(check(model), "capacity-limits").orElseThrow().status());
    }

    @Test
    void newTopicOutsideTheOwnersPrefixFails() {
        Verdict v = check(Fixtures.warehouse().replace("warehouse.stock-reserved.v1", "stock-reserved"));
        assertEquals(Verdict.Status.FAIL, control(v, "topic-naming").orElseThrow().status());
    }

    @Test
    void missingPurposeFailsAtLevelTwo() {
        Verdict v = check(Fixtures.warehouse()
                .replace("    x-castle-purpose: One event per order whose stock was reserved.\n", ""));
        assertEquals(Verdict.Status.FAIL, control(v, "purpose-and-schema").orElseThrow().status());
    }

    @Test
    void sensitiveDataRaisesToLevelFourAndAddsSecurity() {
        Verdict v = check(Fixtures.warehouse().replace("x-castle-classification: internal",
                "x-castle-classification: sensitive"));
        assertEquals(4, v.level());
        assertTrue(v.requiredApprovals().stream().anyMatch(a -> a.team().equals("security-reviewers")));
        assertEquals(Verdict.Status.AT_APPROVAL, control(v, "not-self-approved").orElseThrow().status());
        assertEquals(Verdict.Status.PASS, control(v, "classification-declared").orElseThrow().status());
    }

    @Test
    void requestedLevelCanRaiseButNotLower() {
        String dev = Fixtures.warehouse().replace("x-castle-environment: prod", "x-castle-environment: dev");
        assertEquals(2, check(dev.replace("  x-castle-owner:", "  x-castle-level: 2\n  x-castle-owner:")).level());
        assertEquals(3, check(Fixtures.warehouse().replace("  x-castle-owner:", "  x-castle-level: 0\n  x-castle-owner:")).level());
    }

    @Test
    void shorthandRaiseRulesFromTheDesignDocsWork() {
        Profile p = Profile.fromYaml("""
                profile:
                  default: 1
                  raise_if: { env=prod: 3, classification=sensitive: 4 }
                """);
        assertEquals(2, p.raiseIf().size());
        assertEquals(3, castle.check("m", Fixtures.warehouse(), p, catalog).level());
    }

    @Test
    void invalidModelFailsModelValid() {
        Verdict v = check(Fixtures.warehouse().replace("asyncapi: 3.0.0", "asyncapi: 2.6.0"));
        assertEquals(Verdict.Outcome.FAIL, v.verdict());
        assertEquals(Verdict.Status.FAIL, control(v, "model-valid").orElseThrow().status());
    }

    @Test
    void verdictCarriesTheModelHash() {
        assertEquals(castle.hash(Fixtures.warehouse()), check(Fixtures.warehouse()).modelHash());
    }

    @Test
    void verdictCarriesTheCatalogHashAndNoNoticesNormally() {
        Verdict v = check(Fixtures.warehouse());
        assertEquals(catalog.contentHash(), v.catalogHash());
        assertTrue(v.notices().isEmpty());
    }

    @Test
    void verdictCarriesTheProfileHashWhichChangesWithTheRules() {
        Verdict v = check(Fixtures.warehouse());
        assertEquals(profile.contentHash(), v.profileHash());
        assertTrue(v.profileHash().startsWith("sha256:"));
        Profile weaker = Profile.fromYaml("default: 0\n");
        assertNotEquals(v.profileHash(), castle.check("model.yaml", Fixtures.warehouse(), weaker, catalog).profileHash());
        assertEquals(Profile.fromYaml("# a comment\ndefault: 0\n").contentHash(), weaker.contentHash());
    }

    @Test
    void breakGlassInTheCatalogShowsInEveryVerdict() {
        Catalog withBreakGlass = new Catalog(null, "prod", catalog.teams(), catalog.topics(), catalog.subjects(),
                List.of(), List.of(new Catalog.BreakGlass("INC-1", "forge outage", "platform-lead", "2026-12-12",
                        List.of("team:team-orders"))));
        Verdict v = castle.check("m", Fixtures.warehouse(), profile, withBreakGlass);
        assertEquals(1, v.notices().size());
        assertTrue(v.notices().get(0).contains("INC-1"));
    }

    /** The example catalog with orders.order-created.v1 given another owner, or none. */
    private Catalog catalogWithOrdersOwner(String owner) {
        List<Catalog.Topic> topics = catalog.topics().stream()
                .map(t -> t.name().equals("orders.order-created.v1")
                        ? new Catalog.Topic(t.name(), owner, t.partitions(), t.classification()) : t)
                .toList();
        return new Catalog(catalog.generatedAt(), catalog.environment(), catalog.teams(), topics,
                catalog.subjects(), catalog.warnings(), catalog.breakGlass());
    }

    @Test
    void readingAnExistingTopicWithoutOwnerSaysNobodyCanApprove() {
        Verdict v = castle.check("model.yaml", Fixtures.warehouse(), profile, catalogWithOrdersOwner(null));
        assertEquals(Verdict.Outcome.FAIL, v.verdict());
        Verdict.ControlResult owner = control(v, "owner-exists").orElseThrow();
        assertEquals(Verdict.Status.FAIL, owner.status());
        assertTrue(owner.findings().get(0).message().contains("exists but has no owner"), owner.findings().toString());
        // Reading it is not creating it: no prefix or purpose findings for that topic.
        assertTrue(v.allFindings().stream().noneMatch(f -> f.message().contains("does not follow the naming rule")),
                v.allFindings().toString());
        assertTrue(v.allFindings().stream().noneMatch(f -> f.message().contains("'orders.order-created.v1' has no x-castle-purpose")),
                v.allFindings().toString());
    }

    @Test
    void topicOwnedByATeamMissingFromTheCatalogIsReported() {
        Verdict v = castle.check("model.yaml", Fixtures.warehouse(), profile, catalogWithOrdersOwner("kaas-sbx-a"));
        Verdict.ControlResult owner = control(v, "owner-exists").orElseThrow();
        assertEquals(Verdict.Status.FAIL, owner.status());
        assertTrue(owner.findings().get(0).message().contains("owned by 'kaas-sbx-a', which is not a team in the catalog"),
                owner.findings().toString());
    }

    // ------------------------------------------------------------------ controls phase A

    private static final String STOCK_BINDING = """
                  kafka:
                    partitions: 6
            """;

    private static String withStockBinding(String binding) {
        return Fixtures.warehouse().replace(STOCK_BINDING, binding);
    }

    @Test
    void phaseAControlsPassOnTheExamples() {
        for (String model : List.of(Fixtures.warehouse(), Fixtures.orders())) {
            Verdict v = check(model);
            for (String id : List.of("replication-floor", "principal-declared", "group-naming", "least-privilege-acls")) {
                assertEquals(Verdict.Status.PASS, control(v, id).orElseThrow().status(), id + " " + v.allFindings());
            }
        }
    }

    @Test
    void replicasBelowTheFloorFail() {
        String model = withStockBinding("""
                  kafka:
                    partitions: 6
                    replicas: 2
            """);
        Verdict.ControlResult floor = control(check(model), "replication-floor").orElseThrow();
        assertEquals(Verdict.Status.FAIL, floor.status());
        assertTrue(floor.findings().get(0).message().contains("below the minimum of 3"), floor.findings().toString());
        int line = floor.findings().get(0).range().startLine();
        assertTrue(model.lines().toList().get(line - 1).contains("replicas: 2"));
    }

    @Test
    void minInsyncReplicasMustStayBelowReplicas() {
        String model = withStockBinding("""
                  kafka:
                    partitions: 6
                    replicas: 3
                    topicConfiguration:
                      min.insync.replicas: 3
            """);
        Verdict.ControlResult floor = control(check(model), "replication-floor").orElseThrow();
        assertEquals(Verdict.Status.FAIL, floor.status());
        assertTrue(floor.findings().get(0).message().contains("must be below replicas (3)"), floor.findings().toString());

        String ok = model.replace("min.insync.replicas: 3", "min.insync.replicas: 2");
        assertEquals(Verdict.Status.PASS, control(check(ok), "replication-floor").orElseThrow().status());
    }

    @Test
    void retentionBytesAndMessageSizeHaveLimits() {
        String model = withStockBinding("""
                  kafka:
                    partitions: 6
                    topicConfiguration:
                      retention.bytes: 214748364800
                      max.message.bytes: 10485760
            """);
        Verdict.ControlResult cap = control(check(model), "capacity-limits").orElseThrow();
        assertEquals(Verdict.Status.FAIL, cap.status());
        assertEquals(2, cap.findings().size(), cap.findings().toString());
        assertTrue(cap.findings().get(0).message().startsWith("retention.bytes"));
        assertTrue(cap.findings().get(1).message().startsWith("max.message.bytes"));
    }

    @Test
    void operationWithoutPrincipalFailsAtLevelOne() {
        String model = Fixtures.warehouse().replace("""
                    x-castle-rates:
                      messagesPerSecond: 150
                      avgMessageBytes: 256
                    x-castle-access:
                      principal: warehouse-service
                """, """
                    x-castle-rates:
                      messagesPerSecond: 150
                      avgMessageBytes: 256
                """);
        Verdict.ControlResult p = control(check(model), "principal-declared").orElseThrow();
        assertEquals(Verdict.Status.FAIL, p.status());
        assertTrue(p.findings().get(0).message().contains("'publishStockReserved'"), p.findings().toString());
    }

    @Test
    void consumerGroupMustBelongToItsPrincipal() {
        String model = Fixtures.warehouse().replace("      principal: warehouse-service\n  publishStockReserved:",
                "      principal: warehouse-service\n      group: billing-reader\n  publishStockReserved:");
        Verdict.ControlResult g = control(check(model), "group-naming").orElseThrow();
        assertEquals(Verdict.Status.FAIL, g.status());
        int line = g.findings().get(0).range().startLine();
        assertTrue(model.lines().toList().get(line - 1).contains("group: billing-reader"));

        String ok = model.replace("group: billing-reader", "group: warehouse-service.reservations");
        assertEquals(Verdict.Status.PASS, control(check(ok), "group-naming").orElseThrow().status());
    }

    @Test
    void wildcardGroupFailsLeastPrivilegeAtLevelThree() {
        String model = Fixtures.warehouse().replace("      principal: warehouse-service\n  publishStockReserved:",
                "      principal: warehouse-service\n      group: warehouse-service.*\n  publishStockReserved:");
        Verdict v = check(model);
        assertEquals(Verdict.Status.FAIL, control(v, "least-privilege-acls").orElseThrow().status());
        // A loose template such as '{principal}.*' would let it through; least privilege still catches it.
        Verdict loose = checkWith("  naming:\n    group: \"{principal}.*\"\n", model);
        assertEquals(Verdict.Status.PASS, control(loose, "group-naming").orElseThrow().status());
        assertEquals(Verdict.Status.FAIL, control(loose, "least-privilege-acls").orElseThrow().status());

        String dev = model.replace("x-castle-environment: prod", "x-castle-environment: dev");
        assertTrue(control(check(dev), "least-privilege-acls").isEmpty(), "least privilege is a level 3 control");
    }

    @Test
    void parameterizedAddressFailsLeastPrivilege() {
        String model = Fixtures.warehouse().replace("warehouse.stock-reserved.v1", "warehouse.stock-reserved.{region}");
        Verdict.ControlResult lp = control(check(model), "least-privilege-acls").orElseThrow();
        assertEquals(Verdict.Status.FAIL, lp.status());
        assertTrue(lp.findings().get(0).message().contains("one exact topic"), lp.findings().toString());
    }

    // ------------------------------------------------------------------ naming templates

    private Verdict checkWith(String naming, String model) {
        Profile p = Profile.fromYaml(Fixtures.read("profile.yaml") + naming);
        return castle.check("model.yaml", model, p, catalog);
    }

    private static String withGroup(String group) {
        return Fixtures.warehouse().replace("      principal: warehouse-service\n  publishStockReserved:",
                "      principal: warehouse-service\n      group: " + group + "\n  publishStockReserved:");
    }

    @Test
    void topicNamingTemplateFromTheProfile() {
        String naming = """
                  naming:
                    topic: "{prefix}{name}.v{version}"
                """;
        assertEquals(Verdict.Status.PASS, control(checkWith(naming, Fixtures.warehouse()), "topic-naming")
                .orElseThrow().status());
        Verdict v = checkWith(naming, Fixtures.warehouse().replace("warehouse.stock-reserved.v1",
                "warehouse.StockReserved"));
        Verdict.ControlResult t = control(v, "topic-naming").orElseThrow();
        assertEquals(Verdict.Status.FAIL, t.status());
        assertTrue(t.findings().get(0).message().contains("'{prefix}{name}.v{version}' (prefix: warehouse.)"),
                t.findings().toString());
    }

    @Test
    void groupNamingTemplateWithATeamOverride() {
        String naming = """
                  naming:
                    group: "{team}.{principal}.{name}"
                    teams:
                      team-orders:
                        group: "{principal}"
                """;
        assertEquals(Verdict.Status.PASS, control(checkWith(naming, withGroup("team-warehouse.warehouse-service.reservations")),
                "group-naming").orElseThrow().status());
        Verdict.ControlResult g = control(checkWith(naming, withGroup("warehouse-service")), "group-naming").orElseThrow();
        assertEquals(Verdict.Status.FAIL, g.status());
        assertTrue(g.findings().get(0).message().contains("principal: warehouse-service, team: team-warehouse"),
                g.findings().toString());
    }

    @Test
    void unknownPlaceholderFailsWhenTheProfileLoads() {
        IllegalArgumentException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> Profile.fromYaml(Fixtures.read("profile.yaml") + "  naming:\n    group: \"{principle}\"\n"));
        assertTrue(e.getMessage().contains("Unknown placeholder {principle}"), e.getMessage());
    }

    // ------------------------------------------------------------------ controls phase B

    @Test
    void peakWriteLoadWithinTheBudgetPasses() {
        Verdict v = check(Fixtures.orders());
        Verdict.ControlResult t = control(v, "throughput-budget").orElseThrow();
        assertEquals(Verdict.Status.PASS, t.status(), t.findings().toString());
        // 200 msg/s x 1024 B x 3
        assertTrue(t.evidence().contains("orders.order-created.v1: 614400 B/s"), t.evidence());
    }

    @Test
    void peakWriteLoadOverTheBudgetFailsAtTheRates() {
        String model = Fixtures.orders().replace("messagesPerSecond: 200", "messagesPerSecond: 2000");
        Verdict.ControlResult t = control(check(model), "throughput-budget").orElseThrow();
        assertEquals(Verdict.Status.FAIL, t.status());
        assertTrue(t.findings().get(0).message().contains("5.9 MiB/s, over the budget of 5 MiB/s"),
                t.findings().toString());
        int line = t.findings().get(0).range().startLine();
        assertTrue(model.lines().toList().get(line - 1).contains("x-castle-rates"));
    }

    @Test
    void missingRatesFailFromLevelThreeAndAreANoticeBelow() {
        String model = Fixtures.warehouse().replace("      avgMessageBytes: 256\n", "");
        Verdict prod = check(model);
        assertEquals(Verdict.Status.FAIL, control(prod, "throughput-budget").orElseThrow().status());

        Verdict dev = check(model.replace("x-castle-environment: prod", "x-castle-environment: dev"));
        assertEquals(1, dev.level());
        assertEquals(Verdict.Status.PASS, control(dev, "throughput-budget").orElseThrow().status());
        assertTrue(dev.notices().stream().anyMatch(n -> n.startsWith("throughput-budget not checked")
                && n.contains("avgMessageBytes")), dev.notices().toString());
    }

    /** A registry that gives one answer and records the subjects it was asked about. */
    private static final class FakeRegistry implements io.github.gennady73.castle.schema.SchemaRegistry {
        final Answer answer;
        final java.util.List<String> asked = new java.util.ArrayList<>();

        FakeRegistry(Answer answer) {
            this.answer = answer;
        }

        @Override
        public String describe() {
            return "fake";
        }

        @Override
        public Answer test(io.github.gennady73.castle.schema.Subjects.Subject subject) {
            asked.add(subject.name() + " " + subject.schemaType());
            return answer;
        }
    }

    private Verdict checkWithRegistry(String model, io.github.gennady73.castle.schema.SchemaRegistry registry) {
        return castle.check("model.yaml", model, profile, catalog,
                new io.github.gennady73.castle.policy.CheckSources(Fixtures.EXAMPLE, registry));
    }

    @Test
    void compatibleSchemaPassesAndOnlyOwnWrittenTopicsAreAsked() {
        FakeRegistry r = new FakeRegistry(io.github.gennady73.castle.schema.SchemaRegistry.Answer.of(
                io.github.gennady73.castle.schema.SchemaRegistry.Result.COMPATIBLE));
        Verdict v = checkWithRegistry(Fixtures.orders(), r);
        Verdict.ControlResult c = control(v, "schema-compatible").orElseThrow();
        assertEquals(Verdict.Status.PASS, c.status(), c.findings().toString());
        assertEquals(List.of("orders.order-created.v1-value AVRO"), r.asked);
        assertEquals("fake: orders.order-created.v1-value compatible", c.evidence());
        // Warehouse reads orders' topic and writes its own: only its own subject is asked about.
        FakeRegistry w = new FakeRegistry(io.github.gennady73.castle.schema.SchemaRegistry.Answer.of(
                io.github.gennady73.castle.schema.SchemaRegistry.Result.NEW_SUBJECT));
        assertEquals(Verdict.Status.PASS, control(checkWithRegistry(Fixtures.warehouse(), w), "schema-compatible")
                .orElseThrow().status());
        assertEquals(List.of("warehouse.stock-reserved.v1-value JSON"), w.asked);
    }

    @Test
    void incompatibleSchemaFailsAtTheMessageWithTheRegistrysReason() {
        FakeRegistry r = new FakeRegistry(io.github.gennady73.castle.schema.SchemaRegistry.Answer.of(
                io.github.gennady73.castle.schema.SchemaRegistry.Result.INCOMPATIBLE, "currency has no default"));
        Verdict v = checkWithRegistry(Fixtures.orders(), r);
        Verdict.ControlResult c = control(v, "schema-compatible").orElseThrow();
        assertEquals(Verdict.Status.FAIL, c.status());
        assertTrue(c.findings().get(0).message().endsWith("currency has no default"), c.findings().toString());
        assertEquals(Verdict.Outcome.FAIL, v.verdict());
    }

    @Test
    void unreachableRegistryFailsFromLevelThreeAndIsANoticeBelow() {
        FakeRegistry r = new FakeRegistry(io.github.gennady73.castle.schema.SchemaRegistry.Answer.of(
                io.github.gennady73.castle.schema.SchemaRegistry.Result.UNAVAILABLE, "HTTP 503"));
        assertEquals(Verdict.Status.FAIL, control(checkWithRegistry(Fixtures.orders(), r), "schema-compatible")
                .orElseThrow().status());
        String test = Fixtures.orders().replace("x-castle-environment: prod", "x-castle-environment: test")
                .replace("x-castle-level", "x-castle-level-unused");
        Verdict v = castle.check("model.yaml", test, Profile.fromYaml(Fixtures.read("profile.yaml")
                .replace("default: 1", "default: 2")), catalog,
                new io.github.gennady73.castle.policy.CheckSources(Fixtures.EXAMPLE, r));
        assertEquals(2, v.level());
        assertEquals(Verdict.Status.PASS, control(v, "schema-compatible").orElseThrow().status());
        assertTrue(v.notices().stream().anyMatch(n -> n.startsWith("schema-compatible not checked") && n.contains("HTTP 503")),
                v.notices().toString());
    }

    @Test
    void withoutARegistryTheControlIsNotApplicable() {
        Verdict v = check(Fixtures.orders());
        assertEquals(Verdict.Status.NOT_APPLICABLE, control(v, "schema-compatible").orElseThrow().status());
        assertTrue(v.notices().isEmpty(), "the example profile names no registry for checks");
        Verdict offline = castle.check("model.yaml", Fixtures.orders(), Profile.fromYaml(Fixtures.read("profile.yaml")
                + "  registry:\n    url: http://registry.example\n"), catalog);
        assertTrue(offline.notices().stream().anyMatch(n -> n.contains("without it (offline)")), offline.notices().toString());
    }

    private Verdict checkAtLevelOne(io.github.gennady73.castle.schema.SchemaRegistry registry) {
        String dev = Fixtures.orders().replace("x-castle-environment: prod", "x-castle-environment: test")
                .replace("x-castle-level", "x-castle-level-unused");
        return castle.check("model.yaml", dev, profile, catalog,
                new io.github.gennady73.castle.policy.CheckSources(Fixtures.EXAMPLE, registry));
    }

    @Test
    void incompatibleSchemaFailsEvenBelowTheControlsLevel() {
        Verdict v = checkAtLevelOne(new FakeRegistry(io.github.gennady73.castle.schema.SchemaRegistry.Answer.of(
                io.github.gennady73.castle.schema.SchemaRegistry.Result.INCOMPATIBLE, "currency has no default")));
        assertEquals(1, v.level());
        Verdict.ControlResult c = control(v, "schema-compatible").orElseThrow();
        assertEquals(Verdict.Status.FAIL, c.status());
        assertEquals(Verdict.Outcome.FAIL, v.verdict());
    }

    @Test
    void belowItsLevelTheSchemaCheckIsQuietWithoutARegistryAndANoticeWhenUnreachable() {
        Verdict none = checkAtLevelOne(null);
        assertEquals(1, none.level());
        assertTrue(control(none, "schema-compatible").isEmpty(), none.controls().toString());
        assertTrue(none.notices().isEmpty(), none.notices().toString());
        Verdict down = checkAtLevelOne(new FakeRegistry(io.github.gennady73.castle.schema.SchemaRegistry.Answer.of(
                io.github.gennady73.castle.schema.SchemaRegistry.Result.UNAVAILABLE, "HTTP 503")));
        assertEquals(Verdict.Outcome.PASS, down.verdict(), down.controls().toString());
        assertTrue(down.notices().stream().anyMatch(n -> n.contains("HTTP 503")), down.notices().toString());
    }

    // ------------------------------------------------------------------ limits by classification

    private static Profile withClassLimits(String byClassification) {
        String profile = Fixtures.read("profile.yaml");
        int at = profile.indexOf("    byClassification:");
        int end = profile.indexOf("  classifications:");
        return Profile.fromYaml(profile.substring(0, at) + "    byClassification:\n" + byClassification
                + profile.substring(end));
    }

    @Test
    void retentionOverTheClassificationsLimitFailsAndSaysWhichLimit() {
        Profile p = withClassLimits("      internal: { maxRetentionMs: 86400000 }\n");
        Verdict v = castle.check("model.yaml", Fixtures.orders(), p, catalog);
        Verdict.ControlResult c = control(v, "capacity-limits").orElseThrow();
        assertEquals(Verdict.Status.FAIL, c.status());
        assertTrue(c.findings().get(0).message().contains("over the limit of 86400000 for internal topics"),
                c.findings().toString());
        // A looser classification limit never loosens the general one.
        Profile loose = withClassLimits("      internal: { maxRetentionMs: 999999999999 }\n");
        assertEquals(Verdict.Status.PASS, control(castle.check("model.yaml", Fixtures.orders(), loose, catalog),
                "capacity-limits").orElseThrow().status());
        // Other classifications are not affected.
        Profile other = withClassLimits("      secret: { maxRetentionMs: 1 }\n");
        assertEquals(Verdict.Status.PASS, control(castle.check("model.yaml", Fixtures.orders(), other, catalog),
                "capacity-limits").orElseThrow().status());
    }

    @Test
    void classificationLimitsMustNameAKnownClassification() {
        IllegalArgumentException e = org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> withClassLimits("      top-secret: { maxRetentionMs: 1 }\n"));
        assertTrue(e.getMessage().contains("top-secret"), e.getMessage());
    }

    @Test
    void classificationIsRequiredFromLevelTwo() {
        String unclassified = Fixtures.orders().replace("    x-castle-classification: internal\n", "");
        Verdict prod = check(unclassified);
        assertTrue(prod.level() >= 2);
        assertEquals(Verdict.Status.FAIL, control(prod, "classification-declared").orElseThrow().status());
        Profile levelOne = Profile.fromYaml(Fixtures.read("profile.yaml").replace("level: 3", "level: 1"));
        Verdict dev = castle.check("model.yaml", unclassified.replace("x-castle-environment: prod", "x-castle-environment: dev")
                .replace("x-castle-level", "x-castle-level-unused"), levelOne, catalog);
        assertEquals(1, dev.level());
        assertTrue(control(dev, "classification-declared").isEmpty());
    }

    // ------------------------------------------------------------------ team budget and default rates

    private static Profile withLimits(String extraLimits, String extraProfile) {
        return Profile.fromYaml(Fixtures.read("profile.yaml").replace("  limits:\n", "  limits:\n" + extraLimits)
                + extraProfile);
    }

    private static Catalog withTopic(Catalog c, Catalog.Topic extra) {
        List<Catalog.Topic> topics = new java.util.ArrayList<>(c.topics());
        topics.add(extra);
        return new Catalog(null, c.environment(), c.teams(), topics, c.subjects(), c.warnings(), c.breakGlass());
    }

    @Test
    void teamBudgetCountsTheCatalogsTopicsAndThisModel() {
        // orders-service writes 614400 B/s; the team already owns another topic at 500000 B/s.
        Catalog cat = withTopic(catalog, new Catalog.Topic("orders.order-shipped.v1", "team-orders", 6, "internal", 500000L));
        Verdict within = castle.check("model.yaml", Fixtures.orders(),
                withLimits("    teamMaxBytesPerSecond: 2000000\n", ""), cat);
        Verdict.ControlResult ok = control(within, "team-throughput-budget").orElseThrow();
        assertEquals(Verdict.Status.PASS, ok.status(), ok.findings().toString());
        assertTrue(ok.evidence().contains("1114400 B/s over 2 topics (1 from the catalog)"), ok.evidence());

        Verdict over = castle.check("model.yaml", Fixtures.orders(),
                withLimits("    teamMaxBytesPerSecond: 2000000\n    teamBudgets: { team-orders: 1000000 }\n", ""), cat);
        Verdict.ControlResult c = control(over, "team-throughput-budget").orElseThrow();
        assertEquals(Verdict.Status.FAIL, c.status());
        assertTrue(c.findings().get(0).message().contains("Team team-orders's peak write load"), c.findings().toString());
    }

    @Test
    void withoutATeamBudgetTheControlIsNotApplicable() {
        assertEquals(Verdict.Status.NOT_APPLICABLE, control(check(Fixtures.orders()), "team-throughput-budget")
                .orElseThrow().status());
    }

    @Test
    void catalogTopicWithoutARateFailsTheTeamBudgetFromLevelThree() {
        Catalog cat = withTopic(catalog, new Catalog.Topic("orders.order-shipped.v1", "team-orders", 6, "internal"));
        Verdict prod = castle.check("model.yaml", Fixtures.orders(),
                withLimits("    teamMaxBytesPerSecond: 2000000\n", "  defaults:\n    rates: { messagesPerSecond: 10, avgMessageBytes: 1024 }\n"),
                cat);
        assertTrue(prod.level() >= 3);
        assertEquals(Verdict.Status.FAIL, control(prod, "team-throughput-budget").orElseThrow().status());
    }

    @Test
    void belowLevelThreeTheDefaultRateIsAssumedWithANotice() {
        String dev = Fixtures.orders().replace("x-castle-environment: prod", "x-castle-environment: dev")
                .replace("x-castle-level", "x-castle-level-unused")
                .replace("      messagesPerSecond: 200\n      avgMessageBytes: 1024\n      peakFactor: 3\n", "      note: unknown yet\n");
        Catalog cat = withTopic(catalog, new Catalog.Topic("orders.order-shipped.v1", "team-orders", 6, "internal"));
        Profile p = withLimits("    teamMaxBytesPerSecond: 15000\n",
                "  defaults:\n    rates: { messagesPerSecond: 10, avgMessageBytes: 1024 }\n");
        Verdict v = castle.check("model.yaml", dev, p, cat);
        assertTrue(v.level() < 3, "level " + v.level());
        // Two topics at the default 10240 B/s each: 20480 B/s, over the 15000 B/s budget.
        Verdict.ControlResult c = control(v, "team-throughput-budget").orElseThrow();
        assertEquals(Verdict.Status.FAIL, c.status(), c.toString());
        assertTrue(v.notices().stream().anyMatch(n -> n.startsWith("default rate assumed for operation")), v.notices().toString());
        assertTrue(v.notices().stream().anyMatch(n -> n.contains("orders.order-shipped.v1")), v.notices().toString());
    }

    @Test
    void defaultRatesNeedBothValues() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> withLimits("", "  defaults:\n    rates: { messagesPerSecond: 10 }\n"));
    }

    // ------------------------------------------------------------- readers-approve-removal

    private static io.github.gennady73.castle.model.CastleModel model(String text) {
        return io.github.gennady73.castle.model.AsyncApiReader.read(
                io.github.gennady73.castle.model.YamlLoader.load(text)).model();
    }

    /** Orders without its order-created topic: the channel is replaced by order-cancelled. */
    private static String ordersWithoutOrderCreated() {
        return Fixtures.orders().replace("orderCreated", "orderCancelled")
                .replace("orders.order-created.v1", "orders.order-cancelled.v1");
    }

    private Verdict checkRemoval(String model, Profile p, Catalog c, java.util.List<String> others) {
        return castle.check("model.yaml", model, p, c, new io.github.gennady73.castle.policy.CheckSources(null, null,
                model(Fixtures.orders()), others.stream().map(PolicyEngineTest::model).toList()));
    }

    @Test
    void removingATopicAnotherTeamReadsNeedsThatTeam() {
        Verdict v = checkRemoval(ordersWithoutOrderCreated(), profile, catalog, java.util.List.of(Fixtures.warehouse()));
        assertEquals(Verdict.Outcome.NEEDS_APPROVAL, v.verdict());
        Verdict.RequiredApproval a = v.requiredApprovals().stream()
                .filter(r -> r.control().equals("readers-approve-removal")).findFirst().orElseThrow();
        assertEquals("team-warehouse", a.team());
        assertTrue(a.reason().contains("orders.order-created.v1") && a.reason().contains("warehouse-service"), a.reason());
    }

    @Test
    void removalAppliesInDevToo() {
        String dev = ordersWithoutOrderCreated().replace("x-castle-environment: prod", "x-castle-environment: dev");
        Verdict v = checkRemoval(dev, profile, catalog, java.util.List.of(Fixtures.warehouse()));
        assertEquals(1, v.level());
        assertEquals(Verdict.Outcome.NEEDS_APPROVAL, v.verdict());
        assertEquals("team-warehouse", v.requiredApprovals().get(0).team());
    }

    @Test
    void removingATopicNobodyReadsOnlyLeavesANotice() {
        Verdict v = checkRemoval(ordersWithoutOrderCreated(), profile, catalog, java.util.List.of());
        assertEquals(Verdict.Status.NOT_APPLICABLE, control(v, "readers-approve-removal").orElseThrow().status());
        assertTrue(v.notices().stream().anyMatch(n -> n.contains("removes topic 'orders.order-created.v1'")), v.notices().toString());
    }

    @Test
    void keepingTheTopicNeedsNoRemovalApproval() {
        Verdict v = checkRemoval(Fixtures.orders(), profile, catalog, java.util.List.of(Fixtures.warehouse()));
        assertEquals(Verdict.Status.NOT_APPLICABLE, control(v, "readers-approve-removal").orElseThrow().status());
        assertEquals(Verdict.Outcome.PASS, v.verdict());
    }

    @Test
    void withoutABaseRemovalsAreNotChecked() {
        Verdict v = check(ordersWithoutOrderCreated());
        assertEquals(Verdict.Status.NOT_APPLICABLE, control(v, "readers-approve-removal").orElseThrow().status());
    }

    @Test
    void aReadingTeamWithoutMembersIsHandedToThePlatformRole() {
        Catalog empty = Catalog.fromJson(Fixtures.read("catalog.json")
                .replaceAll("\"wen\"\\s*,\\s*\"will\"", ""));
        Profile withPlatform = Profile.fromYaml(Fixtures.read("profile.yaml")
                .replace("    human:security: team:security-reviewers",
                        "    human:security: team:security-reviewers\n    human:platform: team:platform-team"));
        Verdict v = checkRemoval(ordersWithoutOrderCreated(), withPlatform, empty, java.util.List.of(Fixtures.warehouse()));
        Verdict.RequiredApproval a = v.requiredApprovals().stream()
                .filter(r -> r.control().equals("readers-approve-removal")).findFirst().orElseThrow();
        assertEquals("platform-team", a.team());
        assertTrue(a.reason().contains("can't approve"), a.reason());

        Verdict noRole = checkRemoval(ordersWithoutOrderCreated(), profile, empty, java.util.List.of(Fixtures.warehouse()));
        assertTrue(noRole.requiredApprovals().stream().anyMatch(r -> r.team().equals("human:platform")
                && r.reason().contains("nobody can approve yet")));
    }

    // ------------------------------------------------------------- partition changes

    private Verdict checkPartitions(String model, String base, Integer defaults, String... others) {
        return castle.check("model.yaml", model, profile, catalog,
                new io.github.gennady73.castle.policy.CheckSources(null, null, base == null ? null : model(base),
                        java.util.Arrays.stream(others).map(PolicyEngineTest::model).toList(), defaults, false));
    }

    private static String ordersWithPartitions(int n) {
        return Fixtures.orders().replace("partitions: 12", "partitions: " + n);
    }

    @Test
    void fewerPartitionsThanTheCatalogFailOnTheirLine() {
        Verdict v = check(ordersWithPartitions(6));
        assertEquals(Verdict.Outcome.FAIL, v.verdict());
        Verdict.ControlResult c = control(v, "partitions-not-reduced").orElseThrow();
        assertEquals(1, c.findings().size());
        assertTrue(c.findings().get(0).message().contains("has 12 partitions and the model asks for 6"),
                c.findings().toString());
        int line = Fixtures.orders().substring(0, Fixtures.orders().indexOf("partitions: 12")).split("\n", -1).length;
        assertEquals(line, c.findings().get(0).range().startLine());
    }

    @Test
    void fewerPartitionsFailInDevToo() {
        Verdict v = check(ordersWithPartitions(6).replace("x-castle-environment: prod", "x-castle-environment: dev"));
        assertEquals(1, v.level());
        assertEquals(Verdict.Status.FAIL, control(v, "partitions-not-reduced").orElseThrow().status());
    }

    @Test
    void theHigherOfCatalogAndBaseIsTheCurrentCount() {
        // The base was raised to 18 and merged; the catalog still says 12.
        Verdict v = checkPartitions(ordersWithPartitions(15), ordersWithPartitions(18), null);
        assertTrue(control(v, "partitions-not-reduced").orElseThrow().findings().get(0).message()
                .contains("has 18 partitions"));
        // An older base doesn't hide what the catalog knows.
        assertEquals(Verdict.Outcome.FAIL, checkPartitions(ordersWithPartitions(8), ordersWithPartitions(6), null).verdict());
    }

    @Test
    void droppingThePartitionCountIsComparedWithThePlatformDefault() {
        String unstated = Fixtures.orders().replace("        partitions: 12\n", "");
        assertEquals(Verdict.Outcome.FAIL, checkPartitions(unstated, Fixtures.orders(), 3).verdict());
        assertEquals(Verdict.Outcome.PASS, checkPartitions(unstated, Fixtures.orders(), 12).verdict());
        Verdict unknown = checkPartitions(unstated, Fixtures.orders(), null);
        assertEquals(Verdict.Outcome.PASS, unknown.verdict());
        assertEquals(1, unknown.notices().stream().filter(n -> n.contains("partitions-not-reduced not checked")).count(),
                unknown.notices().toString());
    }

    @Test
    void morePartitionsNeedTheReadingTeamInProd() {
        Verdict v = checkPartitions(ordersWithPartitions(20), Fixtures.orders(), null, Fixtures.warehouse());
        assertEquals(Verdict.Outcome.NEEDS_APPROVAL, v.verdict());
        assertEquals(1, v.requiredApprovals().size());
        Verdict.RequiredApproval a = v.requiredApprovals().get(0);
        assertEquals("readers-approve-partitions", a.control());
        assertEquals("team-warehouse", a.team());
        assertTrue(a.reason().contains("from 12 to 20") && a.reason().contains("warehouse-service"), a.reason());
        assertTrue(v.notices().stream().anyMatch(n -> n.contains("go from 12 to 20")), v.notices().toString());
    }

    @Test
    void morePartitionsInDevOnlyLeaveANotice() {
        Verdict v = checkPartitions(ordersWithPartitions(20).replace("x-castle-environment: prod",
                "x-castle-environment: dev"), null, null, Fixtures.warehouse());
        assertEquals(Verdict.Outcome.PASS, v.verdict());
        assertTrue(v.notices().stream().anyMatch(n -> n.contains("go from 12 to 20")), v.notices().toString());
    }

    @Test
    void unchangedNewAndForeignTopicsHaveNoPartitionChange() {
        Verdict same = checkPartitions(Fixtures.orders(), Fixtures.orders(), 3, Fixtures.warehouse());
        assertEquals(Verdict.Outcome.PASS, same.verdict());
        assertTrue(same.notices().isEmpty(), same.notices().toString());
        // Warehouse creates one topic and only reads the other, without stating its partitions.
        Verdict reader = checkPartitions(Fixtures.warehouse(), null, 3);
        assertEquals(Verdict.Status.PASS, control(reader, "partitions-not-reduced").orElseThrow().status());
        assertTrue(reader.notices().isEmpty(), reader.notices().toString());
    }

    // ------------------------------------------------------------- classification-not-lowered

    /** The example catalog with order-created classified as given. */
    private static Catalog ordersClassified(String classification) {
        String json = Fixtures.read("catalog.json");
        String changed = json.replace("\"classification\" : \"internal\"", "\"classification\" : \"" + classification + "\"");
        assertNotEquals(json, changed);
        return Catalog.fromJson(changed);
    }

    private static List<Verdict.RequiredApproval> lowered(Verdict v) {
        return v.requiredApprovals().stream().filter(r -> r.control().equals("classification-not-lowered")).toList();
    }

    @Test
    void writingWhatWasReadToALowerClassificationNeedsSecurity() {
        Verdict v = castle.check("model.yaml", Fixtures.warehouse(), profile, ordersClassified("secret"));
        assertEquals(5, v.level());
        assertEquals(1, lowered(v).size());
        Verdict.RequiredApproval a = lowered(v).get(0);
        assertEquals("security-reviewers", a.team());
        assertEquals("This service reads 'orders.order-created.v1' (secret) and writes 'warehouse.stock-reserved.v1' (internal)",
                a.reason());
    }

    @Test
    void aModelCannotPlayDownWhatItReads() {
        String model = Fixtures.warehouse().replace("    address: orders.order-created.v1\n",
                "    address: orders.order-created.v1\n    x-castle-classification: public\n");
        assertEquals(1, lowered(castle.check("model.yaml", model, profile, ordersClassified("sensitive"))).size());
    }

    @Test
    void sameOrHigherClassificationNeedsNoExtraApproval() {
        for (String target : List.of("sensitive", "secret")) {
            Verdict v = castle.check("model.yaml", Fixtures.warehouse().replace("x-castle-classification: internal",
                    "x-castle-classification: " + target), profile, ordersClassified("sensitive"));
            assertTrue(v.level() >= 4);
            assertTrue(lowered(v).isEmpty(), lowered(v).toString());
        }
    }

    @Test
    void loweringAnExistingTopicNeedsSecurity() {
        Verdict v = castle.check("model.yaml", Fixtures.orders(), profile, ordersClassified("sensitive"));
        assertEquals(1, lowered(v).size());
        assertEquals("Topic 'orders.order-created.v1' is lowered from sensitive to internal", lowered(v).get(0).reason());
    }

    @Test
    void writingToAnotherTeamsUnclassifiedTopicCountsAsTheLowest() {
        String json = Fixtures.read("catalog.json").replace("\"classification\" : \"internal\"",
                "\"classification\" : \"secret\"");
        Catalog c = Catalog.fromJson(json.replace("\"topics\" : [ {", "\"topics\" : [ { \"name\" : \"warehouse.stock-reserved.v1\","
                + " \"owner\" : \"team-orders\", \"partitions\" : 6 }, {"));
        Verdict v = castle.check("model.yaml", Fixtures.warehouse(), profile, c);
        assertEquals(1, lowered(v).size());
        assertTrue(lowered(v).get(0).reason().endsWith("(no classification)"), lowered(v).get(0).reason());
    }

    // ------------------------------------------------------------- message-key-declared

    private static final String KEY = "        bindings:\n          kafka:\n"
            + "            key: { type: string, description: The orderId. Events of one order stay in order. }\n";

    private static List<String> keyNotices(Verdict v) {
        return v.notices().stream().filter(n -> n.contains("bindings.kafka.key")).toList();
    }

    private static String without(String text, String part) {
        assertTrue(text.contains(part), part);
        return text.replace(part, "");
    }

    @Test
    void aMissingKeyOnSeveralPartitionsLeavesANotice() {
        assertTrue(keyNotices(check(Fixtures.orders())).isEmpty());
        Verdict v = check(without(Fixtures.orders(), KEY));
        assertEquals(Verdict.Outcome.PASS, v.verdict());
        assertEquals(1, keyNotices(v).size());
        assertTrue(keyNotices(v).get(0).contains("'orders.order-created.v1' has 12 partitions, and orderCreated declares"),
                keyNotices(v).toString());
    }

    @Test
    void onePartitionAnExplicitNullKeyAndTopicsOnlyReadNeedNoKey() {
        String one = without(Fixtures.warehouse(), KEY).replace("partitions: 6", "partitions: 1");
        assertTrue(keyNotices(check(one)).isEmpty(), "one partition keeps everything in order");
        assertTrue(keyNotices(check(Fixtures.orders().replace("key: { type: string", "key: { type: 'null'"))).isEmpty());
        // Warehouse reads order-created without a key in its own copy; the owner's model declares it.
        assertTrue(keyNotices(check(Fixtures.warehouse())).isEmpty());
    }

    @Test
    void aKeyMayComeFromAMessageOrTraitReference() {
        String noKey = without(Fixtures.orders(), KEY);
        String trait = noKey.replace("      orderCreated:\n        payload:",
                "      orderCreated:\n        traits: [ { $ref: '#/components/messageTraits/keyed' } ]\n        payload:")
                + "\ncomponents:\n  messageTraits:\n    keyed:\n      bindings: { kafka: { key: { type: string } } }\n";
        assertNotEquals(noKey, trait);
        assertTrue(keyNotices(check(trait)).isEmpty(), keyNotices(check(trait)).toString());
        String broken = trait.replace("messageTraits/keyed'", "messageTraits/nowhere'");
        assertEquals(1, keyNotices(check(broken)).size());
    }

    // ------------------------------------------------------------- schemas that can't be registered

    @Test
    void severalEventTypesOnOneTopicFailWithoutARegistryWhenSchemasAreRegistered() {
        String two = Fixtures.orders().replace("\noperations:",
                "\n      orderCancelled:\n        payload: { type: object }\noperations:");
        assertNotEquals(Fixtures.orders(), two);
        for (boolean registers : List.of(true, false)) {
            Verdict v = castle.check("model.yaml", two, profile, catalog,
                    new io.github.gennady73.castle.policy.CheckSources(Fixtures.EXAMPLE, null, null, List.of(), null, registers));
            Verdict.ControlResult c = control(v, "schema-compatible").orElseThrow();
            if (registers) {
                assertEquals(Verdict.Status.FAIL, c.status());
                assertTrue(c.findings().get(0).message().contains("Give each message type its own topic"));
            } else {
                assertEquals(Verdict.Status.NOT_APPLICABLE, c.status());
            }
        }
    }
}
