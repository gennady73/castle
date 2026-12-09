package io.github.gennady73.castle.complete;

import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.model.Extensions;
import io.github.gennady73.castle.policy.Profile;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Value completion for Castle fields. Field names are completed by the JSON Schema in any
 * YAML-aware editor; this class completes the values that only the catalog and the profile know.
 *
 * <p>It works line by line on raw text, so it keeps working while the model is half written and
 * not valid YAML.
 */
public final class Completer {

    private static final Pattern KEY_LINE = Pattern.compile("^(\\s*)(-\\s+)?([\\w$.\\-]+)\\s*:\\s*(.*)$");

    private Completer() {
    }

    public static List<CompletionItem> complete(String text, int line, int column, Profile profile, Catalog catalog) {
        String[] lines = text.split("\\R", -1);
        if (line < 1 || line > lines.length) {
            return List.of();
        }
        String current = lines[line - 1];
        Matcher m = KEY_LINE.matcher(current);
        if (!m.matches()) {
            return List.of();
        }
        String key = m.group(3);
        int valueStart = current.indexOf(':', m.start(3)) + 1;
        if (column <= valueStart) {
            return List.of(); // cursor on the key: field names come from the JSON Schema
        }
        String typed = current.substring(Math.min(valueStart, current.length()), Math.min(column - 1, current.length()))
                .trim().replace("'", "").replace("\"", "").toLowerCase(Locale.ROOT);

        List<CompletionItem> items = new ArrayList<>();
        switch (key) {
            case Extensions.OWNER -> catalog.teams().forEach(t ->
                    items.add(new CompletionItem(t.id(), t.id(), t.name() == null ? "team" : t.name())));
            case Extensions.CLASSIFICATION -> profile.classifications().forEach(c -> items.add(new CompletionItem(c, c,
                    profile.securityReviewClassifications().contains(c) ? "needs security review at level 4+" : "classification")));
            case Extensions.ENVIRONMENT -> profile.environments().forEach(e -> items.add(new CompletionItem(e, e, "environment")));
            case "address" -> {
                String owner = findOwner(lines);
                catalog.team(owner == null ? "" : owner).ifPresent(t -> t.prefixes().forEach(p ->
                        items.add(new CompletionItem(p, p, "new topic under " + t.id()))));
                catalog.topics().forEach(tp -> items.add(new CompletionItem(tp.name(), tp.name(),
                        "existing topic, owner " + tp.owner())));
            }
            case "$ref" -> {
                if (isInsideOperationChannel(lines, line)) {
                    channelIds(lines).forEach(id -> items.add(new CompletionItem("#/channels/" + id,
                            "'#/channels/" + id + "'", "channel in this model")));
                } else {
                    catalog.subjects().forEach(s -> items.add(new CompletionItem(s, s, "registered schema subject")));
                }
            }
            case "action" -> {
                items.add(new CompletionItem("send", "send", "this service produces"));
                items.add(new CompletionItem("receive", "receive", "this service consumes"));
            }
            case Extensions.LEVEL -> {
                for (int i = profile.defaultLevel(); i <= 5; i++) {
                    items.add(new CompletionItem(String.valueOf(i), String.valueOf(i), "governance level"));
                }
            }
            default -> {
                return List.of();
            }
        }
        if (typed.isEmpty()) {
            return items;
        }
        return items.stream().filter(i -> i.label().toLowerCase(Locale.ROOT).startsWith(typed)
                || i.label().toLowerCase(Locale.ROOT).contains(typed)).toList();
    }

    private static String findOwner(String[] lines) {
        for (String l : lines) {
            Matcher m = KEY_LINE.matcher(l);
            if (m.matches() && m.group(3).equals(Extensions.OWNER)) {
                return m.group(4).replace("'", "").replace("\"", "").trim();
            }
        }
        return null;
    }

    private static boolean isInsideOperationChannel(String[] lines, int line) {
        int indent = indentOf(lines[line - 1]);
        for (int i = line - 2; i >= 0; i--) {
            String l = lines[i];
            if (l.isBlank()) {
                continue;
            }
            int ind = indentOf(l);
            if (ind < indent) {
                Matcher m = KEY_LINE.matcher(l);
                if (m.matches() && m.group(3).equals("channel")) {
                    return true;
                }
                indent = ind;
                if (ind == 0) {
                    return false;
                }
            }
        }
        return false;
    }

    private static List<String> channelIds(String[] lines) {
        List<String> ids = new ArrayList<>();
        boolean inChannels = false;
        int childIndent = -1;
        for (String l : lines) {
            if (l.isBlank() || l.trim().startsWith("#")) {
                continue;
            }
            int ind = indentOf(l);
            if (ind == 0) {
                inChannels = l.startsWith("channels:");
                childIndent = -1;
                continue;
            }
            if (inChannels) {
                if (childIndent < 0) {
                    childIndent = ind;
                }
                Matcher m = KEY_LINE.matcher(l);
                if (ind == childIndent && m.matches()) {
                    ids.add(m.group(3));
                }
            }
        }
        return ids;
    }

    private static int indentOf(String l) {
        int i = 0;
        while (i < l.length() && l.charAt(i) == ' ') {
            i++;
        }
        return i;
    }
}
