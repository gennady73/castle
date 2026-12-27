package io.github.gennady73.castle.policy;

import io.github.gennady73.castle.Castle;
import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.model.AsyncApiReader;
import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.model.Extensions;
import io.github.gennady73.castle.model.Finding;
import io.github.gennady73.castle.model.ModelDocument;
import io.github.gennady73.castle.model.Pointers;
import io.github.gennady73.castle.schema.SchemaRegistry;
import io.github.gennady73.castle.schema.Subjects;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The request check. A pure function of the model, the organization profile, the catalog
 * snapshot and the control catalogue:
 *
 * <pre>
 * level    = max(profile.default, requested level, every raise_if rule the model matches)
 * required = controls with level &lt;= level that run at request time
 * machine controls fail  -&gt; FAIL
 * human controls apply   -&gt; NEEDS_APPROVAL with the list of approvals
 * otherwise              -&gt; PASS
 * </pre>
 */
public final class PolicyEngine {

    private final ControlCatalogue catalogue;

    public PolicyEngine(ControlCatalogue catalogue) {
        this.catalogue = catalogue;
    }

    public PolicyEngine() {
        this(ControlCatalogue.builtIn());
    }

    public Verdict check(String modelName, ModelDocument doc, Profile profile, Catalog catalog) {
        return check(modelName, doc, profile, catalog, CheckSources.NONE);
    }

    public Verdict check(String modelName, ModelDocument doc, Profile profile, Catalog catalog, CheckSources sources) {
        AsyncApiReader.Result read = AsyncApiReader.read(doc);
        Context ctx = new Context(doc, read.model(), profile, catalog);
        ctx.sources = sources == null ? CheckSources.NONE : sources;

        List<String> reasons = new ArrayList<>();
        int level = computeLevel(ctx, reasons);
        ctx.level = level;

        List<Verdict.ControlResult> results = new ArrayList<>();
        List<Verdict.RequiredApproval> approvals = new ArrayList<>();
        for (Control control : catalogue.runningAt(level)) {
            if (control.id().equals("model-valid")) {
                results.add(result(control, read.findings(), null));
                continue;
            }
            if (control.id().equals(TRIAL_RUN) && !profile.trial().required()) {
                continue; // opt-in while phase 3 rolls out: the profile's trial.required turns it on
            }
            if (control.runsAtApproval()) {
                results.add(new Verdict.ControlResult(control.id(), control.intent(), control.level(), control.by(),
                        Verdict.Status.AT_APPROVAL, List.of(), null));
                continue;
            }
            if (!control.runsAtRequest()) {
                continue; // scheduled runtime controls are not part of the request check
            }
            if (control.isMachine()) {
                List<Finding> findings = new ArrayList<>();
                String evidence = runMachine(control, ctx, findings);
                if (SKIPPED.equals(evidence) && findings.isEmpty()) {
                    if (control.level() > level) {
                        continue; // an early control with nothing to check stays out of a lower level's verdict
                    }
                    results.add(new Verdict.ControlResult(control.id(), control.intent(), control.level(), control.by(),
                            Verdict.Status.NOT_APPLICABLE, List.of(), null));
                } else {
                    results.add(result(control, findings, SKIPPED.equals(evidence) ? null : evidence));
                }
            } else if (control.isHuman()) {
                List<Verdict.RequiredApproval> needed = humanRequirements(control, ctx);
                approvals.addAll(needed);
                results.add(new Verdict.ControlResult(control.id(), control.intent(), control.level(), control.by(),
                        needed.isEmpty() ? Verdict.Status.NOT_APPLICABLE : Verdict.Status.NEEDS_APPROVAL,
                        List.of(), null));
            }
        }

        boolean failed = results.stream().anyMatch(r -> r.status() == Verdict.Status.FAIL);
        Verdict.Outcome outcome = failed ? Verdict.Outcome.FAIL
                : approvals.isEmpty() ? Verdict.Outcome.PASS : Verdict.Outcome.NEEDS_APPROVAL;
        return new Verdict(Castle.VERSION, modelName, read.model().hash(), catalog.contentHash(),
                profile.contentHash(), outcome, level,
                List.copyOf(reasons), List.copyOf(results), List.copyOf(approvals), notices(catalog, ctx.notices));
    }

    private static List<String> notices(Catalog catalog, List<String> fromChecks) {
        List<String> out = new ArrayList<>(catalog.breakGlass().stream()
                .map(b -> "Catalog break-glass override '" + b.id() + "' is active until " + b.expires()
                        + " (approved by " + b.approvedBy() + "): " + b.reason())
                .toList());
        out.addAll(fromChecks);
        return List.copyOf(out);
    }

    /** The control that makes approvals wait for passing trial evidence. */
    public static final String TRIAL_RUN = "trial-run";

    /** Evidence value of a machine check that had nothing to check: the control is NOT_APPLICABLE. */
    private static final String SKIPPED = "\u0000not-applicable";

    /** From this level a check that lacks its data fails; below it, the gap is a notice. */
    static final int STRICT_FROM_LEVEL = 3;

    /** Data a check needs is missing: a finding from {@link #STRICT_FROM_LEVEL}, a notice below it. */
    private static void missing(Context ctx, List<Finding> out, String control, String message, String pointer) {
        if (ctx.level >= STRICT_FROM_LEVEL) {
            out.add(new Finding(message, pointer, ctx.doc.rangeOf(pointer)));
        } else {
            ctx.notices.add(control + " not checked: " + message);
        }
    }

    private static Verdict.ControlResult result(Control control, List<Finding> findings, String evidence) {
        return new Verdict.ControlResult(control.id(), control.intent(), control.level(), control.by(),
                findings.isEmpty() ? Verdict.Status.PASS : Verdict.Status.FAIL, List.copyOf(findings), evidence);
    }

    // ---------------------------------------------------------------------------------- level

    static int computeLevel(Context ctx, List<String> reasons) {
        int level = ctx.profile.defaultLevel();
        reasons.add("profile default: " + level);
        Integer requested = ctx.model.info().requestedLevel();
        if (requested != null && requested > level) {
            level = requested;
            reasons.add("requested in the model (x-castle-level): " + requested);
        }
        for (Profile.RaiseRule rule : ctx.profile.raiseIf()) {
            if (rule.level() > 0 && matches(rule, ctx)) {
                reasons.add("raised by " + rule.describe() + ": " + rule.level());
                level = Math.max(level, rule.level());
            }
        }
        return Math.min(level, 5);
    }

