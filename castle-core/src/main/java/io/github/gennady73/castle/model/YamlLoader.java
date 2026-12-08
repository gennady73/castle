package io.github.gennady73.castle.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.lowlevel.Compose;
import org.snakeyaml.engine.v2.exceptions.Mark;
import org.snakeyaml.engine.v2.exceptions.MarkedYamlEngineException;
import org.snakeyaml.engine.v2.nodes.MappingNode;
import org.snakeyaml.engine.v2.nodes.Node;
import org.snakeyaml.engine.v2.nodes.NodeTuple;
import org.snakeyaml.engine.v2.nodes.ScalarNode;
import org.snakeyaml.engine.v2.nodes.SequenceNode;
import org.snakeyaml.engine.v2.nodes.Tag;

/**
 * Loads YAML (and therefore JSON) into a {@link ModelDocument}, keeping the source range of every
 * node so that findings can point at exact lines.
 */
public final class YamlLoader {

    private YamlLoader() {
    }

    public static ModelDocument load(String text) {
        LoadSettings settings = LoadSettings.builder()
                .setUseMarks(true)
                .setAllowDuplicateKeys(false)
                .setMaxAliasesForCollections(10)
                .build();
        Optional<Node> node;
        try {
            node = new Compose(settings).composeString(text);
        } catch (MarkedYamlEngineException e) {
            int line = e.getProblemMark().map(m -> m.getLine() + 1).orElse(1);
            int column = e.getProblemMark().map(m -> m.getColumn() + 1).orElse(1);
            throw new ModelParseException(e.getProblem(), new SourceRange(line, column, line, column));
        } catch (RuntimeException e) {
            throw new ModelParseException(e.getMessage(), SourceRange.UNKNOWN);
        }
        Map<String, SourceRange> ranges = new LinkedHashMap<>();
        Object root = node.map(n -> convert(n, "", ranges)).orElse(null);
        return new ModelDocument(root, ranges, text);
    }

    private static Object convert(Node node, String pointer, Map<String, SourceRange> ranges) {
        ranges.put(pointer, rangeOf(node));
        if (node instanceof MappingNode mapping) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (NodeTuple tuple : mapping.getValue()) {
                String key = tuple.getKeyNode() instanceof ScalarNode k ? k.getValue() : String.valueOf(tuple.getKeyNode());
                String childPointer = Pointers.child(pointer, key);
                map.put(key, convert(tuple.getValueNode(), childPointer, ranges));
                ranges.put(childPointer + "#key", rangeOf(tuple.getKeyNode()));
            }
            return map;
        }
        if (node instanceof SequenceNode sequence) {
            List<Object> list = new ArrayList<>();
            int i = 0;
            for (Node item : sequence.getValue()) {
                list.add(convert(item, pointer + "/" + i, ranges));
                i++;
            }
            return list;
        }
        if (node instanceof ScalarNode scalar) {
            return scalarValue(scalar);
        }
        return null;
    }

    private static Object scalarValue(ScalarNode scalar) {
        String value = scalar.getValue();
        Tag tag = scalar.getTag();
        try {
            if (Tag.INT.equals(tag)) {
                return Long.parseLong(value.replace("_", ""));
            }
            if (Tag.FLOAT.equals(tag)) {
                return Double.parseDouble(value);
            }
        } catch (NumberFormatException e) {
            return value;
        }
        if (Tag.BOOL.equals(tag)) {
            return Boolean.parseBoolean(value.toLowerCase());
        }
        if (Tag.NULL.equals(tag)) {
            return null;
        }
        return value;
    }

    private static SourceRange rangeOf(Node node) {
        Optional<Mark> start = node.getStartMark();
        Optional<Mark> end = node.getEndMark();
        if (start.isEmpty()) {
            return SourceRange.UNKNOWN;
        }
        int sl = start.get().getLine() + 1;
        int sc = start.get().getColumn() + 1;
        int el = end.map(m -> m.getLine() + 1).orElse(sl);
        int ec = end.map(m -> m.getColumn() + 1).orElse(sc);
        return new SourceRange(sl, sc, el, ec);
    }
}
