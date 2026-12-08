package io.github.gennady73.castle.policy;

/** One row of the control catalogue. */
public record Control(String id, String intent, int level, String by, String when, String description) {

    public boolean isMachine() {
        return "machine".equals(by);
    }

    public boolean isHuman() {
        return by != null && by.startsWith("human:");
    }

    public boolean runsAtRequest() {
        return "request".equals(when);
    }

    public boolean runsAtApproval() {
        return "approval".equals(when);
    }
}
