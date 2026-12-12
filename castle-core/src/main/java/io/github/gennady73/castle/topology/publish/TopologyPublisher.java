package io.github.gennady73.castle.topology.publish;

import io.github.gennady73.castle.topology.Topology;
import java.util.Map;

/**
 * Puts a rendered topology somewhere people read it (ADR 0015, point 4): a merge request note, a
 * file, a Confluence page, a portal. Publishers do I/O, so they live outside {@code castle-core}.
 * An implementation lists its class in
 * {@code META-INF/services/io.github.gennady73.castle.topology.publish.TopologyPublisher} and is
 * found when its jar is on the class path.
 *
 * <p>The profile chooses publishers per scope ({@link PublishTarget}). A publisher reads secrets
 * from environment variables, never from the profile, and should leave the target untouched when
 * it already holds the same content.
 */
public interface TopologyPublisher {

    /** The name used as {@code to:} in the profile, such as {@code mr-note} or {@code confluence}. */
    String name();

    /**
     * Publishes one rendered view.
     *
     * @param settings the profile entry's own keys (everything except {@code to}, {@code scope},
     *        {@code format} and {@code view}), as strings
     */
    Result publish(Publication publication, Map<String, String> settings) throws Exception;

    /**
     * What to publish.
     *
     * @param scope {@link PublishTarget#CHANGE} or {@link PublishTarget#CATALOG}
     * @param format the renderer that produced {@code text}, such as {@code mermaid}
     * @param text the rendered view
     * @param title a short title, such as "Topology: warehouse-service" or "Kafka topology (prod)"
     * @param topology the topology itself, for a publisher that renders on its own
     */
    record Publication(String scope, String format, String text, String title, Topology topology) {
    }

    /**
     * What happened.
     *
     * @param location where the view now is (a URL or a path), or null
     * @param changed false when the target already held the same content
     * @param message a line for the job log
     */
    record Result(String location, boolean changed, String message) {
    }
}
