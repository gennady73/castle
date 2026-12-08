package io.github.gennady73.castle.complete;

/** One completion offer: the text to insert and a short description. */
public record CompletionItem(String label, String insertText, String detail) {
}
