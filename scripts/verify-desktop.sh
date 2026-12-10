#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
while read -r expected path; do
  actual=$(git hash-object "$path")
  test "$actual" = "$expected" || { echo "Desktop source drift: $path"; exit 1; }
done < core/DESKTOP_BLOBS
echo "Pinned desktop Rust modules match source blob IDs."
