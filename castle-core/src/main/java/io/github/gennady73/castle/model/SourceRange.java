package io.github.gennady73.castle.model;

/**
 * A range in the model source text. Lines and columns are 1-based, so they can be shown to
 * people and mapped to editor markers directly.
 */
public record SourceRange(int startLine, int startColumn, int endLine, int endColumn) {

    public static final SourceRange UNKNOWN = new SourceRange(1, 1, 1, 1);

    public boolean contains(int line, int column) {
        if (line < startLine || line > endLine) {
            return false;
        }
        if (line == startLine && column < startColumn) {
            return false;
        }
        return line != endLine || column <= endColumn;
    }
}
