#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out="$(mktemp -d)"
trap 'rm -rf -- "$out"' EXIT
dot=app/src/main/java/com/rosan/ruto/dot
javac -d "$out" "$dot/DotSnapshotServer.java" "$dot/DotBoxProjection.java" dot-tests/*.java
java -cp "$out" DotSnapshotServerTest
java -cp "$out" com.rosan.ruto.dot.DotBoxProjectionTest
