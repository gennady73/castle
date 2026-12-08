package io.github.gennady73.castle.model;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * A parsed YAML or JSON document: a plain tree of maps, lists and scalars, plus the source range
 * of every node, keyed by JSON Pointer.
 */
public final class ModelDocument {

    private final Object root;
    private final Map<String, SourceRange> ranges;
    private final String text;

    ModelDocument(Object root, Map<String, SourceRange> ranges, String text) {
        this.root = root;
        this.ranges = Collections.unmodifiableMap(ranges);
        this.text = text;
    }

    public Object root() {
        return root;
    }

    public String text() {
        return text;
    }

    public Map<String, SourceRange> ranges() {
        return ranges;
    }

    /**
     * The range of the node at the pointer, or of its closest ancestor that has one. For objects
     * and lists the range of their key is returned, which is the line a person looks for.
     */
    public SourceRange rangeOf(String pointer) {
        String p = pointer;
        while (true) {
            Object node = at(p);
            SourceRange key = ranges.get(p + "#key");
            if (key != null && (node instanceof Map<?, ?> || node instanceof List<?>)) {
                return key;
            }
            SourceRange r = ranges.get(p);
            if (r != null) {
                return r;
            }
            if (p.isEmpty()) {
                return SourceRange.UNKNOWN;
            }
            int slash = p.lastIndexOf('/');
            p = slash <= 0 ? "" : p.substring(0, slash);
        }
    }

    /** Resolves a JSON Pointer such as {@code /channels/orderCreated/address}. */
    public Object at(String pointer) {
        if (pointer.isEmpty()) {
            return root;
        }
        Object node = root;
        for (String raw : pointer.substring(1).split("/", -1)) {
            String token = Pointers.unescape(raw);
            if (node instanceof Map<?, ?> map) {
                node = map.get(token);
            } else if (node instanceof List<?> list) {
                try {
                    node = list.get(Integer.parseInt(token));
                } catch (RuntimeException e) {
                    return null;
                }
            } else {
                return null;
            }
            if (node == null) {
                return null;
            }
        }
        return node;
    }
}
