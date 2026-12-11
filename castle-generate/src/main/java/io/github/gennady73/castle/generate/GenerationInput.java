package io.github.gennady73.castle.generate;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.model.ModelDocument;
import io.github.gennady73.castle.policy.Profile;
import java.nio.file.Path;
import java.util.Map;

/**
 * What a generator gets: the parsed model, its raw document for fields the core model does not
 * carry, the catalog (to know which topics belong to other teams), the target's settings from
 * the profile's {@code generators.<target>} section, and the model file's directory, against
 * which relative schema references resolve (null when the model did not come from a file), and
 * the rates to assume for operations that declare none: the profile's {@code defaults.rates}
 * below level 3, null otherwise.
 */
public record GenerationInput(CastleModel model, ModelDocument document, Catalog catalog,
        Map<String, Object> settings, Path modelDir, Profile.Rates assumedRates) {

    public GenerationInput(CastleModel model, ModelDocument document, Catalog catalog, Map<String, Object> settings) {
        this(model, document, catalog, settings, null, null);
    }

    public GenerationInput(CastleModel model, ModelDocument document, Catalog catalog, Map<String, Object> settings,
            Path modelDir) {
        this(model, document, catalog, settings, modelDir, null);
    }
}
