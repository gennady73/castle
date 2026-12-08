# Open questions

Decisions still to make. Each one names what depends on it.

1. **Engine name.** Metamorph is suggested. Check GitHub, package registries and
   trademarks for collisions before adopting it. The same check is due for Castle.
2. **Relationship to SpecMesh.** Build on it, interoperate with it, or only learn
   from it? Affects phase 0 and phase 1.
3. **Full control catalogue.** The ladder document lists illustrative controls.
   The complete catalogue, with evidence per control, is still to be written.
4. **Load tool.** xk6-kafka or a Java client harness. Keep one.
5. **Where the trial tier runs** on each site: a separate cluster, or a namespace
   with a dedicated quota on a shared non-production cluster.
6. **Catalog source.** Where teams, topics and schema subjects come from for
   completion, and how the offline snapshot is produced and refreshed.
7. **Editor targets.** VS Code first, IntelliJ second, or both through one
   language server from the start.
8. **Diagram renderer.** Generate Excalidraw files in KSTD style, or render SVG
   directly with KSTD's visual conventions. Affects air-gapped packaging.
9. **GitLab Free approval gate.** How to re-run the gate after an approval,
   given that approving doesn't start a pipeline. Confirm the approvers API on
   the target GitLab version.
10. **Model extension prefix.** `x-castle` is used in these documents. Confirm.
11. **License.**
