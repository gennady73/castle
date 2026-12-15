package io.github.gennady73.castle.trial.harness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.gennady73.castle.trial.Measurements;
import io.github.gennady73.castle.trial.TrialPlan;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.apache.kafka.common.KafkaException;
import org.apache.kafka.common.errors.GroupAuthorizationException;
import org.apache.kafka.common.errors.SaslAuthenticationException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HarnessTest {

    private static final TrialPlan.NegativeTest WRITE = new TrialPlan.NegativeTest("n", "d", "p",
            TrialPlan.Action.WRITE, "t", null);

    @Test
    void refusalsAreDeniedAndEverythingElseIsAnError() {
        assertEquals(Measurements.Observed.DENIED,
                TrialRunner.classify(WRITE, new TopicAuthorizationException("no")).observed());
        assertEquals(Measurements.Observed.DENIED,
                TrialRunner.classify(WRITE, new KafkaException("wrapped", new GroupAuthorizationException("no"))).observed());
        assertEquals(Measurements.Observed.DENIED,
                TrialRunner.classify(WRITE, new SaslAuthenticationException("bad password")).observed());
        Measurements.NegativeResult timeout = TrialRunner.classify(WRITE, new TimeoutException("slow"));
        assertEquals(Measurements.Observed.ERROR, timeout.observed());
        assertTrue(timeout.detail().contains("slow"));
    }

    @Test
    void percentilesUseNearestRank() {
        Percentiles p = new Percentiles();
        assertEquals(-1, p.millis(99));
        for (int i = 1; i <= 2000; i++) {
            p.add(i * 1000L); // 1 ms .. 2000 ms
        }
        assertEquals(1000, p.millis(50));
        assertEquals(1980, p.millis(99));
    }

    @Test
    void credentialsFromPropertiesScramSecretOrTlsSecret(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("a.properties"), "sasl.jaas.config=x\n");
        Files.createDirectories(dir.resolve("b"));
        Files.writeString(dir.resolve("b").resolve("sasl.jaas.config"), "org.apache.kafka...ScramLoginModule required;\n");
        Files.createDirectories(dir.resolve("c"));
        Files.writeString(dir.resolve("c").resolve("user.p12"), "p12");
        Files.writeString(dir.resolve("c").resolve("user.password"), "secret\n");
        ClientConfigs cfg = new ClientConfigs(Map.of("bootstrap.servers", "k:9093"), dir);

        assertEquals("x", cfg.forPrincipal("a").orElseThrow().get("sasl.jaas.config"));
        Map<String, Object> b = cfg.forPrincipal("b").orElseThrow();
        assertEquals("SCRAM-SHA-512", b.get("sasl.mechanism"));
        assertEquals("k:9093", b.get("bootstrap.servers"));
        Map<String, Object> c = cfg.forPrincipal("c").orElseThrow();
        assertEquals("secret", c.get("ssl.keystore.password"));
        assertEquals("SSL", c.get("security.protocol"));
        assertTrue(cfg.forPrincipal("nobody").isEmpty());
    }
}
