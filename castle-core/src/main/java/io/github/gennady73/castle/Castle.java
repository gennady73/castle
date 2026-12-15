package io.github.gennady73.castle;

import io.github.gennady73.castle.approval.ApprovalEvaluator;
import io.github.gennady73.castle.approval.ApprovalResult;
import io.github.gennady73.castle.approval.Approvals;
import io.github.gennady73.castle.catalog.Catalog;
import io.github.gennady73.castle.complete.CompletionItem;
import io.github.gennady73.castle.complete.Completer;
import io.github.gennady73.castle.diagram.MermaidRenderer;
import io.github.gennady73.castle.diagram.View;
import io.github.gennady73.castle.model.AsyncApiReader;
import io.github.gennady73.castle.model.CastleModel;
import io.github.gennady73.castle.model.ModelDocument;
import io.github.gennady73.castle.model.YamlLoader;
import io.github.gennady73.castle.policy.CheckSources;
import io.github.gennady73.castle.policy.PolicyEngine;
import io.github.gennady73.castle.policy.Profile;
import io.github.gennady73.castle.policy.Verdict;
import io.github.gennady73.castle.topology.Topology;
import io.github.gennady73.castle.topology.TopologyBuilder;
import io.github.gennady73.castle.topology.TopologyRenderer;
import io.github.gennady73.castle.topology.TopologyRenderers;
import io.github.gennady73.castle.trial.Evidence;
import io.github.gennady73.castle.trial.Measurements;
import io.github.gennady73.castle.trial.TrialEvaluator;
import io.github.gennady73.castle.trial.TrialPlan;
import io.github.gennady73.castle.trial.TrialPlanner;
import java.util.List;

/**
 * The core API. Every surface (CLI, CI, a future HTTP endpoint for the web editor, a future
 * language server) calls these functions and nothing else. They are pure: inputs in, result out,
 * no network and no files. The one exception is opt-in: a caller may pass {@link CheckSources}
 * with a schema registry and the model's directory, for the {@code schema-compatible} control.
 */
public final class Castle {

    public static final String VERSION = "0.1.0-SNAPSHOT";

    private final PolicyEngine engine;

    public Castle() {
        this(new PolicyEngine());
    }

    public Castle(PolicyEngine engine) {
        this.engine = engine;
    }

    /** The request check. */
    public Verdict check(String modelName, String modelText, Profile profile, Catalog catalog) {
        ModelDocument doc = YamlLoader.load(modelText);
        return engine.check(modelName, doc, profile, catalog);
    }

    /** The request check, with a schema registry and the model's directory for schema checks. */
    public Verdict check(String modelName, String modelText, Profile profile, Catalog catalog, CheckSources sources) {
        ModelDocument doc = YamlLoader.load(modelText);
        return engine.check(modelName, doc, profile, catalog, sources);
    }

    /** Whether the approvals given so far satisfy the verdict. The requester never counts. */
    public ApprovalResult approvals(Verdict verdict, Approvals approvals, Catalog catalog) {
        return ApprovalEvaluator.evaluate(verdict, approvals, catalog);
    }

    /**
     * Whether the approvals and the trial evidence satisfy the verdict. Evidence for another model
     * hash is stale; a failed trial for this model blocks the merge.
     *
     * @param evidence trial evidence, or null when there is none
     */
    public ApprovalResult approvals(Verdict verdict, Approvals approvals, Catalog catalog, Evidence evidence) {
        return ApprovalEvaluator.evaluate(verdict, approvals, catalog, evidence);
    }

    /** The trial plan of a model: load, thresholds and negative tests, from its rates and access. */
    public TrialPlan trialPlan(String modelText, Profile profile) {
        return TrialPlanner.plan(modelText, profile);
    }

    /** Evidence from a trial plan and what the harness measured: pass or fail per threshold. */
    public Evidence evidence(TrialPlan plan, Measurements measurements) {
        return TrialEvaluator.evaluate(plan, measurements);
    }

    /** Value completion at a 1-based line and column. Works on text that is not valid YAML yet. */
    public List<CompletionItem> complete(String modelText, int line, int column, Profile profile, Catalog catalog) {
        return Completer.complete(modelText, line, column, profile, catalog);
    }

    /** A Mermaid diagram of the model. With a base model, additions and removals are marked. */
    public String diagram(String modelText, String baseModelText, View view, Catalog catalog) {
        CastleModel model = AsyncApiReader.read(modelText).model();
        CastleModel base = baseModelText == null ? null : AsyncApiReader.read(baseModelText).model();
        return MermaidRenderer.render(model, base, view, catalog);
    }

    /**
     * The topology of several models (ADR 0015): services, topics, owning teams, principals and
     * groups, with additions and removals marked when base models are given and the approval
     * state when an approval result is given.
     *
     * @param baseModelTexts the models before the change, or null
     * @param approvals the approval result of the change, or null
     * @param includeCatalogTopics whether topics only the catalog knows are shown too
     */
    public Topology topology(List<String> modelTexts, List<String> baseModelTexts, Catalog catalog,
            ApprovalResult approvals, boolean includeCatalogTopics) {
        List<CastleModel> models = modelTexts.stream().map(t -> AsyncApiReader.read(t).model()).toList();
        List<CastleModel> base = baseModelTexts == null ? null
                : baseModelTexts.stream().map(t -> AsyncApiReader.read(t).model()).toList();
        return TopologyBuilder.build(models, base, catalog, approvals, includeCatalogTopics);
    }

    /** A topology in one format, such as {@code mermaid} or {@code json}, or a plug-in's format. */
    public String renderTopology(Topology topology, String format, View view) {
        TopologyRenderer renderer = TopologyRenderers.byFormat(format).orElseThrow(() -> new IllegalArgumentException(
                "Unknown topology format '" + format + "'. Known: " + String.join(", ", TopologyRenderers.formats())));
        return renderer.render(topology, new TopologyRenderer.Options(view));
    }

    /** The model hash that evidence is tied to. */
    public String hash(String modelText) {
        return AsyncApiReader.read(modelText).model().hash();
    }
}