    private static boolean matches(Profile.RaiseRule rule, Context ctx) {
        for (Map.Entry<String, String> cond : rule.when().entrySet()) {
            boolean ok = switch (cond.getKey()) {
                case "environment", "env" -> cond.getValue().equals(ctx.model.info().environment());
                case "classification" -> ctx.classifications().contains(cond.getValue());
                case "owner" -> cond.getValue().equals(ctx.model.info().owner());
                default -> false;
            };
            if (!ok) {
                return false;
            }
        }
        return !rule.when().isEmpty();
    }

    // -------------------------------------------------------------------------- machine checks

    private static String runMachine(Control control, Context ctx, List<Finding> out) {
        switch (control.id()) {
            case "capacity-limits" -> capacityLimits(ctx, out);
            case "owner-exists" -> ownerExists(ctx, out);
            case "topic-naming" -> topicNaming(ctx, out);
            case "request-recorded" -> {
                return ctx.model.hash();
            }
            case "purpose-and-schema" -> purposeAndSchema(ctx, out);
            case "message-key-declared" -> messageKeyDeclared(ctx);
            case "classification-declared" -> classificationDeclared(ctx, out);
            case "replication-floor" -> replicationFloor(ctx, out);
            case "partitions-not-reduced" -> partitionsNotReduced(ctx, out);
            case "throughput-budget" -> {
                return throughputBudget(ctx, out);
            }
            case "team-throughput-budget" -> {
                return teamThroughputBudget(ctx, out);
            }
            case "schema-compatible" -> {
                return schemaCompatible(ctx, out);
            }
            case "principal-declared" -> principalDeclared(ctx, out);
            case "group-naming" -> groupNaming(ctx, out);
            case "least-privilege-acls" -> leastPrivilegeAcls(ctx, out);
            default -> out.add(new Finding("Castle has no implementation for machine control '" + control.id() + "'",
                    "", ctx.doc.rangeOf("")));
        }
        return null;
    }

    private static void capacityLimits(Context ctx, List<Finding> out) {
        for (CastleModel.Channel ch : ctx.ownedChannels()) {
            Profile.Limits limits = ctx.profile.limits().forClassification(ch.classification());
            limit(ctx, out, ch, "partitions", limits.maxPartitions(), "partitions");
            limit(ctx, out, ch, "retention.ms", limits.maxRetentionMs(), "retention.ms");
            limit(ctx, out, ch, "replicas", limits.maxReplicas(), "replicas");
            limit(ctx, out, ch, "retention.bytes", limits.maxRetentionBytes(), "retention.bytes");
            limit(ctx, out, ch, "max.message.bytes", limits.maxMessageBytes(), "max.message.bytes");
        }
    }

    /**
     * New topics keep enough copies: {@code replicas} is at least the profile's
     * {@code minReplicas}, and {@code min.insync.replicas} is below {@code replicas}, so writes
     * continue while one broker is down. Settings the model leaves out come from the
     * platform defaults and are not checked here.
     */
    private static void replicationFloor(Context ctx, List<Finding> out) {
        for (CastleModel.Channel ch : ctx.ownedChannels()) {
            Long min = ctx.profile.limits().forClassification(ch.classification()).minReplicas();
            Object replicas = ch.topicSettings().get("replicas");
            Object insync = ch.topicSettings().get("min.insync.replicas");
            Long r = asLong(replicas);
            if (replicas != null && r == null) {
                String at = ch.settingPointers().get("replicas");
                out.add(new Finding("replicas on '" + ch.address() + "' must be a number", at, ctx.doc.rangeOf(at)));
                continue;
            }
            if (min != null && r != null && r < min) {
                String at = ch.settingPointers().get("replicas");
                out.add(new Finding("replicas " + r + " on '" + ch.address() + "' is below the minimum of " + min,
                        at, ctx.doc.rangeOf(at)));
            }
            Long isr = asLong(insync);
            if (r != null && isr != null && isr >= r) {
                String at = ch.settingPointers().get("min.insync.replicas");
                out.add(new Finding("min.insync.replicas " + isr + " on '" + ch.address() + "' must be below replicas ("
                        + r + "), or writes stop whenever one broker is down", at, ctx.doc.rangeOf(at)));
            }
        }
    }

    /** A topic this model writes whose partition count differs from the current one. */
    private record PartitionChange(String topic, long from, long to, String pointer) {
        boolean reduced() {
            return to < from;
        }
    }

    /**
     * Partition counts the change gives existing topics, against the current count: the higher of
     * the catalog's figure and the base model's. The catalog can trail a merge, and a count never
     * goes down, so the higher one is the newer one. A model that states no count gets the
     * platform default; when that is unknown too, a notice says the count was not checked.
     */
    private static List<PartitionChange> partitionChanges(Context ctx) {
        List<PartitionChange> out = new ArrayList<>();
        for (String topic : topicsWritten(ctx.model, ctx.catalog)) {
            CastleModel.Channel ch = ctx.model.channelByAddress(topic).orElseThrow();
            Long inCatalog = ctx.catalog.topic(topic).map(Catalog.Topic::partitions).map(Integer::longValue).orElse(null);
            Long inBase = ctx.sources.base() == null || !topicsWritten(ctx.sources.base(), ctx.catalog).contains(topic)
                    ? null
                    : ctx.sources.base().channelByAddress(topic).map(b -> partitionsOf(ctx, b)).orElse(null);
            if (inCatalog == null && inBase == null) {
                continue; // a new topic, or one whose current count nobody knows
            }
            long current = Math.max(inCatalog == null ? 0 : inCatalog, inBase == null ? 0 : inBase);
            Long wanted = partitionsOf(ctx, ch);
            if (wanted == null) {
                if (ch.topicSettings().get("partitions") == null) {
                    String note = "partitions-not-reduced not checked: '" + topic + "' has " + current
                            + " partitions, and the model states none, so the platform default applies";
                    if (!ctx.notices.contains(note)) {
                        ctx.notices.add(note);
                    }
                }
                continue; // capacity-limits reports a count that is not a number
            }
            if (wanted != current) {
                out.add(new PartitionChange(topic, current, wanted,
                        ch.settingPointers().getOrDefault("partitions", ch.pointer())));
            }
        }
        return out;
    }

