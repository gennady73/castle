package io.github.gennady73.castle.policy;

import io.github.gennady73.castle.schema.SchemaRegistry;
import java.nio.file.Path;

/**
 * What the request check may read beyond the model, profile and catalog. Castle itself does no
 * I/O: the caller decides, and passes {@link #NONE} to keep the check a pure function.
 *
 * @param modelDir the model's directory, to read schema files the model references; or null
 * @param registry the schema registry for {@code schema-compatible}; or null to skip that check
 */
public record CheckSources(Path modelDir, SchemaRegistry registry) {

    public static final CheckSources NONE = new CheckSources(null, null);
}
