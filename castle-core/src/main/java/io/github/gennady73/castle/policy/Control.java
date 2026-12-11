package io.github.gennady73.castle.policy;

/**
 * One row of the control catalogue.
 *
 * @param early the control also runs below its level, wherever its inputs are available, because
 *        what it finds would fail the deployment at any level (for example an incompatible schema)
 */
public record Control(String id, String intent, int level, String by, String when, String description,
        boolean early) {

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