    private static Long partitionsOf(Context ctx, CastleModel.Channel ch) {
        Object stated = ch.topicSettings().get("partitions");
        if (stated != null) {
            return asLong(stated);
        }
        return ctx.sources.defaultPartitions() == null ? null : ctx.sources.defaultPartitions().longValue();
    }

    /**
     * Kafka cannot reduce a topic's partitions, so a lower count would only fail after the merge.
     * An increase is possible but moves keys to other partitions, so it leaves a notice here;
     * {@code readers-approve-partitions} asks the reading teams from level 3.
     */
    private static void partitionsNotReduced(Context ctx, List<Finding> out) {
        for (PartitionChange c : partitionChanges(ctx)) {
            if (c.reduced()) {
                out.add(new Finding("'" + c.topic() + "' has " + c.from() + " partitions and the model asks for " + c.to()
                        + ": Kafka can't reduce partitions. Keep " + c.from() + ", or create a new topic version",
                        c.pointer(), ctx.doc.rangeOf(c.pointer())));
            } else {
                ctx.notices.add("Partitions of '" + c.topic() + "' go from " + c.from() + " to " + c.to()
                        + ": keys move to other partitions, so the order of messages with the same key is not kept"
                        + " across the change");
            }
        }
    }

    /**
     * The model's peak write rate on each topic stays within the profile's per-topic budget. Each
     * {@code send} operation adds messagesPerSecond x avgMessageBytes x peakFactor (default 1)
     * from {@code x-castle-rates}. Without a budget in the profile there is nothing to check.
     *
     * @return evidence: the peak bytes per second per topic
     */
    private static String throughputBudget(Context ctx, List<Finding> out) {
        Profile.Limits limits = ctx.profile.limits();
        if (limits.maxBytesPerSecond() == null
                && limits.byClassification().values().stream().allMatch(l -> l.maxBytesPerSecond() == null)) {
            return null;
        }
        Map<String, Long> budgets = new java.util.LinkedHashMap<>();
        Map<String, Double> peak = new java.util.LinkedHashMap<>();
        Map<String, String> firstPointer = new java.util.LinkedHashMap<>();
        for (CastleModel.Operation op : ctx.model.operations()) {
            if (!op.isSend() || op.channelId() == null) {
                continue;
            }
            Optional<CastleModel.Channel> ch = ctx.model.channel(op.channelId());
            if (ch.isEmpty() || ch.get().address() == null) {
                continue;
            }
            String ratesPointer = Pointers.child(op.pointer(), Extensions.RATES);
            Double bytes = peakOf(ctx, out, "throughput-budget", op, ch.get());
            if (bytes == null) {
                continue;
            }
            peak.merge(ch.get().address(), bytes, Double::sum);
            Long topicBudget = limits.forClassification(ch.get().classification()).maxBytesPerSecond();
            if (topicBudget != null) {
                budgets.put(ch.get().address(), topicBudget);
            }
            firstPointer.putIfAbsent(ch.get().address(), ratesPointer);
        }
        peak.forEach((topic, bytes) -> {
            Long budget = budgets.get(topic);
            if (budget != null && bytes > budget) {
                String at = firstPointer.get(topic);
                out.add(new Finding(String.format(java.util.Locale.ROOT,
                        "Peak write load on '%s' is %s/s, over the budget of %s/s (messagesPerSecond x avgMessageBytes x peakFactor)",
                        topic, bytesText(bytes), bytesText(budget)), at, ctx.doc.rangeOf(at)));
            }
        });
        if (peak.isEmpty()) {
            return null;
        }
        StringBuilder evidence = new StringBuilder();
        boolean oneBudget = new java.util.HashSet<>(budgets.values()).size() <= 1 && budgets.size() == peak.size();
        peak.forEach((topic, bytes) -> {
            evidence.append(evidence.isEmpty() ? "" : ", ").append(topic).append(": ").append(Math.round(bytes)).append(" B/s");
            if (!oneBudget) {
                evidence.append(budgets.containsKey(topic) ? " of " + budgets.get(topic) + " B/s" : " (no budget)");
            }
        });
        if (oneBudget && !budgets.isEmpty()) {
            evidence.append(" (budget ").append(budgets.values().iterator().next()).append(" B/s per topic)");
        }
        return evidence.toString();
    }

    /**
     * The peak write load of one {@code send} operation: messagesPerSecond x avgMessageBytes x
     * peakFactor (default 1) from {@code x-castle-rates}. When a value is missing, below level 3
     * the profile's {@code defaults.rates} is assumed, with a notice; otherwise the gap is reported
     * through {@link #missing} and null comes back.
     */
    private static Double peakOf(Context ctx, List<Finding> out, String control, CastleModel.Operation op,
            CastleModel.Channel ch) {
        Double rate = asDouble(op.rates().get("messagesPerSecond"));
        Double size = asDouble(op.rates().get("avgMessageBytes"));
        Double factor = op.rates().get("peakFactor") == null ? Double.valueOf(1) : asDouble(op.rates().get("peakFactor"));
        if (rate != null && size != null && factor != null) {
            return rate * size * factor;
        }
        Profile.Rates d = ctx.profile.defaultRates();
        if (d != null && ctx.level < STRICT_FROM_LEVEL) {
            String note = "default rate assumed for operation '" + op.id() + "' on '" + ch.address() + "' ("
                    + bytesText(d.peakBytesPerSecond()) + "/s); declare x-castle-rates before level 3";
            if (!ctx.notices.contains(note)) {
                ctx.notices.add(note);
            }
            return d.peakBytesPerSecond();
        }
        String what = rate == null ? "messagesPerSecond" : size == null ? "avgMessageBytes" : "peakFactor";
        String ratesPointer = Pointers.child(op.pointer(), Extensions.RATES);
        missing(ctx, out, control, "Operation '" + op.id() + "' has no numeric x-castle-rates." + what
                + ", so its load on '" + ch.address() + "' is unknown", op.rates().isEmpty() ? op.pointer() : ratesPointer);
        return null;
    }

