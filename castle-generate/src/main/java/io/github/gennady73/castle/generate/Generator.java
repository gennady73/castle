package io.github.gennady73.castle.generate;

import java.util.List;

/**
 * Turns a checked model into platform resources (ADR 0010). A generator writes files only: it
 * never reads or changes a cluster. Targets are chosen by name: {@code strimzi} and
 * {@code registry} (ADR 0012).
 */
public interface Generator {

    /** The target name used on the command line, such as {@code strimzi}. */
    String target();

    /** The files to write, with paths relative to the output directory, in a stable order. */
    List<GeneratedFile> generate(GenerationInput input);

    /** One output file. */
    record GeneratedFile(String path, String content) {
    }
}
