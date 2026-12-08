package io.github.gennady73.castle.model;

/** One problem found in a model, with where it is. */
public record Finding(String message, String pointer, SourceRange range) {
}