    /**
     * The owner team's total peak write load stays within its budget ({@code limits.teamBudgets},
     * else {@code limits.teamMaxBytesPerSecond}): the catalog's figure for each topic the team
     * already owns, replaced by this model's load for the topics it writes. A catalog topic without
     * a figure counts the profile's default rate below level 3 and is reported from level 3.
     *
     * @return evidence: the team's total against its budget
     */
    private static String teamThroughputBudget(Context ctx, List<Finding> out) {
        String team = ctx.model.info().owner();
        Long budget = ctx.profile.limits().teamBudget(team);
        if (team == null || budget == null) {
            return SKIPPED;
        }
        Map<String, Double> load = new java.util.TreeMap<>();
        Map<String, String> pointers = new java.util.HashMap<>();
        for (CastleModel.Operation op : ctx.model.operations()) {
            if (!op.isSend() || op.channelId() == null) {
                continue;
            }
            Optional<CastleModel.Channel> ch = ctx.model.channel(op.channelId());
            if (ch.isEmpty() || ch.get().address() == null || !ctx.ownedChannels().contains(ch.get())) {
                continue;
            }
            Double bytes = peakOf(ctx, out, "team-throughput-budget", op, ch.get());
            if (bytes != null) {
                load.merge(ch.get().address(), bytes, Double::sum);
                pointers.putIfAbsent(ch.get().address(), Pointers.child(op.pointer(), Extensions.RATES));
            }
        }
        int fromCatalog = 0;
        for (Catalog.Topic t : ctx.catalog.topics()) {
            if (!team.equals(t.owner()) || load.containsKey(t.name())) {
                continue;
            }
            if (ctx.model.channels().stream().anyMatch(c -> t.name().equals(c.address())
                    && ctx.model.operations().stream().anyMatch(o -> o.isSend() && c.id().equals(o.channelId())))) {
                continue; // this model writes it; its rates were counted above, or reported as missing
            }
            Double bytes = t.peakBytesPerSecond() == null ? null : t.peakBytesPerSecond().doubleValue();
            if (bytes == null) {
                Profile.Rates d = ctx.profile.defaultRates();
                if (d != null && ctx.level < STRICT_FROM_LEVEL) {
                    bytes = d.peakBytesPerSecond();
                    ctx.notices.add("default rate assumed for " + team + "'s topic '" + t.name()
                            + "', which has no peak rate in the catalog");
                } else {
                    missing(ctx, out, "team-throughput-budget", team + "'s topic '" + t.name()
                            + "' has no peak rate in the catalog, so the team's total is unknown; declare its rates in "
                            + "the model that writes it", Pointers.child("/info", Extensions.OWNER));
                    continue;
                }
            }
            load.put(t.name(), bytes);
            fromCatalog++;
        }
        double total = load.values().stream().mapToDouble(Double::doubleValue).sum();
        if (total > budget) {
            String at = Pointers.child("/info", Extensions.OWNER);
            out.add(new Finding(String.format(java.util.Locale.ROOT,
                    "Team %s's peak write load would be %s/s over %d topics, over its budget of %s/s",
                    team, bytesText(total), load.size(), bytesText(budget)), at, ctx.doc.rangeOf(at)));
        }
        return String.format(java.util.Locale.ROOT, "%s: %d B/s over %d topics (%d from the catalog), budget %d B/s",
                team, Math.round(total), load.size(), fromCatalog, budget);
    }

    /**
     * Each value schema the model would register is compatible with the subject's latest version,
     * under the compatibility rule set in the registry. Asks the registry read-only, through
     * {@link CheckSources#registry()}; without one the control is not applicable.
     *
     * @return evidence: the registry and the answer per subject
     */
    /** The level of {@code schema-compatible}; below it the control runs early, without the offline notice. */
    private static final int SCHEMA_COMPATIBLE_LEVEL = 2;

    private static String schemaCompatible(Context ctx, List<Finding> out) {
        boolean writes = ctx.model.operations().stream().anyMatch(CastleModel.Operation::isSend);
        SchemaRegistry registry = ctx.sources.registry();
        if (registry == null) {
            if (ctx.sources.registersSchemas()) {
                // The registration after the merge would stop on these, so say it now.
                addProblems(ctx, out, Subjects.of(ctx.model, ctx.doc, ctx.catalog, ctx.sources.modelDir()));
            }
            if (writes && ctx.profile.registryUrl() != null && ctx.level >= SCHEMA_COMPATIBLE_LEVEL) {
                ctx.notices.add("schema-compatible not checked: the profile names a registry, but this check ran "
                        + "without it (offline)");
            }
            return SKIPPED;
        }
        Subjects.Result found = Subjects.of(ctx.model, ctx.doc, ctx.catalog, ctx.sources.modelDir());
        addProblems(ctx, out, found);
        if (found.subjects().isEmpty()) {
            return SKIPPED;
        }
        StringBuilder evidence = new StringBuilder(registry.describe()).append(": ");
        for (Subjects.Subject subject : found.subjects()) {
            SchemaRegistry.Answer a = registry.test(subject);
            evidence.append(subject.name()).append(' ').append(a.result().name().toLowerCase(java.util.Locale.ROOT)
                    .replace('_', ' ')).append("; ");
            switch (a.result()) {
                case COMPATIBLE, NEW_SUBJECT -> { }
                case INCOMPATIBLE -> out.add(new Finding("Schema for subject '" + subject.name()
                        + "' is not compatible with its latest version in the registry: " + String.join("; ", a.messages()),
                        subject.pointer(), ctx.doc.rangeOf(subject.pointer())));
                case UNAVAILABLE -> missing(ctx, out, "schema-compatible", "the registry gave no answer for subject '"
                        + subject.name() + "' (" + String.join("; ", a.messages()) + ")", subject.pointer());
            }
        }
        return evidence.substring(0, evidence.length() - 2);
    }

    private static void addProblems(Context ctx, List<Finding> out, Subjects.Result found) {
        for (Subjects.Problem p : found.problems()) {
            out.add(new Finding(p.message(), p.pointer(), ctx.doc.rangeOf(p.pointer())));
        }
    }

    private static Double asDouble(Object v) {
        return v instanceof Number n ? n.doubleValue() : null;
    }

