# CI

`github-build.yml` is this repository's build workflow: `mvn verify` plus the example scenario,
with the diagram in the job summary. It lives here because the automation that opened this
change is not allowed to create workflow files. To enable it:

```sh
mkdir -p .github/workflows && git mv ci/github-build.yml .github/workflows/build.yml
```
