package io.github.gennady73.castle.atlassian;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts the Markdown Castle writes into Atlassian Document Format for Jira, and ADF back into
 * plain text for searching. Only what Castle's reports use is supported: a marker comment,
 * headings, paragraphs, bullet lists, task lists ({@code - [ ]}), tables, fenced code, and inline
 * bold, code and links. Anything else is kept as plain text.
 */
public final class Adf {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern INLINE = Pattern.compile("\\*\\*(.+?)\\*\\*|`([^`]+)`|\\[([^\\]]+)\\]\\(([^)\\s]+)\\)");

    private Adf() {
    }

    /** @param tasks true to turn {@code - [ ]} lines into checkable action items, false for plain bullets */
    public static ObjectNode fromMarkdown(String markdown, boolean tasks) {
        ObjectNode doc = JSON.createObjectNode().put("type", "doc").put("version", 1);
        ArrayNode content = doc.putArray("content");
        List<String> lines = markdown.lines().toList();
        int i = 0;
        StringBuilder para = new StringBuilder();
        while (i < lines.size()) {
            String line = lines.get(i);
            String t = line.strip();
            if (t.isEmpty()) {
                flush(content, para);
                i++;
            } else if (t.startsWith("<!--") && t.endsWith("-->")) {
                // Jira drops HTML; keep the marker's text, small and grey-ish as code, so Castle can find it.
                flush(content, para);
                ObjectNode p = node(content, "paragraph");
                p.putArray("content").add(text(t.substring(4, t.length() - 3).strip(), "code"));
                i++;
            } else if (t.startsWith("```")) {
                flush(content, para);
                String lang = t.substring(3).strip();
                StringBuilder code = new StringBuilder();
                i++;
                while (i < lines.size() && !lines.get(i).strip().startsWith("```")) {
                    code.append(code.isEmpty() ? "" : "\n").append(lines.get(i));
                    i++;
                }
                i++;
                ObjectNode cb = node(content, "codeBlock");
                if (!lang.isEmpty()) {
                    cb.putObject("attrs").put("language", lang);
                }
                if (!code.isEmpty()) {
                    cb.putArray("content").add(JSON.createObjectNode().put("type", "text").put("text", code.toString()));
                }
            } else if (t.matches("#{1,6} .*")) {
                flush(content, para);
                int level = t.indexOf(' ');
                ObjectNode h = node(content, "heading");
                h.putObject("attrs").put("level", level);
                h.set("content", inline(t.substring(level + 1).strip()));
                i++;
            } else if (t.startsWith("|")) {
                flush(content, para);
                ArrayNode rows = JSON.createArrayNode();
                boolean header = true;
                while (i < lines.size() && lines.get(i).strip().startsWith("|")) {
                    String row = lines.get(i).strip();
                    i++;
                    if (row.matches("\\|[\\s|:-]+\\|?")) {
                        continue; // the |---|---| separator
                    }
                    ObjectNode tr = JSON.createObjectNode().put("type", "tableRow");
                    ArrayNode cells = tr.putArray("content");
                    for (String cell : cells(row)) {
                        ObjectNode c = JSON.createObjectNode().put("type", header ? "tableHeader" : "tableCell");
                        ObjectNode p = JSON.createObjectNode().put("type", "paragraph");
                        ArrayNode in = inline(cell.strip());
                        if (!in.isEmpty()) {
                            p.set("content", in);
                        }
                        c.putArray("content").add(p);
                        cells.add(c);
                    }
                    rows.add(tr);
                    header = false;
                }
                node(content, "table").set("content", rows);
            } else if (t.startsWith("- ") || t.startsWith("* ")) {
                flush(content, para);
                boolean taskList = tasks && isTask(t);
                ObjectNode list = node(content, taskList ? "taskList" : "bulletList");
                if (taskList) {
                    list.putObject("attrs").put("localId", UUID.randomUUID().toString());
                }
                ArrayNode items = list.putArray("content");
                while (i < lines.size()) {
                    String li = lines.get(i).strip();
                    if (!(li.startsWith("- ") || li.startsWith("* ")) || (taskList != (tasks && isTask(li)))) {
                        break;
                    }
                    String body = li.substring(2);
                    if (taskList) {
                        boolean done = body.startsWith("[x]") || body.startsWith("[X]");
                        ObjectNode item = JSON.createObjectNode().put("type", "taskItem");
                        item.putObject("attrs").put("localId", UUID.randomUUID().toString()).put("state", done ? "DONE" : "TODO");
                        item.set("content", inline(body.substring(3).strip()));
                        items.add(item);
                    } else {
                        if (isTask(li)) {
                            body = (body.startsWith("[ ]") ? "☐ " : "☑ ") + body.substring(3).strip();
                        }
                        ObjectNode item = JSON.createObjectNode().put("type", "listItem");
                        ObjectNode p = JSON.createObjectNode().put("type", "paragraph");
                        p.set("content", inline(body));
                        item.putArray("content").add(p);
                        items.add(item);
                    }
                    i++;
                }
            } else {
                para.append(para.isEmpty() ? "" : " ").append(t);
                i++;
            }
        }
        flush(content, para);
        return doc;
    }

