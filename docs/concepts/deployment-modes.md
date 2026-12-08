# Deployment modes

Castle is designed for air-gapped sites first. Connected ("open") sites use the
same build with fewer restrictions.

## Air-gapped first

- Everything ships as OCI images plus an offline bundle: the Castle engine, the
  load tool built with its extensions, schema tooling, and any diagram renderer.
- No SaaS dependencies. Hosted governance products (for example Confluent Cloud
  Data Portal or Aiven governance) are out.
- The editor extension works offline. Completion reads a local catalog snapshot.
- The trial run makes no outbound calls.

## Open as a relaxation

One build serves both modes. Open mode differs only in where images, plugins and
catalog snapshots come from, and in whether the catalog can be queried live.

## Forge adapters

Castle talks to the Git forge through an adapter with one contract:

- Set a single required status, the request check.
- Read who approved a merge request.
- Report required approvals and block the merge until they are recorded.

| Forge | Notes |
|---|---|
| GitHub | Required status checks, CODEOWNERS, branch protection |
| GitLab Premium or Ultimate | Approval rules and Code Owners can be generated from the profile |
| GitLab Free | Approvals are optional and don't block a merge. Castle enforces them with its own gate job and protected branches. GitLab doesn't start a pipeline when someone approves, so the gate must run again before merge |

## Rule carried over from kaas-demo

Never run code from the merge request. The request check reads only the model
and the files it references, and runs on a trusted runner.
