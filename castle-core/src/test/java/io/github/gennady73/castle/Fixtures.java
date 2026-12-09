package io.github.gennady73.castle;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.policy.Profile;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Reads the Orders and Warehouse example, which doubles as the test fixture. */
public final class Fixtures {

    public static final Path EXAMPLE = Path.of("..", "examples", "orders-warehouse");

    private Fixtures() {
    }

    public static String read(String name) {
        try {
            return Files.readString(EXAMPLE.resolve(name));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static String warehouse() {
        return read("warehouse-service.asyncapi.yaml");
    }

    public static String orders() {
        return read("orders-service.asyncapi.yaml");
    }

    public static Profile profile() {
        return Profile.fromYaml(read("profile.yaml"));
    }

    public static Catalog catalog() {
        return Catalog.fromJson(read("catalog.json"));
    }
}
