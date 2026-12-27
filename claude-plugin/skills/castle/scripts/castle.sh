#!/usr/bin/env bash
# Runs the Castle CLI from wherever this machine has it. Looks, in order, at:
#   1. $CASTLE_JAR           an explicit path to castle.jar
#   2. castle on the PATH    an organization's own install
#   3. castle-cli/target/    a build inside a checkout of the castle repository
# A castle.jar committed to the current repository is never used: it could be anyone's code.
set -u

fail() {
  echo "castle.sh: $1" >&2
  exit 127
}

if [ -n "${CASTLE_JAR:-}" ]; then
  [ -f "$CASTLE_JAR" ] || fail "CASTLE_JAR is set to '$CASTLE_JAR', which does not exist"
  jar=$CASTLE_JAR
elif command -v castle >/dev/null 2>&1; then
  exec castle "$@"
else
  root=$(git rev-parse --show-toplevel 2>/dev/null) || root=.
  jar=$root/castle-cli/target/castle.jar
  [ -f "$jar" ] && [ -f "$root/castle-core/src/main/resources/castle/controls.yaml" ] ||
    fail "Castle CLI not found. Set CASTLE_JAR to the castle.jar your platform team provides, or build it from https://github.com/gennady73/castle with './mvnw -q package' (castle-cli/target/castle.jar)"
fi

java=${JAVA_HOME:+$JAVA_HOME/bin/}java
command -v "$java" >/dev/null 2>&1 || fail "Java not found. Castle needs Java 21 or newer"
exec "$java" -jar "$jar" "$@"
