package io.github.gennady73.castle.generate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.model.AsyncApiReader;
import io.github.gennady73.castle.model.ModelDocument;
import io.github.gennady73.castle.model.YamlLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.snakeyaml.engine.v2.api.Load;
import org.snakeyaml.engine.v2.api.LoadSettings;

class RegistryGeneratorTest {

    private static final Path EX = Path.of("..", "examples", "orders-warehouse");
    private static final RegistryGenerator GEN = new RegistryGenerator();
    private static final ObjectMapper JSON = new ObjectMapper();

    private static GenerationInput input(String modelText, Map<String, Object> settings) throws Exception {
        ModelDocument doc = YamlLoader.load(modelText);
        return new GenerationInput(AsyncApiReader.read(doc).model(), doc,
                Catalog.fromJson(Files.readString(EX.resolve("catalog.json"))), settings, EX);
    }

    private static Map<String, Object> exampleSettings() throws Exception {
        return Generators.settings(Files.readString(EX.resolve("profile.yaml")), "registry");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> load(String yaml) {
        return (Map<String, Object>) new Load(LoadSettings.builder().build()).loadFromString(yaml);
    }

    /** The committed files under examples/orders-warehouse/generated/registry are the golden output. */
    @Test
    void matchesTheGoldenFiles() throws Exception {
        for (String service : List.of("orders-service", "warehouse-service")) {
            String model = Files.readString(EX.resolve(service + ".asyncapi.yaml"));
            for (Generator.GeneratedFile f : GEN.generate(input(model, exampleSettings()))) {
                Path golden = EX.resolve("generated/registry").resolve(f.path());
                assertTrue(Files.exists(golden), "missing golden file " + golden);
                assertEquals(Files.readString(golden), f.content(), f.path());
            }
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void registersTheAvroFileUnderTheTopicValueSubject() throws Exception {
        List<Generator.GeneratedFile> files = GEN.generate(input(
                Files.readString(EX.resolve("orders-service.asyncapi.yaml")), exampleSettings()));
        Map<String, Object> cm = load(files.get(0).content());
        Map<String, String> data = (Map<String, String>) cm.get("data");
        assertEquals(List.of("orders.order-created.v1-value.json"), List.copyOf(data.keySet()));
        JsonNode body = JSON.readTree(data.get("orders.order-created.v1-value.json"));
        assertEquals("AVRO", body.get("schemaType").asText());
        assertEquals("OrderCreated", JSON.readTree(body.get("schema").asText()).get("name").asText());

        Map<String, Object> job = load(files.get(1).content());
        Map<String, Object> meta = (Map<String, Object>) job.get("metadata");
        assertTrue(((String) meta.get("name")).startsWith("castle-register-orders-service-"), meta.toString());
        assertEquals("Sync", ((Map<String, Object>) meta.get("annotations")).get("argocd.argoproj.io/hook"));
        assertTrue(files.get(1).content().contains("http://schema-registry.kafka.svc:8080/apis/ccompat/v7"));
    }

    @Test
    void inlinePayloadIsRegisteredAsJsonAndConsumedTopicsAreSkipped() throws Exception {
        List<Generator.GeneratedFile> files = GEN.generate(input(
                Files.readString(EX.resolve("warehouse-service.asyncapi.yaml")), exampleSettings()));
        String cm = files.get(0).content();
        assertTrue(cm.contains("warehouse.stock-reserved.v1-value.json"), cm);
        assertFalse(cm.contains("orders.order-created.v1"), "Warehouse only reads that topic");
        assertTrue(cm.contains("\\\"schemaType\\\":\\\"JSON\\\"") || cm.contains("\"schemaType\":\"JSON\""), cm);
    }

    @Test
    void aChangedSchemaGetsANewJobName() throws Exception {
        String model = Files.readString(EX.resolve("warehouse-service.asyncapi.yaml"));
        String a = GEN.generate(input(model, exampleSettings())).get(1).content();
        String b = GEN.generate(input(model.replace("reservedAt: { type: string, format: date-time }",
                "reservedAt: { type: string }"), exampleSettings())).get(1).content();
        assertFalse(a.lines().filter(l -> l.contains("name: castle-register")).findFirst()
                .equals(b.lines().filter(l -> l.contains("name: castle-register")).findFirst()));
    }

    @Test
    void authSecretAndNoHook() throws Exception {
        Map<String, Object> settings = Map.of("url", "https://reg.example/", "authSecret", "reg-creds", "argocdHook", false);
        String job = GEN.generate(input(Files.readString(EX.resolve("orders-service.asyncapi.yaml")), settings)).get(1).content();
        assertTrue(job.contains("name: reg-creds"), job);
        assertTrue(job.contains("value: https://reg.example\n"), job);
        assertFalse(job.contains("argocd.argoproj.io"), job);
    }

    @Test
    void urlIsRequired() {
        assertThrows(IllegalArgumentException.class, () -> GEN.generate(input(
                Files.readString(EX.resolve("orders-service.asyncapi.yaml")), Map.of())));
    }

    @Test
    void oneSchemaPerSubject() throws Exception {
        String model = Files.readString(EX.resolve("warehouse-service.asyncapi.yaml")).replace(
                "      stockReserved:\n        payload:",
                "      other:\n        payload: { type: string }\n      stockReserved:\n        payload:");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> GEN.generate(input(model, exampleSettings())));
        assertTrue(e.getMessage().contains("holds one schema"), e.getMessage());
    }

    @Test
    void aRefusalFailsTheJobWithoutRetries() throws Exception {
        String job = GEN.generate(input(Files.readString(EX.resolve("orders-service.asyncapi.yaml")), exampleSettings()))
                .get(1).content();
        assertTrue(job.contains("action: FailJob"), job);
        assertTrue(job.contains("containerName: register"), job);
        assertFalse(job.contains("runAsNonRoot"), "OpenShift assigns the user unless runAsUser is set");
    }

    @Test
    void runAsUserSetsANonRootUser() throws Exception {
        Map<String, Object> settings = Map.of("url", "https://reg.example", "runAsUser", 65532);
        String job = GEN.generate(input(Files.readString(EX.resolve("orders-service.asyncapi.yaml")), settings)).get(1).content();
        assertTrue(job.contains("runAsNonRoot: true"), job);
        assertTrue(job.contains("runAsUser: 65532"), job);
        assertThrows(IllegalArgumentException.class, () -> GEN.generate(input(
                Files.readString(EX.resolve("orders-service.asyncapi.yaml")), Map.of("url", "https://r", "runAsUser", 0))));
    }
}
