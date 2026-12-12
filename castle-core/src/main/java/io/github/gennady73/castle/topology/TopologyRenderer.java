package io.github.gennady73.castle.topology;

import io.github.gennady73.castle.diagram.View;

/**
 * Turns a {@link Topology} into text in one format (ADR 0015). Castle ships {@code mermaid} and
 * {@code json}. Another renderer implements this interface, lists its class in
 * {@code META-INF/services/io.github.gennady73.castle.topology.TopologyRenderer}, and is found
 * when its jar is on the class path next to Castle.
 *
 * <p>A renderer must be pure and deterministic: the same topology and options give the same
 * text, so a published view only changes when the topology does.
 */
public interface TopologyRenderer {

    /** The name used with {@code --format}, such as {@code mermaid}. */
    String format();

    /** The file extension for this format, without the dot, such as {@code mmd}. */
    String fileExtension();

    /** The rendered text. */
    String render(Topology topology, Options options);

    /**
     * Options every renderer understands. A renderer may ignore any of them.
     *
     * @param view how much detail to show on topics
     */
    record Options(View view) {
        public static final Options DEFAULT = new Options(View.SIMPLE);

        public Options {
            view = view == null ? View.SIMPLE : view;
        }
    }
}
