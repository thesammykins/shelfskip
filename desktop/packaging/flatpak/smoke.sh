#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/../../target/packages"
id=com.sammykins.Shelfskip
name=Shelfskip-linux-x86_64.flatpak
sha256sum -c "$name.sha256"

# Use a disposable installation, so this cannot replace or remove an installed preview.
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
export FLATPAK_USER_DIR="$work/flatpak"
flatpak remote-add --user --if-not-exists flathub https://dl.flathub.org/repo/flathub.flatpakrepo
flatpak install --user --noninteractive -y flathub org.gnome.Platform//50
flatpak install --user --noninteractive -y "./$name"
ref="$id//preview"
location=$(flatpak info --user --show-location "$ref")
desktop-file-validate "$location/files/share/applications/$id.desktop"
test -s "$location/files/share/icons/hicolor/scalable/apps/$id.svg"
test -s "$location/files/lib/shelfskip/libmpv.so.2"
flatpak run --user "$ref" --check-mpv
# The player must load the bundled FFmpeg, which has the Dolby Vision filter.
flatpak run --user --command=sh "$ref" -c '
    filters=$(ldd /app/lib/libmpv.so.2 | sed -n "s/.*libavfilter[^>]*=> \([^ ]*\).*/\1/p")
    case $filters in /app/lib/*) ;; *) echo "Wrong FFmpeg: $filters"; exit 1 ;; esac
    if ldd /app/lib/libmpv.so.2 "$filters" | grep "not found"; then exit 1; fi
    grep -q libplacebo "$filters"'
