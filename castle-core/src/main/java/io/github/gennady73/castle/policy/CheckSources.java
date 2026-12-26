package io.github.gennady73.castle.policy;

import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.schema.SchemaRegistry;
import java.nio.file.Path;
import java.util.List;

/**
 * What the request check may read beyond the model, profile and catalog. Castle itself does no
 * I/O: the caller decides, and passes {@link #NONE} to keep the check a pure function.
 *
 * @param modelDir the model's directory, to read schema files the model references; or null
 * @param registry the schema registry for {@code schema-compatible}; or null to skip that check
 * @param base the model before the change (the merge request's base), so the check can see what
 *        the change removes; or null for a new model or when the caller has no base
 * @param otherModels the other services' models (for example every model in the repository), so
 *        {@code readers-approve-removal} and {@code readers-approve-partitions} can find who reads
 *        a changed topic; never null
 * @param defaultPartitions the partition count the platform gives a topic whose model states none;
 *        or null when the caller doesn't know it
 * @param registersSchemas whether the organization registers the model's schemas after the merge
 *        (profile {@code generators.registry}), so schemas that can't be registered are reported
 *        even when no registry is reachable
 */
public record CheckSources(Path modelDir, SchemaRegistry registry, CastleModel base, List<CastleModel> otherModels,
        Integer defaultPartitions, boolean registersSchemas) {

    public static final CheckSources NONE = new CheckSources(null, null);

    public CheckSources {
        otherModels = otherModels == null ? List.of() : List.copyOf(otherModels);
    }

    public CheckSources(Path modelDir, SchemaRegistry registry) {
        this(modelDir, registry, null, List.of(), null, false);
    }

    public CheckSources(Path modelDir, SchemaRegistry registry, CastleModel base, List<CastleModel> otherModels) {
        this(modelDir, registry, base, otherModels, null, false);
    }
}
