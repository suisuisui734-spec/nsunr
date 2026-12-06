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
for tool in tar xz sha256sum readelf find du install awk grep stat python3; do
    command -v "$tool" >/dev/null 2>&1 || fail "$tool tidak tersedia"
done

INPUT_ROOTFS="$(cd "$INPUT_ROOTFS" && pwd -P)"
[[ -f "$INPUT_ROOTFS/bin/box64" && -f "$INPUT_ROOTFS/bin/wine64" ]] ||
    fail "Payload wajib memiliki bin/box64 dan bin/wine64."

# Installer Android menolak symlink dan hardlink; paket harus mengikuti kontrak yang sama.
SYMLINK="$(find "$INPUT_ROOTFS" -type l -print -quit)"
[[ -z "$SYMLINK" ]] || fail "Symlink tidak didukung oleh installer: $SYMLINK"
HARDLINK="$(find "$INPUT_ROOTFS" -type f -links +1 -print -quit)"
[[ -z "$HARDLINK" ]] || fail "Hardlink tidak didukung oleh installer: $HARDLINK"

ROOTFS_BYTES="$(du -sb "$INPUT_ROOTFS" | awk '{print $1}')"
(( ROOTFS_BYTES <= MAX_ROOTFS_BYTES )) || fail "Payload mentah melebihi batas 12 GiB."

validate_android_elf() {
    local binary="$1" header program_headers interpreter
    header="$(readelf -h "$binary" 2>/dev/null)" || fail "Bukan ELF valid: $binary"
    grep -q 'Class:.*ELF64' <<<"$header" || fail "ELF bukan 64-bit: $binary"
    grep -q 'Machine:.*AArch64' <<<"$header" || fail "ELF bukan AArch64: $binary"

    program_headers="$(readelf -l "$binary" 2>/dev/null)" ||
        fail "Tidak dapat membaca program headers: $binary"
    interpreter="$(awk -F'[][]' '/Requesting program interpreter/ { sub(/^.*interpreter: /, "", $2); print $2 }' <<<"$program_headers")"
    if [[ -n "$interpreter" && "$interpreter" != "/system/bin/linker64" ]]; then
        fail "$binary memakai interpreter '$interpreter', bukan Android Bionic linker."
    fi
}

validate_android_elf "$INPUT_ROOTFS/bin/box64"
validate_android_elf "$INPUT_ROOTFS/bin/wine64"

# Audit every ELF and its declared dependency closure before packaging.
python3 "$ROOT_DIR/scripts/audit_runtime_elf.py" --rootfs "$INPUT_ROOTFS"

mkdir -p "$ASSET_DIR"
TEMP_ARCHIVE="$ASSET_DIR/rootfs_minimal.tar.xz.tmp"
FINAL_ARCHIVE="$ASSET_DIR/rootfs_minimal.tar.xz"
TEMP_CHECKSUM="$ASSET_DIR/rootfs_minimal.tar.xz.sha256.tmp"
FINAL_CHECKSUM="$ASSET_DIR/rootfs_minimal.tar.xz.sha256"
trap 'rm -f "$TEMP_ARCHIVE" "$TEMP_CHECKSUM"' EXIT

log "Membuat arsip dari payload lokal yang telah diaudit; tidak mengunduh rilis latest."
tar --format=posix -cJf "$TEMP_ARCHIVE" -C "$INPUT_ROOTFS" .
xz -t "$TEMP_ARCHIVE"
ARCHIVE_BYTES="$(stat -c '%s' "$TEMP_ARCHIVE")"
(( ARCHIVE_BYTES <= MAX_ARCHIVE_BYTES )) || fail "Arsip terkompresi melebihi batas 4 GiB."

mv -f "$TEMP_ARCHIVE" "$FINAL_ARCHIVE"
# Sidecar menyimpan checksum arsip dengan nama final agar mudah diverifikasi.
printf '%s  %s\n' "$(sha256sum "$FINAL_ARCHIVE" | awk '{print $1}')" "$(basename "$FINAL_ARCHIVE")" > "$TEMP_CHECKSUM"
mv -f "$TEMP_CHECKSUM" "$FINAL_CHECKSUM"
trap - EXIT

log "Arsip dibuat: $FINAL_ARCHIVE ($ARCHIVE_BYTES byte)"
log "Checksum dibuat: $FINAL_CHECKSUM"
log "Catatan: ELF Bionic belum membuktikan Wine/Box64 dapat menjalankan game; validasi perangkat tetap wajib."
