# 0016. Confluence and Jira Cloud

Status: Proposed, 2026-12-12. Builds on 0005, 0011 and 0015.

## Context

Many organizations keep architecture pages in Confluence and track work in Jira. Castle's source
of truth is Git, and its gate is the merge request (0011). The question is where Atlassian tools
add something without becoming a second place where decisions are made.

## Decision

1. **Git and the merge request stay the only source of truth and the only gate.** Confluence and
   Jira never approve, block or change a definition.
2. **Confluence is a publisher (0015).** `castle-atlassian` provides the `confluence` topology
   publisher. After a merge to the default branch, CI keeps one generated "do not edit" page per
   profile entry: the catalog diagram, a services table, a topics table with producers and
   consumers (principal and group), and the diagram source.
   - Confluence Cloud does not draw Mermaid, so the page shows an attached image made by an
     `image-command` (such as `mmdc -i {in} -o {out}`) and falls back to the source when none is set.
     The command runs without Castle's or the CI's secrets in its environment (`CASTLE_*`,
     `CI_JOB_*` and any variable named like a token, secret, password or key), because it is often
     a tool fetched at run time.
   - A hash of the body and image is kept in the page property `castle-topology-hash`; an unchanged
     view writes nothing and adds no page version.
   - Profile: `{ to: confluence, scope: catalog, format: mermaid, space: KAAS, page: "Kafka topology",
     parent: <page id>, image-command: "...", image-format: svg|png, image-width: 1200 }`.
   - Secrets only from the environment: `CASTLE_CONFLUENCE_USER` (account email) and
     `CASTLE_CONFLUENCE_TOKEN` (API token). The site comes from `url` or `CASTLE_CONFLUENCE_URL`.
3. **Jira is an issue tracker for periodic controls.** `IssueTracker` in `castle-core` is what the
   recertification round (`RecertifyRound`) and the scan reports (`ReportIssue`) need; GitLab issues
   and Jira issues implement it. `castle jira recertify` and `castle jira issue` run the same rounds
   as their `castle gitlab` twins, with the same report-only rules, and the GitLab template picks
   one with `CASTLE_ISSUES`. The issue moved to the Done category is the evidence (0005).
   - Castle finds its issues by label and by the marker's text in the description, never by
     title. Jira drops HTML comments, so the marker shows as a short code line at the top.
   - Bodies are converted from Markdown to ADF. Grants to confirm become action items people tick;
     a site that refuses them gets plain "☐" bullets.
   - Jira's search is eventually consistent. Before opening an issue Castle waits a few seconds and
     looks once more, and the GitLab template runs these jobs in one `resource_group`, so a quick
     rerun does not open a duplicate (seen in the first live run).
   - Secrets only from the environment: `CASTLE_JIRA_USER` and `CASTLE_JIRA_TOKEN` (the same
     Atlassian token as Confluence may be used); `CASTLE_JIRA_URL` and `CASTLE_JIRA_PROJECT` name
     the site and project.
4. **A developer's Jira request mirrors its merge request.** The request is a Jira
   issue whose key appears in the merge request title or branch. Castle comments on it with the
   check result and missing approvals and moves it through the workflow, but the merge request
   still decides. Castle maps its stages (requested, in progress, awaiting approval, done,
   rejected) to the site's own status names in the profile, defaulting to Jira's defaults (To Do,
   In Progress, In Review, Done; rejected is Done plus the label `castle-rejected`). It moves an
   issue only through a transition the workflow offers and only comments when there is none; a
   Jira problem never fails the pipeline. `castle jira request` does this; in the GitLab template
   `castle-jira-request` runs after the check and the gate on every merge request pipeline, and
   `castle-jira-done` after the merge on the default branch, which finds the keys in the merge
   commit's message. An issue never moves back (a rerun of an old pipeline does not reopen it).
   Closing a merge request without merging starts no pipeline, so `--stage rejected` is run by hand
   or by a later sweep.
   ```yaml
   jira:
     statuses: { requested: To Do, in-progress: In Progress, awaiting-approval: In Review, done: Done, rejected: Done }
   ```
5. Both use the Cloud REST APIs over basic auth with an API token, through the JDK HTTP client,
   with no Atlassian SDK.

## Consequences

- Readers who never open GitLab get a current picture of the catalog, and nobody edits it by hand.
- A page someone edits anyway is replaced on the next run that changes the view.
- The CI job needs an image renderer (Mermaid CLI and a headless browser) only if images are wanted.
- Data Center and Server are not covered; their REST paths differ.
