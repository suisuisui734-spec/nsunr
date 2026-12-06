#!/usr/bin/env bash
set -Eeuo pipefail
ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ASSET_DIR="$ROOT_DIR/app/src/main/assets"
WORK_DIR="$ROOT_DIR/.runtime-work"
ROOTFS="$WORK_DIR/rootfs"
mkdir -p "$ASSET_DIR" "$WORK_DIR" "$ROOTFS"
log() { printf '[runtime] %s\n' "$*"; }
fail() { printf '[runtime][ERROR] %s\n' "$*" >&2; exit 1; }
for tool in curl jq tar xz unzip; do command -v "$tool" >/dev/null || fail "$tool tidak tersedia"; done

fetch_asset() {
    local repo="$1" pattern="$2" output="$3" metadata url
    metadata="$(curl --fail --location --retry 3 --retry-all-errors "https://api.github.com/repos/$repo/releases/latest")"
    url="$(jq -r --arg p "$pattern" '.assets[] | select(.name | test($p; "i")) | .browser_download_url' <<<"$metadata" | head -n1)"
    [[ -n "$url" && "$url" != null ]] || fail "Asset ARM64 cocok tidak ditemukan pada $repo (pattern: $pattern)"
    log "Fetch $repo: $url"
    curl --fail --location --retry 3 --retry-all-errors -C - "$url" -o "$output"
    [[ -s "$output" ]] || fail "File unduhan kosong: $output"
}
extract() {
    local archive="$1" target="$2"
    mkdir -p "$target"
    case "$archive" in
        *.zip) unzip -q "$archive" -d "$target" ;;
        *.tar.xz|*.txz) tar -xJf "$archive" -C "$target" ;;
        *.tar.gz|*.tgz) tar -xzf "$archive" -C "$target" ;;
        *) fail "Format arsip tidak didukung: $archive" ;;
    esac
}
fetch_asset "${BOX64_RELEASE_REPO:-ptitSeb/box64}" "${BOX64_ASSET_PATTERN:-.*(android|arm64|aarch64).*\\.(tar\\.xz|tar\\.gz|zip)}" "$WORK_DIR/box64.archive"
fetch_asset "${WINE_RELEASE_REPO:-Kron4ek/Wine-Builds}" "${WINE_ASSET_PATTERN:-.*(arm64|aarch64).*\\.(tar\\.xz|tar\\.gz|txz)}" "$WORK_DIR/wine.archive"
fetch_asset "${DXVK_SAREK_RELEASE_REPO:-Kron4ek/DXVK-Sarek}" "${DXVK_ASSET_PATTERN:-.*(arm64|aarch64).*\\.(tar\\.xz|tar\\.gz|zip)}" "$WORK_DIR/dxvk.archive"
extract "$WORK_DIR/box64.archive" "$ROOTFS"
extract "$WORK_DIR/wine.archive" "$ROOTFS"
extract "$WORK_DIR/dxvk.archive" "$WORK_DIR/dxvk"
BOX64="$(find "$ROOTFS" -type f -name box64 -print -quit)"
WINE="$(find "$ROOTFS" -type f -name wine64 -print -quit)"
[[ -n "$BOX64" ]] || fail "Binary box64 tidak ditemukan"
[[ -n "$WINE" ]] || fail "Binary wine64 tidak ditemukan"
mkdir -p "$ROOTFS/bin" "$ROOTFS/drive_c/game" "$ROOTFS/tmp"
install -m 0755 "$BOX64" "$ROOTFS/bin/box64"
install -m 0755 "$WINE" "$ROOTFS/bin/wine64"
find "$WORK_DIR/dxvk" -type f \( -iname d3d9.dll -o -iname d3d11.dll -o -iname dxgi.dll \) -print0 |
while IFS= read -r -d '' dll; do
    mkdir -p "$ROOTFS/drive_c/windows/system32"
    install -m 0644 "$dll" "$ROOTFS/drive_c/windows/system32/$(basename "$dll")"
done
tar -cJf "$ASSET_DIR/rootfs_minimal.tar.xz" -C "$ROOTFS" .
xz -t "$ASSET_DIR/rootfs_minimal.tar.xz"
log "Runtime archive selesai dibuat."
