package io.github.gennady73.castle.diagram;

/** Levels of detail, from the editor-and-preview concept. Phase 1 renders simple and decisions. */
public enum View {
    /** Apps, topics, messages, owner, rates. */
    SIMPLE,
    /** Simple plus overrides and classification, the architect's view. */
    DECISIONS
}
