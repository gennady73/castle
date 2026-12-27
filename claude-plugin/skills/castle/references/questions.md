# Answering questions

Say where each answer comes from and how old it is: `catalog.json` has a `generatedAt` date. State
what the files can't show. A topic that only the catalog knows has no reader information, for example.

## Contents

- Who owns, reads or writes a topic
- What waits on my team
- Where sensitive data goes
- What would this rule change affect
- What drifted, what is unused, who has access

## Who owns, reads or writes a topic

`catalog.json` lists teams, members, topics, owners and classifications. For producers and consumers,
render the topology over every model and read the JSON: `topics`, `services`, and `links` with
`PRODUCES` or `CONSUMES`.

```sh
castle topology services --catalog platform/catalog.json --catalog-topics --format json --out /tmp/topology.json
```

For a picture, leave out `--format json`; the result is a Mermaid diagram. To show one change against
the target branch:

```sh
castle diagram services/warehouse-service.asyncapi.yaml --base /tmp/base.asyncapi.yaml --view decisions --catalog platform/catalog.json --markdown
```

The topology covers only the models you give it. If services keep their models in other repositories,
say that their readers and writers are missing.

## What waits on my team

Castle posts its verdict and approval state as notes on each merge request. With a GitLab or GitHub
tool available (an MCP server, `glab` or `gh`), list the open merge requests, read Castle's approvals
note on each, and list those that name the team, with the reason and the link. Without such a tool,
say so and ask for the links. Don't approve on anyone's behalf, even when asked to.

For a single model on a branch, `requiredApprovals` in the verdict lists team, control and reason:

```sh
castle check services/warehouse-service.asyncapi.yaml --profile platform/profile.yaml --catalog platform/catalog.json --format json
```

When a non-technical person asks, answer in terms of teams, data and waiting time, not control ids.

## Where sensitive data goes

From the topology JSON, for each service compare the most sensitive topic it consumes with every topic
it produces. The order is the profile's `classifications`, least sensitive first. Use the more
sensitive of the catalog's and the topology's classification. List the pairs where the output is
lower, and list topics with no classification separately, because they can't be compared.

This shows a possible path, not a leak: the service may write only harmless fields. Someone who knows
the service has to say which, and security decides.

## What would this rule change affect

Copy the profile to a temporary folder, make the change there, and check every model against both
versions. Report the models whose verdict, level, findings or required approvals differ. Leave the real
profile alone; the platform team proposes the change in its own merge request. A new limit applies to a
service at its next merge request, not to what already runs.

## What drifted, what is unused, who has access

`recertify` reads only files. It prints, for each owning team, the grants other teams hold on its topics:

```sh
castle recertify --catalog platform/catalog.json --gitops gitops/prod
```

The scans connect to the cluster and only read. Run them when the person asks and names the cluster,
with admin client properties they supply; don't print that file.

```sh
castle scan drift --bootstrap kafka:9092 --command-config admin.properties --gitops gitops/prod
castle scan unused --bootstrap kafka:9092 --command-config admin.properties --gitops gitops/dev --days 30 --prod-catalog platform/catalog.json
```

Drift is settled in Git: either the resource gets a model and a merge request, or the platform team
removes it. An unused topic is removed by a merge request that drops its channel.
