package io.github.gennady73.castle.generate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.catalog.build.CatalogBuilder;
import io.github.gennady73.castle.catalog.build.StrimziTopicSource;
import io.github.gennady73.castle.model.AsyncApiReader;
import io.github.gennady73.castle.model.ModelDocument;
import io.github.gennady73.castle.model.YamlLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StrimziGeneratorTest {

    private static final Path EX = Path.of("..", "examples", "orders-warehouse");
    private static final StrimziGenerator GEN = new StrimziGenerator();

    private static GenerationInput input(String modelText, Catalog catalog, Map<String, Object> settings) {
        ModelDocument doc = YamlLoader.load(modelText);
        return new GenerationInput(AsyncApiReader.read(doc).model(), doc, catalog, settings);
    }

    private static Map<String, Object> exampleSettings() throws Exception {
        return Generators.settings(Files.readString(EX.resolve("profile.yaml")), "strimzi");
    }

    private static Catalog exampleCatalog() throws Exception {
        return Catalog.fromJson(Files.readString(EX.resolve("catalog.json")));
    }

    /** The committed files under examples/orders-warehouse/generated/strimzi are the golden output. */
    @Test
    void matchesTheGoldenFiles() throws Exception {
        for (String service : List.of("orders-service", "warehouse-service")) {
            String model = Files.readString(EX.resolve(service + ".asyncapi.yaml"));
            for (Generator.GeneratedFile f : GEN.generate(input(model, exampleCatalog(), exampleSettings()))) {
                Path golden = EX.resolve("generated/strimzi").resolve(f.path());
                assertTrue(Files.exists(golden), "missing golden file " + golden);
                assertEquals(Files.readString(golden), f.content(), f.path());
            }
        }
    }

    @Test
    void consumersGetAclsButNoTopic() throws Exception {
        String model = Files.readString(EX.resolve("warehouse-service.asyncapi.yaml"));
        List<Generator.GeneratedFile> files = GEN.generate(input(model, exampleCatalog(), exampleSettings()));
        assertEquals(List.of("topics/warehouse.stock-reserved.v1.yaml", "users/warehouse-service.yaml"),
                files.stream().map(Generator.GeneratedFile::path).toList());
        String user = files.get(1).content();
        assertTrue(user.contains("name: orders.order-created.v1"), user);
        assertTrue(user.contains("type: group"), user);
    }

    @Test
    void topicsOwnedByAnotherTeamAreNotGenerated() throws Exception {
        String model = Files.readString(EX.resolve("warehouse-service.asyncapi.yaml"))
                .replace("action: receive", "action: send");
        List<Generator.GeneratedFile> files = GEN.generate(input(model, exampleCatalog(), exampleSettings()));
        assertFalse(files.stream().anyMatch(f -> f.path().equals("topics/orders.order-created.v1.yaml")),
                "orders.order-created.v1 belongs to team-orders in the catalog");
    }

    @Test
    void generatedTopicsFeedTheCatalogBuild(@TempDir Path tmp) throws Exception {
        String model = Files.readString(EX.resolve("orders-service.asyncapi.yaml"));
        for (Generator.GeneratedFile f : GEN.generate(input(model, Catalog.EMPTY, exampleSettings()))) {
            Path p = tmp.resolve(f.path());
            Files.createDirectories(p.getParent());
            Files.writeString(p, f.content());
        }
        CatalogBuilder builder = new CatalogBuilder();
        new StrimziTopicSource(List.of(tmp), StrimziTopicSource.DEFAULT_OWNER_LABEL,
                StrimziTopicSource.DEFAULT_CLASSIFICATION_LABEL).contribute(builder);
        Catalog catalog = builder.build("2026-12-09T00:00:00Z", "prod");
        Catalog.Topic topic = catalog.topic("orders.order-created.v1").orElseThrow();
        assertEquals("team-orders", topic.owner());
        assertEquals("internal", topic.classification());
        assertEquals(12, topic.partitions());
        assertTrue(builder.warnings().isEmpty(), builder.warnings().toString());
    }

    @Test
    void settingsShapeTheOutput() throws Exception {
        String model = Files.readString(EX.resolve("orders-service.asyncapi.yaml"))
                .replace("orders.order-created.v1", "Orders_Created")
                .replace("        partitions: 12\n        replicas: 3\n", "")
                .replace("principal: orders-service", "principal: orders-service\n      group: orders-workers");
        Map<String, Object> settings = Map.of("cluster", "c1", "apiVersion", "kafka.strimzi.io/v1beta2",
                "authentication", "scram-sha-512", "defaults", Map.of("partitions", 3, "replicas", 2));
        List<Generator.GeneratedFile> files = GEN.generate(input(model, Catalog.EMPTY, settings));
        String topic = files.get(0).content();
        assertEquals("topics/orders-created.yaml", files.get(0).path());
        assertTrue(topic.contains("topicName: Orders_Created"), topic);
        assertTrue(topic.contains("apiVersion: kafka.strimzi.io/v1beta2"), topic);
        assertTrue(topic.contains("partitions: 3\n  replicas: 2"), topic);
        assertFalse(topic.contains("namespace:"), topic);
        assertTrue(files.get(1).content().contains("type: scram-sha-512"), files.get(1).content());
    }

    @Test
    void clusterIsRequired() throws Exception {
        String model = Files.readString(EX.resolve("orders-service.asyncapi.yaml"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> GEN.generate(input(model, Catalog.EMPTY, Map.of())));
        assertTrue(e.getMessage().contains("generators.strimzi.cluster"));
    }

    @Test
    void resourceNamesAreValidKubernetesNames() {
        assertEquals("orders.order-created.v1", StrimziGenerator.resourceName("orders.order-created.v1"));
        assertEquals("orders-created", StrimziGenerator.resourceName("Orders_Created"));
        assertEquals("cn-svc", StrimziGenerator.resourceName("CN=svc"));
    }

    private static Map<String, Object> withQuotas(Object quotas) throws Exception {
        Map<String, Object> s = new java.util.LinkedHashMap<>(exampleSettings());
        s.put("quotas", quotas);
        return s;
    }

    @Test
    void quotasComeFromTheDeclaredRatesWithHeadroom() throws Exception {
        // orders-service sends 200 msg/s x 1024 B x peakFactor 3 = 614400 B/s; x 1.5 = 921600.
        String model = Files.readString(EX.resolve("orders-service.asyncapi.yaml"));
        String user = GEN.generate(input(model, exampleCatalog(), withQuotas(true))).stream()
                .filter(f -> f.path().startsWith("users/")).findFirst().orElseThrow().content();
        assertTrue(user.contains("quotas:\n    producerByteRate: 921600"), user);
        assertFalse(user.contains("consumerByteRate"), user);
        String two = GEN.generate(input(model, exampleCatalog(), withQuotas(Map.of("headroom", 2)))).stream()
                .filter(f -> f.path().startsWith("users/")).findFirst().orElseThrow().content();
        assertTrue(two.contains("producerByteRate: 1228800"), two);
    }

    @Test
    void incompleteRatesGiveNoQuotaAndSayWhy() throws Exception {
        // warehouse-service's receive operation declares messagesPerSecond but no avgMessageBytes.
        String model = Files.readString(EX.resolve("warehouse-service.asyncapi.yaml"));
        String user = GEN.generate(input(model, exampleCatalog(), withQuotas(true))).stream()
                .filter(f -> f.path().startsWith("users/")).findFirst().orElseThrow().content();
        assertTrue(user.contains("producerByteRate"), user);
        assertFalse(user.contains("    consumerByteRate:"), user);
        assertTrue(user.contains("# No consumerByteRate: operation"), user);
        assertTrue(user.startsWith("# Generated by castle generate"), user);
    }

    @Test
    void quotasAreOffByDefaultAndPerEnvironment() throws Exception {
        String model = Files.readString(EX.resolve("orders-service.asyncapi.yaml")); // environment: prod
        String off = GEN.generate(input(model, exampleCatalog(), exampleSettings())).stream()
                .filter(f -> f.path().startsWith("users/")).findFirst().orElseThrow().content();
        assertFalse(off.contains("quotas"), off);
        String testOnly = GEN.generate(input(model, exampleCatalog(), withQuotas(Map.of("environments", List.of("test")))))
                .stream().filter(f -> f.path().startsWith("users/")).findFirst().orElseThrow().content();
        assertFalse(testOnly.contains("quotas"), testOnly);
        assertThrows(IllegalArgumentException.class,
                () -> GEN.generate(input(model, exampleCatalog(), withQuotas(Map.of("headroom", 0.5)))));
    }

    @Test
    void belowLevelThreeQuotasUseTheAssumedRate() throws Exception {
        String model = Files.readString(EX.resolve("warehouse-service.asyncapi.yaml"));
        ModelDocument doc = YamlLoader.load(model);
        GenerationInput in = new GenerationInput(AsyncApiReader.read(doc).model(), doc, exampleCatalog(), withQuotas(true),
                null, new io.github.gennady73.castle.policy.Profile.Rates(10, 1024, 1));
        String user = GEN.generate(in).stream().filter(f -> f.path().startsWith("users/")).findFirst().orElseThrow().content();
        assertTrue(user.contains("    consumerByteRate: 15360"), user); // 10 x 1024 x 1.5
        assertTrue(user.contains("# consumerByteRate: default rate assumed for operation"), user);
    }

    @Test
    void topicsCarryTheirDeclaredPeakForTheCatalog() throws Exception {
        String model = Files.readString(EX.resolve("orders-service.asyncapi.yaml"));
        String topic = GEN.generate(input(model, exampleCatalog(), exampleSettings())).get(0).content();
        assertTrue(topic.contains("castle.io/peak-bytes-per-second: '614400'"), topic);
    }

    @Test
    void expectedActivityBecomesAnAnnotation() throws Exception {
        String model = Files.readString(EX.resolve("orders-service.asyncapi.yaml"))
                .replace("    x-castle-classification: internal\n",
                        "    x-castle-classification: internal\n    x-castle-activity: { expectedEvery: P1Y }\n");
        String topic = GEN.generate(input(model, exampleCatalog(), exampleSettings())).get(0).content();
        assertTrue(topic.contains("castle.io/expected-every: P1Y"), topic);
    }
}
