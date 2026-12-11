package io.github.gennady73.castle.catalog.build;

import io.github.gennady73.castle.recertify.Grant;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Reads the ACLs of Strimzi {@code KafkaUser} resources ({@code spec.authorization.acls}, simple
 * authorization) from GitOps folders, for access recertification. Git is what runs, so Git is
 * what owners confirm.
 */
public final class StrimziGrants {

    private StrimziGrants() {
    }

    public static List<Grant> read(List<Path> roots, String ownerLabel) throws IOException {
        String label = ownerLabel == null ? StrimziTopicSource.DEFAULT_OWNER_LABEL : ownerLabel;
        List<Grant> out = new ArrayList<>();
        for (Path root : roots) {
            if (!Files.exists(root)) {
                throw new IOException("GitOps folder " + root + " does not exist");
            }
            List<Path> files;
            try (Stream<Path> walk = Files.walk(root)) {
                files = walk.filter(Files::isRegularFile)
                        .filter(p -> p.toString().endsWith(".yaml") || p.toString().endsWith(".yml"))
                        .sorted()
                        .toList();
            }
            for (Path f : files) {
                out.addAll(parse(Files.readString(f, StandardCharsets.UTF_8), f.toString(), label));
            }
        }
        return out;
    }

    /** The {@code KafkaTopic} resources in the GitOps folders: name, owner label and annotations. */
    public static List<io.github.gennady73.castle.runtime.RuntimeScan.GitTopic> topics(List<Path> roots, String ownerLabel)
            throws IOException {
        String label = ownerLabel == null ? StrimziTopicSource.DEFAULT_OWNER_LABEL : ownerLabel;
        List<io.github.gennady73.castle.runtime.RuntimeScan.GitTopic> out = new ArrayList<>();
        for (Path root : roots) {
            if (!Files.exists(root)) {
                throw new IOException("GitOps folder " + root + " does not exist");
            }
            List<Path> files;
            try (Stream<Path> walk = Files.walk(root)) {
                files = walk.filter(Files::isRegularFile)
                        .filter(p -> p.toString().endsWith(".yaml") || p.toString().endsWith(".yml")).sorted().toList();
            }
            for (Path f : files) {
                List<Object> docs;
                try {
                    docs = Yaml.loadAll(Files.readString(f, StandardCharsets.UTF_8));
                } catch (RuntimeException e) {
                    continue;
                }
                for (Object doc : docs) {
                    Map<String, Object> m = Yaml.map(doc);
                    if (!"KafkaTopic".equals(m.get("kind"))) {
                        continue;
                    }
                    Map<String, Object> meta = Yaml.map(m.get("metadata"));
                    String name = Yaml.str(Yaml.map(m.get("spec")), "topicName");
                    if (name == null) {
                        name = Yaml.str(meta, "name");
                    }
                    Map<String, String> annotations = new java.util.TreeMap<>();
                    Yaml.map(meta.get("annotations")).forEach((k, v) -> annotations.put(k, String.valueOf(v)));
                    out.add(new io.github.gennady73.castle.runtime.RuntimeScan.GitTopic(name,
                            Yaml.str(Yaml.map(meta.get("labels")), label), annotations));
                }
            }
        }
        return out;
    }

    static List<Grant> parse(String text, String source, String ownerLabel) {
        List<Grant> out = new ArrayList<>();
        List<Object> docs;
        try {
            docs = Yaml.loadAll(text);
        } catch (RuntimeException e) {
            return out;
        }
        for (Object doc : docs) {
            Map<String, Object> m = Yaml.map(doc);
            if (!"KafkaUser".equals(m.get("kind"))) {
                continue;
            }
            Map<String, Object> meta = Yaml.map(m.get("metadata"));
            String principal = Yaml.str(meta, "name");
            String team = Yaml.str(Yaml.map(meta.get("labels")), ownerLabel);
            Map<String, Object> authz = Yaml.map(Yaml.map(m.get("spec")).get("authorization"));
            if (!(authz.get("acls") instanceof List<?> acls)) {
                continue;
            }
            for (Object a : acls) {
                Map<String, Object> acl = Yaml.map(a);
                Map<String, Object> r = Yaml.map(acl.get("resource"));
                List<String> ops = Yaml.strings(acl.get("operations"));
                if (ops.isEmpty() && acl.get("operation") != null) {
                    ops = List.of(String.valueOf(acl.get("operation")));
                }
                out.add(new Grant(principal, team, Yaml.str(r, "type"), Yaml.str(r, "name"),
                        Yaml.str(r, "patternType") == null ? "literal" : Yaml.str(r, "patternType"), ops, source));
            }
        }
        return out;
    }
}
