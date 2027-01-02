# Manual public desktop release operator (unreleased)

`desktop-release.py` is separate from the [private preview packager](README.md).
It does not build, sign,
notarize, collect sources, create tags, change repository settings, replace assets
or submit store manifests. No automation is connected to CI. The owner must
separately approve each real operation. Requires Python 3.9+ and authenticated
`gh` for writes; signed-out verification uses Python HTTPS without credentials.

Only `thesammykins/shelfskip` is supported. Android `build-629` must already be
latest and remain latest. Both create and publish explicitly send
`make_latest: "false"`. An existing public `desktop-v0.x.y` tag must resolve
exactly to the reviewed 64-character lowercase commit. Lightweight and annotated
tags are supported; no GPG account or tag signature is required. Preview versions
are rejected. Coordinate exclusive release access: GitHub has no
transaction covering tag, metadata and asset changes. Stop if anyone edits these
while operating. The script never repairs or rolls back shared state.

## Sign the Mac package

Use the reviewed ZIP from the matched build. Run preflight first on an Apple silicon Mac:

```sh
python3 desktop/packaging/sign-macos.py "$ZIP" --version "$VERSION" --sha256 "$REVIEWED_SHA256"
security find-identity -v -p codesigning
```

Select the approved Developer ID Application fingerprint and set `APPLE_TEAM_ID`.
Use the signing host's existing `notarytool` keychain profile, or omit `--profile`
on an Amp signing host with the connected team key. Never copy a private key
into this checkout. Only after signing and Apple submission are authorized:

```sh
python3 desktop/packaging/sign-macos.py "$ZIP" --version "$VERSION" --sha256 "$REVIEWED_SHA256" \
  --identity "$FINGERPRINT" --submit --profile "$PROFILE"
```

Keep the submission ID and final hash. On an interrupted submission check
`xcrun notarytool history --keychain-profile "$PROFILE"` before retrying.
Verify the stapled ZIP on a separate machine without signing credentials.
Run `Shelfskip.app/Contents/MacOS/shelfskip --check-mpv`, launch normally,
then check playback, artwork, restart and Resume. Follow the [MSI instructions](README.md#build-and-verify-the-msi)
on a Windows signing host and a separate standard-user test account.

## Reviewed inputs

Keep a manifest outside the asset directory. That directory must contain exactly
these six non-symlink files, with the same stable version everywhere:

```text
Shelfskip-0.1.6-windows-x64.msi
Shelfskip-0.1.6-macos-arm64-notarized.zip
shelfskip_0.1.6_amd64.deb
Shelfskip-0.1.6-linux-x86_64.flatpak
Shelfskip-0.1.6-corresponding-sources.tar.xz
Shelfskip-0.1.6-NOTICES.txt
```

Windows is a signed modern MSI, **not** the unsigned NSIS preview or a renamed
EXE. The Mac ZIP must contain the owner's signed, notarized distribution.
The source archive must contain complete corresponding sources, patches and
build scripts for **all four exact binaries**, including bundled dependencies.
Notices alone or upstream links do not suffice. No extra checksum files are
uploaded: the reviewed manifest is the hash authority, retained with evidence.

Manifest JSON (replace the illustrative revision, timestamp, hashes and sizes):

```json
{
  "schema": 1,
  "repository": "thesammykins/shelfskip",
  "version": "0.1.6",
  "tag": "desktop-v0.1.6",
  "revision": "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
  "notes": "Owner-reviewed public release notes and installation guidance.",
  "assets": {
    "Shelfskip-0.1.6-windows-x64.msi": {"sha256": "REPLACE", "size": 1},
    "Shelfskip-0.1.6-macos-arm64-notarized.zip": {"sha256": "REPLACE", "size": 1},
    "shelfskip_0.1.6_amd64.deb": {"sha256": "REPLACE", "size": 1},
    "Shelfskip-0.1.6-linux-x86_64.flatpak": {"sha256": "REPLACE", "size": 1},
    "Shelfskip-0.1.6-corresponding-sources.tar.xz": {"sha256": "REPLACE", "size": 1},
    "Shelfskip-0.1.6-NOTICES.txt": {"sha256": "REPLACE", "size": 1}
  },
  "review": {
    "reviewer": "Named release owner",
    "reviewed_at": "2027-01-01T12:00:00Z",
    "matched_revision": true,
    "windows_signed": true,
    "macos_notarized": true,
    "corresponding_sources_complete": true,
    "notices_reviewed": true,
    "public_distribution_approved": true
  }
}
```

The attestations require external signing, provenance, installation and licence
review; this script checks bytes, not those claims. Review expires after seven
days (at most five minutes of future clock skew). Any byte change, including to
the manifest, needs a new review and approval hash. Never put credentials in
inputs, notes or logs. The manifest is not uploaded automatically.

## Separate operator commands

Run from the checkout root. Defaults are **offline local-only dry runs**: they
rehash inputs but do not validate GitHub state. Keep output as review evidence.

```sh
python3 desktop/packaging/desktop-release.py stage --manifest /path/review.json --assets /path/assets
python3 desktop/packaging/desktop-release.py publish --manifest /path/review.json --assets /path/assets
```

After independent approval, substitute the printed manifest SHA-256 for `HASH`:

```sh
python3 desktop/packaging/desktop-release.py stage --manifest /path/review.json --assets /path/assets --execute --approve stage:HASH
```

This creates only a draft, refuses any existing release for that tag (including
drafts found by authenticated paginated listing), uploads by release ID without
clobbering and re-downloads the draft assets through authenticated `gh`
to compare hashes. **Stop and review the draft independently.** Then, only with
separate publication approval:

```sh
python3 desktop/packaging/desktop-release.py publish --manifest /path/review.json --assets /path/assets --execute --approve publish:HASH
```

The release body includes every asset's reviewed SHA-256. Publication rechecks
the tag, exact metadata, exact remote asset set and all
draft hashes first. It publishes with `make_latest=false`, then checks signed-out
API access and exact versioned downloads against the original reviewed hashes.
No credential, proxy or cookie is used for that check. GitHub/CDN availability or
anonymous rate limits can fail **after** successful publication; the script does
not retry a write or unpublish. Inspect state and rerun only the read-only check:

```sh
python3 desktop/packaging/desktop-release.py verify-downloads --manifest /path/review.json --assets /path/assets --online
```

Interrupted staging can leave a partial draft; resolve it manually after review,
never rerun expecting replacement or automatic resume. A missing tag is never
created, and Android latest is never changed or repaired. No release is ready
solely because this script exits successfully: retain owner approval, tested
revision, signing/notarization evidence, source audit and signed-out hash output.
