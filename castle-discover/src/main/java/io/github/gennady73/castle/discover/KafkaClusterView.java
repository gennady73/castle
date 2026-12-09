package io.github.gennady73.castle.discover;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.Config;
import org.apache.kafka.clients.admin.ConfigEntry;
import org.apache.kafka.clients.admin.ListTopicsOptions;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.common.acl.AclBinding;
import org.apache.kafka.common.acl.AclBindingFilter;
import org.apache.kafka.common.config.ConfigResource;
import org.apache.kafka.common.errors.SecurityDisabledException;

/** {@link ClusterView} over the Kafka Admin API. Read-only: it only lists and describes. */
public final class KafkaClusterView implements ClusterView, AutoCloseable {

    private static final long TIMEOUT_SECONDS = 30;

    private final Admin admin;
    private final List<String> warnings = new ArrayList<>();

    public KafkaClusterView(Properties adminConfig) {
        this.admin = Admin.create(adminConfig);
    }

    @Override
    public List<TopicInfo> topics() throws Exception {
        Collection<String> names = admin.listTopics(new ListTopicsOptions().listInternal(false))
                .names().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        Map<String, TopicDescription> descriptions = admin.describeTopics(names).allTopicNames()
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        List<ConfigResource> resources = names.stream()
                .map(n -> new ConfigResource(ConfigResource.Type.TOPIC, n)).toList();
        Map<ConfigResource, Config> configs = admin.describeConfigs(resources).all()
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        List<TopicInfo> out = new ArrayList<>();
        for (String name : new java.util.TreeSet<>(names)) {
            TopicDescription d = descriptions.get(name);
            int partitions = d.partitions().size();
            int replicas = d.partitions().isEmpty() ? 0 : d.partitions().get(0).replicas().size();
            Map<String, String> nonDefault = new TreeMap<>();
            Config c = configs.get(new ConfigResource(ConfigResource.Type.TOPIC, name));
            if (c != null) {
                for (ConfigEntry e : c.entries()) {
                    if (e.source() == ConfigEntry.ConfigSource.DYNAMIC_TOPIC_CONFIG && !e.isSensitive()) {
                        nonDefault.put(e.name(), e.value());
                    }
                }
            }
            out.add(new TopicInfo(name, partitions, replicas, nonDefault));
        }
        return out;
    }

    @Override
    public List<AclInfo> acls() throws Exception {
        Collection<AclBinding> bindings;
        try {
            bindings = admin.describeAcls(AclBindingFilter.ANY).values().get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof SecurityDisabledException) {
                warnings.add("The cluster has no authorizer, so there are no ACLs to read. "
                        + "Use --produces and --consumes to say which topics the service uses.");
                return List.of();
            }
            throw e;
        }
        return bindings.stream().map(b -> new AclInfo(
                b.entry().principal(),
                b.pattern().resourceType().name(),
                b.pattern().patternType().name(),
                b.pattern().name(),
                b.entry().operation().name(),
                b.entry().permissionType().name())).toList();
    }

    @Override
    public List<String> warnings() {
        return List.copyOf(warnings);
    }

    @Override
    public void close() {
        admin.close();
    }
}
