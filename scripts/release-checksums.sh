#!/usr/bin/env bash
# Generate or verify a SHA256SUMS file for a directory of release artifacts.
#
# Usage:
#   scripts/release-checksums.sh generate <directory>
#   scripts/release-checksums.sh verify   <directory>
#
# `generate` writes <directory>/SHA256SUMS covering every regular file in the
# directory except SHA256SUMS itself, sorted by file name for stable output.
# `verify` recomputes digests and fails on any mismatch or missing entry.
#
# CI already produces SHA256SUMS for Android and desktop artifacts; this
# script gives contributors and testers the same procedure locally.

set -euo pipefail

usage() {
  echo "Usage: $0 generate|verify <directory>" >&2
  exit 2
}

[[ $# -eq 2 ]] || usage
MODE="$1"
DIR="$2"

case "$MODE" in
  generate | verify) ;;
  *) usage ;;
esac

[[ -d "$DIR" ]] || { echo "error: '$DIR' is not a directory" >&2; exit 1; }

SUMS="$DIR/SHA256SUMS"

generate() {
  (
    cd "$DIR"
    mapfile -d '' -t FILES < <(
      find . -maxdepth 1 -type f ! -name 'SHA256SUMS' -print0 | sort -z
    )
    if [[ ${#FILES[@]} -eq 0 ]]; then
      echo "error: no artifact files found in $DIR" >&2
      exit 1
    fi
    sha256sum -- "${FILES[@]}" >SHA256SUMS
    # sha256sum prints './name'; normalize to bare names like CI does.
    sed -i 's| \./| |' SHA256SUMS
  )
  echo "Wrote $SUMS ($(wc -l <"$SUMS") file(s))"
}

verify() {
  [[ -f "$SUMS" ]] || { echo "error: $SUMS not found; run generate first" >&2; exit 1; }
  (
    cd "$DIR"
    sha256sum --check --strict SHA256SUMS
    # Every artifact must be listed, not only the listed ones matching.
    UNLISTED="$(
      comm -23 \
        <(find . -maxdepth 1 -type f ! -name 'SHA256SUMS' -printf '%f\n' | sort) \
        <(awk '{print $2}' SHA256SUMS | sort)
    )"
    if [[ -n "$UNLISTED" ]]; then
      echo "error: files present but missing from SHA256SUMS:" >&2
      echo "$UNLISTED" >&2
      exit 1
    fi
  )
  echo "All digests verified."
}

case "$MODE" in
  generate) generate ;;
  verify) verify ;;
esac
