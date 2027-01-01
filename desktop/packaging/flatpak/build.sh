#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/../../.."
id=com.sammykins.Shelfskip
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
out=$PWD/desktop/target/packages

flatpak remote-add --user --if-not-exists flathub https://dl.flathub.org/repo/flathub.flatpakrepo
flatpak install --user --noninteractive -y flathub \
    org.gnome.Platform//50 org.gnome.Sdk//50 org.freedesktop.Sdk.Extension.rust-stable//25.08

# Use only the committed Actions checkout. No host binaries, caches or edits enter the app.
mkdir -p "$work/source" "$out"
git archive HEAD -- desktop rust assets/cue assets/launcher tear/models/desktop LICENSE | tar -x -C "$work/source"
cp "$work/source/desktop/packaging/flatpak/$id.yaml" "$work/"
flatpak-builder --user --arch=x86_64 --default-branch=preview \
    --state-dir="$work/state" --repo="$work/repo" "$work/build" "$work/$id.yaml"

name=Shelfskip-linux-x86_64.flatpak
flatpak build-bundle --arch=x86_64 --runtime-repo=https://dl.flathub.org/repo/flathub.flatpakrepo \
    "$work/repo" "$out/$name" "$id" preview
(cd "$out"; sha256sum "$name" > "$name.sha256")
