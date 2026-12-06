#!/usr/bin/env bash
set -Eeuo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ASSET_DIR="$ROOT_DIR/app/src/main/assets"
INPUT_ROOTFS="${NSUNR_RUNTIME_ROOTFS:-}"
MAX_ARCHIVE_BYTES=$((4 * 1024 * 1024 * 1024))
MAX_ROOTFS_BYTES=$((12 * 1024 * 1024 * 1024))

log() { printf '[runtime] %s\n' "$*"; }
fail() { printf '[runtime][ERROR] %s\n' "$*" >&2; exit 1; }

[[ -n "$INPUT_ROOTFS" && -d "$INPUT_ROOTFS" ]] || fail "Set NSUNR_RUNTIME_ROOTFS ke direktori payload yang sudah diaudit."
for tool in tar xz sha256sum readelf find du install awk grep stat python3 mktemp; do
    command -v "$tool" >/dev/null 2>&1 || fail "$tool tidak tersedia"
done

INPUT_ROOTFS="$(cd "$INPUT_ROOTFS" && pwd -P)"
[[ -f "$INPUT_ROOTFS/bin/box64" && -f "$INPUT_ROOTFS/bin/wine64" ]] ||
    fail "Payload sumber wajib memiliki bin/box64 dan bin/wine64."

WORK_DIR="$(mktemp -d)"
PACKAGED_ROOTFS="$WORK_DIR/rootfs"
TEMP_ARCHIVE=""
TEMP_CHECKSUM=""
TEMP_MANIFEST=""
cleanup() {
    rm -rf "$WORK_DIR"
    [[ -z "$TEMP_ARCHIVE" ]] || rm -f "$TEMP_ARCHIVE"
    [[ -z "$TEMP_CHECKSUM" ]] || rm -f "$TEMP_CHECKSUM"
    [[ -z "$TEMP_MANIFEST" ]] || rm -f "$TEMP_MANIFEST"
}
trap cleanup EXIT

# Resolve only symlinks whose final target remains inside the source root.
# Hardlinks are copied as independent files. The Android installer can then
# keep rejecting all link entries without making ordinary Wine layouts unusable.
log "Materialisasi payload: dereference symlink internal dan salin hardlink."
python3 "$ROOT_DIR/scripts/materialize_runtime.py" \
    --source "$INPUT_ROOTFS" \
    --destination "$PACKAGED_ROOTFS" \
    --max-entries 200000 \
    --max-bytes "$MAX_ROOTFS_BYTES"

[[ -f "$PACKAGED_ROOTFS/bin/box64" && -f "$PACKAGED_ROOTFS/bin/wine64" ]] ||
    fail "Payload hasil materialisasi kehilangan bin/box64 atau bin/wine64."

ROOTFS_BYTES="$(du -sb "$PACKAGED_ROOTFS" | awk '{print $1}')"
(( ROOTFS_BYTES <= MAX_ROOTFS_BYTES )) || fail "Payload mentah melebihi batas 12 GiB."

validate_android_elf() {
    local binary="$1" expected_machine="$2" header program_headers interpreter
    header="$(readelf -h "$binary" 2>/dev/null)" || fail "Bukan ELF valid: $binary"
    grep -q 'Class:.*ELF64' <<<"$header" || fail "ELF bukan 64-bit: $binary"
    grep -q 'Data:.*little endian' <<<"$header" || fail "ELF bukan little-endian: $binary"
    grep -q "Machine:.*$expected_machine" <<<"$header" ||
        fail "$binary bukan $expected_machine."

    program_headers="$(readelf -l "$binary" 2>/dev/null)" ||
        fail "Tidak dapat membaca program headers: $binary"
    interpreter="$(awk -F'[][]' '/Requesting program interpreter/ { sub(/^.*interpreter: /, "", $2); print $2 }' <<<"$program_headers")"
    if [[ -n "$interpreter" && "$interpreter" != "/system/bin/linker64" ]]; then
        fail "$binary memakai interpreter '$interpreter', bukan Android Bionic linker."
    fi
}

# Box64 is the native AArch64 Android host executable. Wine is the x86_64
# Android/Bionic guest loader and is executed through Box64.
validate_android_elf "$PACKAGED_ROOTFS/bin/box64" "AArch64"
validate_android_elf "$PACKAGED_ROOTFS/bin/wine64" "X86-64"

# Audit every ELF and its declared dependency closure after symlink flattening.
python3 "$ROOT_DIR/scripts/audit_runtime_elf.py" --rootfs "$PACKAGED_ROOTFS"

# Hash every payload file before archiving. The source tree must not be mutated
# during this step or archive creation; the manifest is the release identity.
log "Membuat manifest SHA-256 untuk seluruh file payload."
python3 "$ROOT_DIR/scripts/create_runtime_manifest.py" \
    --rootfs "$PACKAGED_ROOTFS" \
    --output "$WORK_DIR/rootfs.manifest.json" \
    --max-entries 200000 \
    --max-bytes "$MAX_ROOTFS_BYTES"

mkdir -p "$ASSET_DIR"
TEMP_ARCHIVE="$ASSET_DIR/rootfs_minimal.tar.xz.tmp"
FINAL_ARCHIVE="$ASSET_DIR/rootfs_minimal.tar.xz"
TEMP_CHECKSUM="$ASSET_DIR/rootfs_minimal.tar.xz.sha256.tmp"
FINAL_CHECKSUM="$ASSET_DIR/rootfs_minimal.tar.xz.sha256"
TEMP_MANIFEST="$ASSET_DIR/rootfs_minimal.manifest.json.tmp"
FINAL_MANIFEST="$ASSET_DIR/rootfs_minimal.manifest.json"

log "Membuat arsip dari payload lokal yang telah diaudit; tidak mengunduh rilis latest."
tar --format=posix -cJf "$TEMP_ARCHIVE" -C "$PACKAGED_ROOTFS" .
xz -t "$TEMP_ARCHIVE"
ARCHIVE_BYTES="$(stat -c '%s' "$TEMP_ARCHIVE")"
(( ARCHIVE_BYTES <= MAX_ARCHIVE_BYTES )) || fail "Arsip terkompresi melebihi batas 4 GiB."

install -m 0644 "$WORK_DIR/rootfs.manifest.json" "$TEMP_MANIFEST"
printf '%s  %s\n' "$(sha256sum "$TEMP_ARCHIVE" | awk '{print $1}')" "$(basename "$FINAL_ARCHIVE")" > "$TEMP_CHECKSUM"

mv -f "$TEMP_ARCHIVE" "$FINAL_ARCHIVE"
TEMP_ARCHIVE=""
mv -f "$TEMP_CHECKSUM" "$FINAL_CHECKSUM"
TEMP_CHECKSUM=""
mv -f "$TEMP_MANIFEST" "$FINAL_MANIFEST"
TEMP_MANIFEST=""

log "Arsip dibuat: $FINAL_ARCHIVE ($ARCHIVE_BYTES byte)"
log "Checksum dibuat: $FINAL_CHECKSUM"
log "Manifest file payload dibuat: $FINAL_MANIFEST"
log "Catatan: ELF Bionic belum membuktikan Wine/Box64 dapat menjalankan game; validasi perangkat tetap wajib."