    private static String bytesText(double bytes) {
        String[] units = {"B", "KiB", "MiB", "GiB"};
        int u = 0;
        while (bytes >= 1024 && u < units.length - 1) {
            bytes /= 1024;
            u++;
        }
        return (bytes == Math.rint(bytes) ? String.valueOf((long) bytes)
                : String.format(java.util.Locale.ROOT, "%.1f", bytes)) + " " + units[u];
    }

    private static Long asLong(Object v) {
        if (v instanceof Number n) {
            return n.longValue();
        }
        if (v instanceof String s) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /** Every operation names the principal that will run it, so access can be granted to someone. */
    private static void principalDeclared(Context ctx, List<Finding> out) {
        for (CastleModel.Operation op : ctx.model.operations()) {
            if (op.principal() == null || op.principal().isBlank()) {
                out.add(new Finding("Operation '" + op.id() + "' has no x-castle-access.principal: name the "
                        + "service account that runs it", op.pointer(), ctx.doc.rangeOf(op.pointer())));
            }
        }
    }

    /**
     * Consumer groups follow the profile's group naming templates; by default {@code {principal}}
     * or {@code {principal}.*}, so a group belongs to the principal that uses it. The group comes
     * from {@code x-castle-access.group} and defaults to the principal, as in the generated ACLs.
     */
    private static void groupNaming(Context ctx, List<Finding> out) {
        String owner = ctx.model.info().owner();
        Catalog.Team team = Optional.ofNullable(owner).flatMap(ctx.catalog::team).orElse(null);
        List<NamingTemplate> templates = ctx.profile.naming().groupFor(owner);
        for (CastleModel.Operation op : ctx.model.operations()) {
            String principal = op.principal();
            if (!op.isReceive() || principal == null || principal.isBlank()) {
                continue; // principal-declared reports a missing principal
            }
            String group = groupOf(ctx, op);
            Map<String, List<String>> values = namingValues(ctx, team, principal);
            if (templates.stream().noneMatch(t -> t.matches(group, values))) {
                String pointer = groupPointer(op);
                out.add(new Finding("Consumer group '" + group + "' of operation '" + op.id()
                        + "' does not follow the naming rule " + describe(templates, values),
                        pointer, ctx.doc.rangeOf(pointer)));
            }
        }
    }

    /**
     * Access is granted to exact names only: no wildcard or parameter in a principal, a consumer
     * group, or the address of a channel an operation uses, since each would become a broad ACL.
     */
    private static void leastPrivilegeAcls(Context ctx, List<Finding> out) {
        for (CastleModel.Operation op : ctx.model.operations()) {
            String accessPointer = Pointers.child(op.pointer(), Extensions.ACCESS);
            if (op.principal() != null && broad(op.principal())) {
                String at = Pointers.child(accessPointer, "principal");
                out.add(new Finding("Principal '" + op.principal() + "' of operation '" + op.id()
                        + "' must be an exact name, not a pattern", at, ctx.doc.rangeOf(at)));
            }
            if (op.isReceive() && op.principal() != null) {
                String group = groupOf(ctx, op);
                if (broad(group)) {
                    String at = groupPointer(op);
                    out.add(new Finding("Consumer group '" + group + "' of operation '" + op.id()
                            + "' must be an exact name, not a pattern", at, ctx.doc.rangeOf(at)));
                }
            }
            if (op.channelId() != null) {
                ctx.model.channel(op.channelId()).filter(ch -> ch.address() != null && broad(ch.address()))
                        .ifPresent(ch -> {
                            String at = Pointers.child(ch.pointer(), "address");
                            out.add(new Finding("Operation '" + op.id() + "' uses '" + ch.address()
                                    + "': access is granted to one exact topic, not a pattern or parameter",
                                    at, ctx.doc.rangeOf(at)));
                        });
            }
        }
    }

    private static boolean broad(String name) {
        return name.contains("*") || name.contains("{") || name.contains("?");
    }

    private static String groupPointer(CastleModel.Operation op) {
        return Pointers.child(Pointers.child(op.pointer(), Extensions.ACCESS), "group");
    }

    private static String groupOf(Context ctx, CastleModel.Operation op) {
        Object g = ctx.doc.at(groupPointer(op));
        return g instanceof String s && !s.isBlank() ? s : op.principal();
    }

    private static void limit(Context ctx, List<Finding> out, CastleModel.Channel ch, String key,
            Long max, String label) {
        Object v = ch.topicSettings().get(key);
        if (max == null || v == null) {
            return;
        }
        String pointer = ch.settingPointers().get(key);
        if (!(v instanceof Number n)) {
            out.add(new Finding(label + " on '" + ch.address() + "' must be a number", pointer, ctx.doc.rangeOf(pointer)));
        } else if (n.longValue() > max) {
            Profile.Limits own = ch.classification() == null ? null
                    : ctx.profile.limits().byClassification().get(ch.classification());
            String which = own != null && !max.equals(generalLimit(ctx.profile.limits(), key))
                    ? " for " + ch.classification() + " topics" : "";
            out.add(new Finding(label + " " + n + " on '" + ch.address() + "' is over the limit of " + max + which,
                    pointer, ctx.doc.rangeOf(pointer)));
        }
    }

    private static Long generalLimit(Profile.Limits l, String key) {
        return switch (key) {
            case "partitions" -> l.maxPartitions();
            case "retention.ms" -> l.maxRetentionMs();
            case "replicas" -> l.maxReplicas();
            case "retention.bytes" -> l.maxRetentionBytes();
            case "max.message.bytes" -> l.maxMessageBytes();
            default -> null;
        };
    }

    private static void ownerExists(Context ctx, List<Finding> out) {
        String owner = ctx.model.info().owner();
        String pointer = Pointers.child("/info", Extensions.OWNER);
        if (owner == null) {
            out.add(new Finding("x-castle-owner is missing: name the team that owns this service",
                    "/info", ctx.doc.rangeOf("/info")));
        } else if (ctx.catalog.team(owner).isEmpty()) {
            out.add(new Finding("Owner team '" + owner + "' does not exist in the catalog", pointer, ctx.doc.rangeOf(pointer)));
        }
        // Existing topics this service uses but does not own: someone must be able to approve the access.
        List<CastleModel.Channel> owned = ctx.ownedChannels();
        for (CastleModel.Channel ch : ctx.model.channels()) {
            if (ch.address() == null || owned.contains(ch)) {
                continue;
            }
            Optional<Catalog.Topic> topic = ctx.catalog.topic(ch.address());
            if (topic.isEmpty()) {
                continue;
            }
            String at = Pointers.child(ch.pointer(), "address");
            if (topic.get().owner() == null) {
                out.add(new Finding("Topic '" + ch.address() + "' exists but has no owner in the catalog, so nobody can "
                        + "approve access to it. Ask the platform team to set its owner.", at, ctx.doc.rangeOf(at)));
            } else if (ctx.catalog.team(topic.get().owner()).isEmpty()) {
                out.add(new Finding("Topic '" + ch.address() + "' is owned by '" + topic.get().owner()
                        + "', which is not a team in the catalog, so nobody can approve access to it",
                        at, ctx.doc.rangeOf(at)));
            }
        }
    }

    /**
     * New topics follow the profile's topic naming templates; by default {@code {prefix}*}, one of
     * the owner team's prefixes from the catalog.
     */
    private static void topicNaming(Context ctx, List<Finding> out) {
        String owner = ctx.model.info().owner();
        Optional<Catalog.Team> team = Optional.ofNullable(owner).flatMap(ctx.catalog::team);
        if (team.isEmpty()) {
            return; // owner-exists reports a missing or unknown owner
        }
        List<NamingTemplate> templates = ctx.profile.naming().topicFor(owner);
        if (team.get().prefixes().isEmpty() && templates.stream().allMatch(t -> t.uses().contains("prefix"))) {
            return; // a team without prefixes has no prefix rule
        }
        Map<String, List<String>> values = namingValues(ctx, team.get(), null);
        for (CastleModel.Channel ch : ctx.ownedChannels()) {
            if (ch.address() == null || templates.stream().anyMatch(t -> t.matches(ch.address(), values))) {
                continue;
            }
            String pointer = Pointers.child(ch.pointer(), "address");
            out.add(new Finding("Topic '" + ch.address() + "' does not follow the naming rule "
                    + describe(templates, values), pointer, ctx.doc.rangeOf(pointer)));
        }
    }

    private static Map<String, List<String>> namingValues(Context ctx, Catalog.Team team, String principal) {
        Map<String, List<String>> values = new java.util.HashMap<>();
        values.put("team", ctx.model.info().owner() == null ? List.of() : List.of(ctx.model.info().owner()));
        values.put("prefix", team == null ? List.of() : team.prefixes());
        values.put("environment", ctx.model.info().environment() == null ? List.of()
                : List.of(ctx.model.info().environment()));
        values.put("principal", principal == null ? List.of() : List.of(principal));
        return values;
    }

    /** {@code '{prefix}*' (prefix: warehouse.)}: the templates, and the values they were filled with. */
    private static String describe(List<NamingTemplate> templates, Map<String, List<String>> values) {
        Set<String> used = new java.util.TreeSet<>();
        templates.forEach(t -> used.addAll(t.uses()));
        StringBuilder sb = new StringBuilder();
        sb.append(templates.stream().map(t -> "'" + t + "'").collect(java.util.stream.Collectors.joining(" or ")));
        if (!used.isEmpty()) {
            sb.append(" (");
            sb.append(used.stream().map(u -> u + ": " + String.join(" | ", values.getOrDefault(u, List.of())))
                    .collect(java.util.stream.Collectors.joining(", ")));
            sb.append(')');
        }
        return sb.toString();
    }

    private static void purposeAndSchema(Context ctx, List<Finding> out) {
        for (CastleModel.Channel ch : ctx.ownedChannels()) {
            if (ch.purpose() == null) {
                out.add(new Finding("Topic '" + ch.address() + "' has no x-castle-purpose", ch.pointer(),
                        ctx.doc.rangeOf(ch.pointer())));
            }
            if (ch.messages().isEmpty()) {
                out.add(new Finding("Topic '" + ch.address() + "' declares no messages", ch.pointer(),
                        ctx.doc.rangeOf(ch.pointer())));
            }
            for (CastleModel.Message m : ch.messages()) {
                if (!m.hasPayload()) {
                    out.add(new Finding("Message '" + m.id() + "' on '" + ch.address() + "' has no payload schema",
                            m.pointer(), ctx.doc.rangeOf(m.pointer())));
                }
            }
        }
    }

    /**
     * Kafka keeps order only within a partition, and the key picks the partition. On a topic with
     * several partitions, a message without the standard {@code bindings.kafka.key} leaves readers
     * guessing which messages stay in order. Only a notice: some topics need no order, and
     * {@code key: {type: 'null'}} says so.
     */
    private static void messageKeyDeclared(Context ctx) {
        Set<String> written = topicsWritten(ctx.model, ctx.catalog);
        for (CastleModel.Channel ch : ctx.model.channels()) {
            Long partitions = partitionsOf(ctx, ch);
            if (!written.contains(ch.address()) || partitions == null || partitions < 2) {
                continue;
            }
            List<String> without = ch.messages().stream().filter(m -> !m.hasKey()).map(CastleModel.Message::id).toList();
            if (!without.isEmpty()) {
                ctx.notices.add("Topic '" + ch.address() + "' has " + partitions + " partitions, and "
                        + String.join(", ", without) + (without.size() == 1 ? " declares" : " declare")
                        + " no bindings.kafka.key, so readers can't tell which messages stay in order. Declare the key,"
                        + " or { type: 'null' } when order doesn't matter");
            }
        }
    }

    private static void classificationDeclared(Context ctx, List<Finding> out) {
        for (CastleModel.Channel ch : ctx.ownedChannels()) {
            String pointer = Pointers.child(ch.pointer(), Extensions.CLASSIFICATION);
            if (ch.classification() == null) {
                out.add(new Finding("Topic '" + ch.address() + "' has no x-castle-classification", ch.pointer(),
                        ctx.doc.rangeOf(ch.pointer())));
            } else if (!ctx.profile.classifications().contains(ch.classification())) {
                out.add(new Finding("Classification '" + ch.classification() + "' is not one of "
                        + ctx.profile.classifications(), pointer, ctx.doc.rangeOf(pointer)));
            }
        }
    }

    // ------------------------------------------------------------------------ human controls

    private static List<Verdict.RequiredApproval> humanRequirements(Control control, Context ctx) {
        String role = control.by();
        List<Verdict.RequiredApproval> out = new ArrayList<>();
        switch (control.id()) {
            case "owner-approves-access" -> {
                for (CastleModel.Operation op : ctx.model.operations()) {
                    if (op.channelId() == null) {
                        continue;
                    }
                    ctx.model.channel(op.channelId())
                            .flatMap(ch -> Optional.ofNullable(ch.address()).flatMap(ctx.catalog::topic))
                            .filter(topic -> topic.owner() != null && !topic.owner().equals(ctx.model.info().owner()))
                            .ifPresent(topic -> {
                                String verb = op.isSend() ? "write to" : "read";
                                out.add(new Verdict.RequiredApproval(control.id(), role,
                                        resolve(ctx, role, topic.owner()),
                                        (ctx.model.info().owner() == null ? "This service" : ctx.model.info().owner())
                                                + " wants to " + verb + " '" + topic.name() + "', owned by " + topic.owner(),
                                        op.pointer()));
                            });
                }
            }
            case "readers-approve-removal" -> out.addAll(readersApproveRemoval(control, ctx));
            case "readers-approve-partitions" -> out.addAll(readersApprovePartitions(control, ctx));
            case "classification-not-lowered" -> out.addAll(classificationNotLowered(control, ctx));
            case "classification-ok" -> {
                for (CastleModel.Channel ch : ctx.ownedChannels()) {
                    if (ch.classification() != null && ctx.profile.securityReviewClassifications().contains(ch.classification())) {
                        out.add(new Verdict.RequiredApproval(control.id(), role, resolve(ctx, role, null),
                                "Topic '" + ch.address() + "' is classified " + ch.classification(), ch.pointer()));
                    }
                }
            }
            default -> out.add(new Verdict.RequiredApproval(control.id(), role, resolve(ctx, role, null),
                    control.description(), ""));
        }
        return out;
    }

    private static String resolve(Context ctx, String role, String topicOwner) {
        String team = ctx.profile.teamForRole(role);
        if (team == null || Profile.OWNER_TEAM.equals(team)) {
            return topicOwner != null ? topicOwner : role;
        }
        return team;
    }

    /** Profile role that approves for a reading team that can't approve itself. */
    static final String FALLBACK_ROLE = "human:platform";

    /**
     * A topic the change removes while another service still reads it needs an approval from each
     * reading team. Removed means the base model wrote and owned it and the model no longer does,
     * so its {@code KafkaTopic} leaves Git. Readers come from the other models the caller passes.
     *
     * <p>Approvals go to teams, never to named people, and the gate resolves the members from the
     * catalog when it runs, so someone who left a team stops counting. A reading team that can't
     * approve (no owner in its model, missing from the catalog, or no members) is handed to the
     * profile's {@code human:platform} role, so the request can't wait forever.
     */
    private static List<Verdict.RequiredApproval> readersApproveRemoval(Control control, Context ctx) {
        CastleModel base = ctx.sources.base();
        if (base == null) {
            return List.of();
        }
        Set<String> removed = new java.util.TreeSet<>(topicsWritten(base, ctx.catalog));
        removed.removeAll(topicsWritten(ctx.model, ctx.catalog));
        if (removed.isEmpty()) {
            return List.of();
        }
        String pointer = ctx.model.info().pointer() == null ? "" : ctx.model.info().pointer();
        List<Verdict.RequiredApproval> out = new ArrayList<>();
        for (String topic : removed) {
            Map<String, Set<String>> readersByTeam = readersByTeam(ctx, topic);
            if (readersByTeam.isEmpty()) {
                ctx.notices.add("This change removes topic '" + topic + "'. No other model reads it.");
                continue;
            }
            readersByTeam.forEach((team, services) -> out.add(readerApproval(control, ctx, team,
                    " removes topic '" + topic + "', which " + String.join(", ", services) + " still read"
                            + (services.size() == 1 ? "s" : ""), pointer)));
        }
        return out;
    }

    /**
     * More partitions on an existing topic move keys to other partitions, which breaks per-key
     * order for every consumer, so each reading team approves. A reduction needs no approval:
     * {@code partitions-not-reduced} fails it.
     */
    private static List<Verdict.RequiredApproval> readersApprovePartitions(Control control, Context ctx) {
        List<Verdict.RequiredApproval> out = new ArrayList<>();
        for (PartitionChange c : partitionChanges(ctx)) {
            if (c.reduced()) {
                continue;
            }
            readersByTeam(ctx, c.topic()).forEach((team, services) -> out.add(readerApproval(control, ctx, team,
                    " raises the partitions of '" + c.topic() + "' from " + c.from() + " to " + c.to()
                            + ", which changes key order for " + String.join(", ", services), c.pointer())));
        }
        return out;
    }

    /** Team that approves -> the other services that read the topic, sorted for a stable report. */
    private static Map<String, Set<String>> readersByTeam(Context ctx, String topic) {
        String self = ctx.model.info().title();
        Map<String, Set<String>> out = new java.util.TreeMap<>();
        for (CastleModel other : ctx.sources.otherModels()) {
            if (self != null && self.equals(other.info().title())) {
                continue; // the service being changed
            }
            if (reads(other, topic)) {
                String service = other.info().title() == null ? "a service" : other.info().title();
                out.computeIfAbsent(approvingTeam(ctx, other.info().owner()), k -> new java.util.TreeSet<>())
                        .add(service + (other.info().owner() == null ? " (no owner)" : ""));
            }
        }
        return out;
    }

    private static Verdict.RequiredApproval readerApproval(Control control, Context ctx, String team, String change,
            String pointer) {
        String reason = (ctx.model.info().owner() == null ? "This service" : ctx.model.info().owner()) + change;
        if (FALLBACK_ROLE.equals(team)) {
            reason += "; the reading team can't approve (missing from the catalog or no members) and the"
                    + " profile names no team for " + FALLBACK_ROLE + " under roles, so nobody can approve yet";
        } else if (team.equals(fallbackTeam(ctx))) {
            reason += "; the reading team can't approve (missing from the catalog or no members), so "
                    + team + " approves for it";
        }
        return new Verdict.RequiredApproval(control.id(), control.by(), team, reason, pointer);
    }

    /**
     * Data keeps its classification when a service passes it on. Security approves when the model
     * lowers the classification of an existing topic, or writes to a topic classified lower than
     * one it reads: a dead-letter topic, for example, holds copies of the original messages.
     * Whether the written data still carries the sensitive part is a judgment Castle can't make.
     *
     * <p>The order is that of the profile's {@code classifications}, least sensitive first.
     */
    private static List<Verdict.RequiredApproval> classificationNotLowered(Control control, Context ctx) {
        List<String> order = ctx.profile.classifications();
        String team = resolve(ctx, control.by(), null);
        List<Verdict.RequiredApproval> out = new ArrayList<>();

        Map<String, String> read = new java.util.TreeMap<>(); // topic -> classification
        for (CastleModel.Operation op : ctx.model.operations()) {
            if (op.isReceive() && op.channelId() != null) {
                ctx.model.channel(op.channelId()).filter(ch -> ch.address() != null)
                        .ifPresent(ch -> read.put(ch.address(), sourceClassification(ctx, ch)));
            }
        }

        Set<String> seen = new java.util.HashSet<>();
        for (CastleModel.Operation op : ctx.model.operations()) {
            CastleModel.Channel ch = !op.isSend() || op.channelId() == null ? null
                    : ctx.model.channel(op.channelId()).orElse(null);
            if (ch == null || ch.address() == null || !seen.add(ch.address())) {
                continue;
            }
            Optional<Catalog.Topic> existing = ctx.catalog.topic(ch.address());
            boolean owned = ctx.ownedChannels().contains(ch);
            String target = owned ? ch.classification() : existing.map(Catalog.Topic::classification).orElse(null);
            if (owned && !order.contains(target)) {
                continue; // classification-declared reports it
            }
            int rank = Math.max(0, order.indexOf(target)); // another team's unclassified topic counts as the lowest
            String at = owned ? Pointers.child(ch.pointer(), Extensions.CLASSIFICATION) : ch.pointer();
            String before = existing.map(Catalog.Topic::classification).orElse(null);
            if (owned && order.indexOf(before) > rank) {
                out.add(new Verdict.RequiredApproval(control.id(), control.by(), team, "Topic '" + ch.address()
                        + "' is lowered from " + before + " to " + target, at));
            }
            List<String> higher = read.entrySet().stream()
                    .filter(e -> !e.getKey().equals(ch.address()) && order.indexOf(e.getValue()) > rank)
                    .map(e -> "'" + e.getKey() + "' (" + e.getValue() + ")").toList();
            if (!higher.isEmpty()) {
                out.add(new Verdict.RequiredApproval(control.id(), control.by(), team, "This service reads "
                        + String.join(", ", higher) + " and writes '" + ch.address() + "' ("
                        + (target == null ? "no classification" : target) + ")", at));
            }
        }
        return out;
    }

    /** The more sensitive of what the catalog and the model say, so a model can't play down what it reads. */
    private static String sourceClassification(Context ctx, CastleModel.Channel ch) {
        String known = ctx.catalog.topic(ch.address()).map(Catalog.Topic::classification).orElse(null);
        List<String> order = ctx.profile.classifications();
        return order.indexOf(known) >= order.indexOf(ch.classification()) ? known : ch.classification();
    }

    /** Topics whose {@code KafkaTopic} the model puts in Git: those it writes and no other team owns. */
    static Set<String> topicsWritten(CastleModel model, Catalog catalog) {
        Set<String> out = new LinkedHashSet<>();
        for (CastleModel.Operation op : model.operations()) {
            if (!op.isSend() || op.channelId() == null) {
                continue;
            }
            model.channel(op.channelId()).map(CastleModel.Channel::address).filter(a -> a != null)
                    .filter(a -> catalog.topic(a).map(t -> t.owner() == null || t.owner().equals(model.info().owner()))
                            .orElse(true))
                    .ifPresent(out::add);
        }
        return out;
    }

    private static boolean reads(CastleModel model, String topic) {
        return model.operations().stream().anyMatch(op -> op.isReceive() && op.channelId() != null
                && model.channel(op.channelId()).map(ch -> topic.equals(ch.address())).orElse(false));
    }

    /** The reading team when it can approve; otherwise the profile's fallback role. */
    private static String approvingTeam(Context ctx, String owner) {
        if (owner != null && ctx.catalog.team(owner).map(t -> !t.members().isEmpty()).orElse(false)) {
            return owner;
        }
        return fallbackTeam(ctx);
    }

    private static String fallbackTeam(Context ctx) {
        String team = ctx.profile.teamForRole(FALLBACK_ROLE);
        return team == null || Profile.OWNER_TEAM.equals(team) ? FALLBACK_ROLE : team;
    }

    // ------------------------------------------------------------------------------ context

    static final class Context {
        final ModelDocument doc;
        final CastleModel model;
        final Profile profile;
        final Catalog catalog;
        /** Registry and model directory the caller allows; never null. */
        CheckSources sources = CheckSources.NONE;
        /** The request's level, set once it is computed. */
        int level;
        /** Notices a check adds when data it needs is missing below the strict level. */
        final List<String> notices = new ArrayList<>();

        Context(ModelDocument doc, CastleModel model, Profile profile, Catalog catalog) {
            this.doc = doc;
            this.model = model;
            this.profile = profile;
            this.catalog = catalog;
        }

        /** Channels this model creates or owns, as opposed to existing topics of other teams. */
        List<CastleModel.Channel> ownedChannels() {
            return model.channels().stream().filter(ch -> {
                Optional<Catalog.Topic> existing = Optional.ofNullable(ch.address()).flatMap(catalog::topic);
                if (existing.isEmpty()) {
                    return true; // a new topic this model creates
                }
                String owner = existing.get().owner();
                if (owner == null) {
                    // An existing topic without an owner: claimed only by a model that writes to it.
                    return model.operations().stream().anyMatch(op -> op.isSend() && ch.id().equals(op.channelId()));
                }
                return owner.equals(model.info().owner());
            }).toList();
        }

        Set<String> classifications() {
            Set<String> out = new LinkedHashSet<>();
            for (CastleModel.Channel ch : model.channels()) {
                if (ch.classification() != null) {
                    out.add(ch.classification());
                }
                Optional.ofNullable(ch.address()).flatMap(catalog::topic)
                        .map(Catalog.Topic::classification).ifPresent(out::add);
            }
            return out;
        }
    }
}
