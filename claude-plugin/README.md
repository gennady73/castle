# Castle for Claude Code

A [Claude Code](https://code.claude.com/docs/en/plugins/overview) plugin that teaches Claude how to
work with Castle. Ask in plain words, and Claude edits the model, runs `castle check`, explains the
findings and says who has to approve.

| You are | Ask, for example |
|---|---|
| Developer | "warehouse-service needs to read order-created. Prepare the change." |
| Project manager | "Which topics does Orders own, and who reads them?" |
| Platform engineer | "Which services would fail if we limit partitions to 12?" |
| Security | "Which services read sensitive data and write to a less sensitive topic?" |

Claude picks the skill up from the question. `/castle:castle` starts it by hand.

## What it won't do

The skill reads and proposes. It tells Claude never to approve or merge a merge request, or to apply
anything to a cluster, and blocks the usual commands for that (`glab mr approve`, `kubectl apply` and
others) while it is active. That is a guard against mistakes, not a security boundary: a command
written another way isn't matched. The boundary is Castle's gate in CI, which counts only real team
members' approvals. See [Securing the rules](../docs/securing-the-rules.md).

The plugin grants itself no permissions, so Claude Code asks before it runs the CLI.

## Install

Needs Java 21 or newer and `castle.jar`. There is no published release yet, so set `CASTLE_JAR` to the
jar your platform team provides, or build it here with `./mvnw -q package` and use
`castle-cli/target/castle.jar`. An organization's own `castle` command on the `PATH` works too. On
Windows, Claude Code needs Git Bash to run the skill's script.

In Claude Code:

```
/plugin marketplace add gennady73/castle
/plugin install castle@castle
```

### For everyone in a service repository

Commit this as `.claude/settings.json` in the repository:

```json
{
  "extraKnownMarketplaces": {
    "castle": {
      "source": { "source": "github", "repo": "gennady73/castle" }
    }
  },
  "enabledPlugins": {
    "castle@castle": true
  }
}
```

Claude Code adds the marketplace once a person trusts the folder. Each person still installs the plugin
once, with `claude plugin install castle@castle --scope project`. To install it on every machine without
that step, an administrator puts the same two keys in Claude Code's managed settings.

### Updates

The plugin has no version number, so each commit of this repository counts as a new version. Update with
`claude plugin update castle@castle`. To stay on one state, add the marketplace with a tag or branch, as
in `gennady73/castle#<tag>`.

## Change it

The skill is in [`skills/castle`](skills/castle/SKILL.md). `ClaudePluginTest` in `castle-cli` fails the
build when a control is missing from `references/findings.md` or when an example command has an option
the CLI doesn't know, so a CLI change and its instructions land together.

```sh
claude plugin validate .               # from the repository root
claude --plugin-dir ./claude-plugin    # try it without installing
```
