#!/usr/bin/env bash
set -Eeuo pipefail

ROOTFS="${1:-}"
OUTPUT_DIR="${2:-}"
MAX_BYTES=$((12 * 1024 * 1024 * 1024))

fail() { printf '[tzst][ERROR] %s\n' "$*" >&2; exit 1; }

[[ -n "$ROOTFS" && -d "$ROOTFS" ]] || fail "Usage: $0 <prepared-rootfs> <output-directory>"
[[ -n "$OUTPUT_DIR" ]] || fail "Output directory is required."
for tool in tar zstd sha256sum find du stat mktemp install wc awk grep; do
    command -v "$tool" >/dev/null 2>&1 || fail "$tool is required."
done

ROOTFS="$(cd "$ROOTFS" && pwd -P)"
mkdir -p "$OUTPUT_DIR"
OUTPUT_DIR="$(cd "$OUTPUT_DIR" && pwd -P)"
[[ "$OUTPUT_DIR" != "$ROOTFS" && "$OUTPUT_DIR" != "$ROOTFS/"* ]] ||
    fail "Output directory must be outside the runtime root."

ENTRY_COUNT="$(find "$ROOTFS" -mindepth 1 -printf '.' | wc -c)"
(( ENTRY_COUNT <= 200000 )) || fail "Runtime has more than 200,000 entries."
ROOT_BYTES="$(du -sb "$ROOTFS" | awk '{print $1}')"
(( ROOT_BYTES <= MAX_BYTES )) || fail "Runtime exceeds 12 GiB."

# Refuse links and special files: the Android extractor accepts regular files
# and directories only, avoiding link traversal and ambiguous link semantics.
if find "$ROOTFS" -mindepth 1 ! -type f ! -type d -print -quit | grep -q .; then
    fail "Runtime contains a symlink or unsupported special file."
fi

ARCHIVE="$OUTPUT_DIR/rootfs_minimal.tzst"
CHECKSUM="$OUTPUT_DIR/rootfs_minimal.tzst.sha256"
TEMP_ARCHIVE="$(mktemp "$OUTPUT_DIR/.rootfs.XXXXXX.tzst")"
TEMP_CHECKSUM="$(mktemp "$OUTPUT_DIR/.rootfs.XXXXXX.sha256")"
cleanup() {
    rm -f "$TEMP_ARCHIVE" "$TEMP_CHECKSUM"
}
trap cleanup EXIT

tar --sort=name --mtime='@0' --owner=0 --group=0 --numeric-owner \
    --format=posix -cf - -C "$ROOTFS" . |
    zstd --quiet --threads=0 --ultra -19 -o "$TEMP_ARCHIVE"

ARCHIVE_BYTES="$(stat -c '%s' "$TEMP_ARCHIVE")"
(( ARCHIVE_BYTES > 0 && ARCHIVE_BYTES <= 4 * 1024 * 1024 * 1024 )) ||
    fail "Compressed archive is empty or exceeds 4 GiB."
zstd --quiet --test "$TEMP_ARCHIVE"
printf '%s  %s\n' "$(sha256sum "$TEMP_ARCHIVE" | awk '{print $1}')" "$(basename "$ARCHIVE")" > "$TEMP_CHECKSUM"
install -m 0644 "$TEMP_ARCHIVE" "$ARCHIVE"
install -m 0644 "$TEMP_CHECKSUM" "$CHECKSUM"

printf '[tzst] archive: %s (%s bytes)\n' "$ARCHIVE" "$ARCHIVE_BYTES"
printf '[tzst] checksum: %s\n' "$CHECKSUM"
