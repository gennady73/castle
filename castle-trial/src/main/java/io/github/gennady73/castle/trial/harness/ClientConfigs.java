package io.github.gennady73.castle.trial.harness;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;

/**
 * Kafka client settings per principal: the common settings (bootstrap, listener security, trust
 * store) plus the principal's own credentials.
 *
 * <p>Credentials are looked up in a directory, in this order:
 * <ol>
 *   <li>{@code <dir>/<principal>.properties}: client properties as they are</li>
 *   <li>{@code <dir>/<principal>/sasl.jaas.config}: a Strimzi SCRAM user Secret mounted as a folder</li>
 *   <li>{@code <dir>/<principal>/user.p12} and {@code user.password}: a Strimzi TLS user Secret</li>
 * </ol>
 */
public final class ClientConfigs {

    private final Map<String, Object> common;
    private final Path dir;

    public ClientConfigs(Map<String, Object> common, Path dir) {
        this.common = Map.copyOf(common);
        this.dir = dir;
    }

    public static Map<String, Object> load(Path properties) {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(properties, StandardCharsets.UTF_8)) {
            p.load(r);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        p.forEach((k, v) -> out.put(String.valueOf(k), String.valueOf(v).trim()));
        return out;
    }

    public Map<String, Object> common() {
        return common;
    }

    /** The settings for a principal, or empty when its credentials are not found. */
    public Optional<Map<String, Object>> forPrincipal(String principal) {
        Map<String, Object> out = new LinkedHashMap<>(common);
        if (dir == null) {
            return Optional.empty();
        }
        try {
            Path props = dir.resolve(principal + ".properties");
            if (Files.isRegularFile(props)) {
                out.putAll(load(props));
                return Optional.of(out);
            }
            Path jaas = dir.resolve(principal).resolve("sasl.jaas.config");
            if (Files.isRegularFile(jaas)) {
                out.put("sasl.jaas.config", Files.readString(jaas, StandardCharsets.UTF_8).trim());
                out.putIfAbsent("sasl.mechanism", "SCRAM-SHA-512");
                out.putIfAbsent("security.protocol", "SASL_SSL");
                return Optional.of(out);
            }
            Path p12 = dir.resolve(principal).resolve("user.p12");
            Path password = dir.resolve(principal).resolve("user.password");
            if (Files.isRegularFile(p12) && Files.isRegularFile(password)) {
                out.put("ssl.keystore.type", "PKCS12");
                out.put("ssl.keystore.location", p12.toAbsolutePath().toString());
                out.put("ssl.keystore.password", Files.readString(password, StandardCharsets.UTF_8).trim());
                out.putIfAbsent("security.protocol", "SSL");
                return Optional.of(out);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Optional.empty();
    }
}
