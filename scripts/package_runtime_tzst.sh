#!/usr/bin/env bash
set -Eeuo pipefail

ROOTFS="${1:-}"
OUTPUT_DIR="${2:-}"
MAX_BYTES=$((12 * 1024 * 1024 * 1024))
MAX_ARCHIVE_BYTES=$((4 * 1024 * 1024 * 1024))
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"

fail() { printf '[tzst][ERROR] %s\\n' "$*" >&2; exit 1; }
log() { printf '[tzst] %s\\n' "$*"; }

[[ -n "$ROOTFS" && -d "$ROOTFS" ]] || fail "Usage: $0 <prepared-rootfs> <output-directory>"
[[ -n "$OUTPUT_DIR" ]] || fail "Output directory is required."
for tool in tar zstd sha256sum find du stat mktemp install wc awk grep readelf python3; do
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

[[ -f "$ROOTFS/bin/box64" && -x "$ROOTFS/bin/box64" ]] ||
    fail "Missing executable bin/box64 (Android ARM64 host)."
[[ -f "$ROOTFS/bin/wine64" && -x "$ROOTFS/bin/wine64" ]] ||
    fail "Missing executable bin/wine64 (x86_64 Android/Bionic guest)."

validate_elf() {
    local binary="$1" machine="$2" header program_headers interpreter
    header="$(readelf -h "$binary" 2>/dev/null)" || fail "Invalid ELF: $binary"
    grep -q 'Class:.*ELF64' <<<"$header" || fail "$binary is not ELF64."
    grep -q 'Data:.*little endian' <<<"$header" || fail "$binary is not little-endian."
    grep -q "Machine:.*$machine" <<<"$header" || fail "$binary has unexpected machine; expected $machine."
    program_headers="$(readelf -l "$binary" 2>/dev/null)" || fail "Cannot inspect ELF program headers: $binary"
    interpreter="$(awk -F'[][]' '/Requesting program interpreter/ { sub(/^.*interpreter: /, "", $2); print $2 }' <<<"$program_headers")"
    if [[ -n "$interpreter" && "$interpreter" != "/system/bin/linker64" ]]; then
        fail "$binary uses non-Bionic interpreter: $interpreter"
    fi
}

validate_elf "$ROOTFS/bin/box64" "AArch64"
validate_elf "$ROOTFS/bin/wine64" "X86-64"

# Audit every ELF's ABI, interpreter, RPATH/RUNPATH and DT_NEEDED closure.
python3 "$ROOT_DIR/scripts/audit_runtime_elf.py" --rootfs "$ROOTFS"

TEMP_ARCHIVE="$(mktemp "$OUTPUT_DIR/.rootfs.XXXXXX.tzst")"
TEMP_CHECKSUM="$(mktemp "$OUTPUT_DIR/.rootfs.XXXXXX.sha256")"
TEMP_MANIFEST="$(mktemp "$OUTPUT_DIR/.rootfs.XXXXXX.manifest.json")"
cleanup() {
    rm -f "$TEMP_ARCHIVE" "$TEMP_CHECKSUM" "$TEMP_MANIFEST"
}
trap cleanup EXIT

# The manifest is generated from the exact tree being archived. The rootfs
# must remain immutable while this command and tar run.
python3 "$ROOT_DIR/scripts/create_runtime_manifest.py" \
    --rootfs "$ROOTFS" \
    --output "$TEMP_MANIFEST" \
    --max-entries 200000 \
    --max-bytes "$MAX_BYTES"

tar --sort=name --mtime='@0' --owner=0 --group=0 --numeric-owner \
    --format=posix -cf - -C "$ROOTFS" . |
    zstd --quiet --threads=0 --ultra -19 -o "$TEMP_ARCHIVE"

ARCHIVE_BYTES="$(stat -c '%s' "$TEMP_ARCHIVE")"
(( ARCHIVE_BYTES > 0 && ARCHIVE_BYTES <= MAX_ARCHIVE_BYTES )) ||
    fail "Compressed archive is empty or exceeds 4 GiB."
zstd --quiet --test "$TEMP_ARCHIVE"
printf '%s  %s\\n' "$(sha256sum "$TEMP_ARCHIVE" | awk '{print $1}')" "rootfs_minimal.tzst" > "$TEMP_CHECKSUM"

# Publish each artifact via same-filesystem atomic rename only after all
# validations and compression have succeeded.
install -m 0644 "$TEMP_ARCHIVE" "$OUTPUT_DIR/.rootfs_minimal.tzst.new"
install -m 0644 "$TEMP_CHECKSUM" "$OUTPUT_DIR/.rootfs_minimal.tzst.sha256.new"
install -m 0644 "$TEMP_MANIFEST" "$OUTPUT_DIR/.rootfs_minimal.manifest.json.new"
mv -f "$OUTPUT_DIR/.rootfs_minimal.tzst.new" "$OUTPUT_DIR/rootfs_minimal.tzst"
mv -f "$OUTPUT_DIR/.rootfs_minimal.tzst.sha256.new" "$OUTPUT_DIR/rootfs_minimal.tzst.sha256"
mv -f "$OUTPUT_DIR/.rootfs_minimal.manifest.json.new" "$OUTPUT_DIR/rootfs_minimal.manifest.json"

log "archive: $OUTPUT_DIR/rootfs_minimal.tzst ($ARCHIVE_BYTES bytes)"
log "checksum: $OUTPUT_DIR/rootfs_minimal.tzst.sha256"
log "manifest: $OUTPUT_DIR/rootfs_minimal.manifest.json"
log "Static ABI/dependency preflight passed; device execution remains unverified."
