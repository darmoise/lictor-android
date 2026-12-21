#!/usr/bin/env bash
# Copies the protocol test vectors from a checkout of lictor-server and verifies the copy.
# Usage: scripts/sync-protocol.sh <path-to-lictor-server>
set -euo pipefail

if [ "$#" -ne 1 ]; then
  echo "usage: $0 <path-to-lictor-server>" >&2
  exit 2
fi

src="$1/protocol"
dst="$(cd "$(dirname "$0")/.." && pwd)/src/test/resources/protocol"

for f in test-vectors.json VERSION; do
  if [ ! -f "$src/$f" ]; then
    echo "missing $src/$f" >&2
    exit 1
  fi
done

mkdir -p "$dst"
cp "$src/test-vectors.json" "$dst/test-vectors.json"
cp "$src/VERSION" "$dst/VERSION"

for f in test-vectors.json VERSION; do
  cmp "$src/$f" "$dst/$f"
done

version="$(tr -d '[:space:]' < "$dst/VERSION")"
vectors_version="$(grep -o '"protocol_version"[[:space:]]*:[[:space:]]*[0-9]*' "$dst/test-vectors.json" | grep -o '[0-9]*$')"
if [ "$version" != "$vectors_version" ]; then
  echo "version mismatch: VERSION=$version, test-vectors.json protocol_version=$vectors_version" >&2
  exit 1
fi
echo "protocol files are in sync (protocol version $version)"