    private static boolean isTask(String line) {
        String b = line.substring(2);
        return b.startsWith("[ ]") || b.startsWith("[x]") || b.startsWith("[X]");
    }

    private static List<String> cells(String row) {
        String r = row.startsWith("|") ? row.substring(1) : row;
        if (r.endsWith("|")) {
            r = r.substring(0, r.length() - 1);
        }
        return List.of(r.split("\\|", -1));
    }

    private static void flush(ArrayNode content, StringBuilder para) {
        if (!para.isEmpty()) {
            node(content, "paragraph").set("content", inline(para.toString()));
            para.setLength(0);
        }
    }

    private static ObjectNode node(ArrayNode content, String type) {
        ObjectNode n = JSON.createObjectNode().put("type", type);
        content.add(n);
        return n;
    }

    static ArrayNode inline(String s) {
        ArrayNode out = JSON.createArrayNode();
        Matcher m = INLINE.matcher(s);
        int at = 0;
        while (m.find()) {
            if (m.start() > at) {
                out.add(text(s.substring(at, m.start())));
            }
            if (m.group(1) != null) {
                out.add(text(m.group(1), "strong"));
            } else if (m.group(2) != null) {
                out.add(text(m.group(2), "code"));
            } else {
                ObjectNode link = text(m.group(3));
                link.putArray("marks").addObject().put("type", "link").putObject("attrs").put("href", m.group(4));
                out.add(link);
            }
            at = m.end();
        }
        if (at < s.length()) {
            out.add(text(s.substring(at)));
        }
        return out;
    }

    private static ObjectNode text(String s, String... marks) {
        ObjectNode n = JSON.createObjectNode().put("type", "text").put("text", s);
        if (marks.length > 0) {
            ArrayNode a = n.putArray("marks");
            for (String mark : marks) {
                a.addObject().put("type", mark);
            }
        }
        return n;
    }

    /** All text in an ADF document, blocks separated by new lines. Used to find markers. */
    public static String toText(JsonNode adf) {
        StringBuilder sb = new StringBuilder();
        collect(adf, sb);
        return sb.toString().strip();
    }

    private static void collect(JsonNode n, StringBuilder sb) {
        if (n == null || n.isNull() || n.isMissingNode()) {
            return;
        }
        if (n.isTextual()) {
            sb.append(n.asText());
            return;
        }
        if ("text".equals(n.path("type").asText())) {
            sb.append(n.path("text").asText());
            return;
        }
        for (JsonNode c : n.path("content")) {
            collect(c, sb);
        }
        String type = n.path("type").asText();
        if (!type.equals("doc") && !type.isEmpty() && !sb.isEmpty() && sb.charAt(sb.length() - 1) != '\n'
                && !type.equals("tableCell") && !type.equals("tableHeader")) {
            sb.append('\n');
        } else if (type.equals("tableCell") || type.equals("tableHeader")) {
            sb.append(" | ");
        }
    }
}
