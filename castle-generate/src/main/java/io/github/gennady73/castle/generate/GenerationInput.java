package io.github.gennady73.castle.generate;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.model.ModelDocument;
import java.util.Map;

/**
 * What a generator gets: the parsed model, its raw document for fields the core model does not
 * carry, the catalog (to know which topics belong to other teams), and the target's settings
 * from the profile's {@code generators.<target>} section.
 */
public record GenerationInput(CastleModel model, ModelDocument document, Catalog catalog,
        Map<String, Object> settings) {
}
