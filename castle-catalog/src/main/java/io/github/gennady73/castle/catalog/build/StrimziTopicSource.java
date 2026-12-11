package io.github.gennady73.castle.catalog.build;

import io.github.gennady73.castle.catalog.Catalog;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Reads Strimzi {@code KafkaTopic} resources from a GitOps folder. The owner and classification
 * come from labels, by default {@code castle.io/owner} and {@code castle.io/classification}.
 */
public final class StrimziTopicSource implements CatalogSource {

    public static final String DEFAULT_OWNER_LABEL = "castle.io/owner";
    public static final String DEFAULT_CLASSIFICATION_LABEL = "castle.io/classification";
    /** The peak write load the Strimzi generator declares (StrimziGenerator.PEAK_ANNOTATION). */
    public static final String PEAK_ANNOTATION = "castle.io/peak-bytes-per-second";

    private final List<Path> paths;
    private final String ownerLabel;
    private final String classificationLabel;

    public StrimziTopicSource(List<Path> paths, String ownerLabel, String classificationLabel) {
        this.paths = List.copyOf(paths);
        this.ownerLabel = ownerLabel == null ? DEFAULT_OWNER_LABEL : ownerLabel;
        this.classificationLabel = classificationLabel == null ? DEFAULT_CLASSIFICATION_LABEL : classificationLabel;
    }

    @Override
    public String name() {
        return "strimzi:" + paths;
    }

    @Override
    public void contribute(CatalogBuilder builder) throws IOException {
        for (Path root : paths) {
            if (!Files.exists(root)) {
                builder.warn("Topic folder " + root + " does not exist");
                continue;
            }
            List<Path> files;
            try (Stream<Path> walk = Files.walk(root)) {
                files = walk.filter(Files::isRegularFile)
                        .filter(p -> p.toString().endsWith(".yaml") || p.toString().endsWith(".yml"))
                        .sorted()
                        .toList();
            }
            for (Path file : files) {
                read(file, builder);
            }
        }
    }

    private void read(Path file, CatalogBuilder builder) throws IOException {
        readTopics(Files.readString(file, StandardCharsets.UTF_8), file.toString(), builder, ownerLabel,
                classificationLabel);
    }

    /** Adds the {@code KafkaTopic} resources in one YAML file; {@code file} only names it in warnings. */
    static void readTopics(String text, String file, CatalogBuilder builder, String ownerLabel,
            String classificationLabel) {
        List<Object> docs;
        try {
            docs = Yaml.loadAll(text);
        } catch (RuntimeException e) {
            builder.warn("Skipping " + file + ": not valid YAML (" + e.getMessage().lines().findFirst().orElse("") + ")");
            return;
        }
        for (Object doc : docs) {
            Map<String, Object> m = Yaml.map(doc);
            if (!"KafkaTopic".equals(m.get("kind"))) {
                continue;
            }
            Map<String, Object> meta = Yaml.map(m.get("metadata"));
            Map<String, Object> spec = Yaml.map(m.get("spec"));
            Map<String, Object> labels = Yaml.map(meta.get("labels"));
            String name = Yaml.str(spec, "topicName");
            if (name == null) {
                name = Yaml.str(meta, "name");
            }
            if (name == null) {
                builder.warn("Skipping a KafkaTopic without a name in " + file);
                continue;
            }
            String owner = Yaml.str(labels, ownerLabel);
            if (owner == null) {
                builder.warn("Topic '" + name + "' in " + file + " has no " + ownerLabel + " label");
            }
            Long peak = null;
            String annotated = Yaml.str(Yaml.map(meta.get("annotations")), PEAK_ANNOTATION);
            if (annotated != null) {
                try {
                    peak = Long.parseLong(annotated.trim());
                } catch (NumberFormatException e) {
                    builder.warn("Topic '" + name + "' in " + file + " has a " + PEAK_ANNOTATION
                            + " annotation that is not a whole number: " + annotated);
                }
            }
            builder.addTopic(new Catalog.Topic(name, owner, Yaml.integer(spec.get("partitions")),
                    Yaml.str(labels, classificationLabel), peak));
        }
    }
}
