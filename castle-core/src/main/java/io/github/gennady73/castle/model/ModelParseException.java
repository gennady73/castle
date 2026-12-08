package io.github.gennady73.castle.model;

/** The model text is not valid YAML. */
public final class ModelParseException extends RuntimeException {

    private final SourceRange range;

    public ModelParseException(String message, SourceRange range) {
        super(message);
        this.range = range;
    }

    public SourceRange range() {
        return range;
    }
}
