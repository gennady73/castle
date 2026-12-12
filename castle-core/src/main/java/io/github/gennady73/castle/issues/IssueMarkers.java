package io.github.gennady73.castle.issues;

/**
 * Castle's markers are HTML comments such as {@code <!-- castle-recertify team=x -->} on the first
 * line of a body. GitLab hides them; trackers that drop HTML comments keep the inner text instead,
 * so a marker is matched by its inner text.
 */
public final class IssueMarkers {

    private IssueMarkers() {
    }

    /** The marker of a body: the inner text of its first line when that is an HTML comment, else the whole first line. */
    public static String of(String body) {
        return inner(body.lines().findFirst().orElse(""));
    }

    /** The text inside {@code <!-- ... -->}, or the line itself. */
    public static String inner(String line) {
        String t = line.strip();
        if (t.startsWith("<!--") && t.endsWith("-->")) {
            return t.substring(4, t.length() - 3).strip();
        }
        return t;
    }

    public static boolean contains(String description, String marker) {
        return description != null && !marker.isEmpty() && description.contains(marker);
    }
}
