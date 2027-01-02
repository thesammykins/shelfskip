#!/usr/bin/env python3
"""Manual, fail-closed desktop release operator. No build or signing operations."""

import argparse
import datetime as dt
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import urllib.error
import urllib.parse
import urllib.request


REPO = "thesammykins/shelfskip"
ANDROID = "build-629"
API = f"repos/{REPO}"
ASSERTIONS = {
    "matched_revision",
    "windows_signed",
    "macos_notarized",
    "corresponding_sources_complete",
    "notices_reviewed",
    "public_distribution_approved",
}


def require(condition, message):
    if not condition:
        raise ValueError(message)


def exact_keys(value, keys, label):
    require(isinstance(value, dict) and set(value) == set(keys), f"Invalid {label} fields")


def unique_object(pairs):
    result = {}
    for key, value in pairs:
        require(key not in result, f"Duplicate JSON key: {key}")
        result[key] = value
    return result


def expected_names(version):
    return {
        f"Shelfskip-{version}-windows-x64.msi",
        f"Shelfskip-{version}-macos-arm64-notarized.zip",
        f"shelfskip_{version}_amd64.deb",
        f"Shelfskip-{version}-linux-x86_64.flatpak",
        f"Shelfskip-{version}-corresponding-sources.tar.xz",
        f"Shelfskip-{version}-NOTICES.txt",
    }


def hash_stream(stream, expected_size):
    digest = hashlib.sha256()
    size = 0
    while True:
        chunk = stream.read(1024 * 1024)
        if not chunk:
            break
        size += len(chunk)
        require(size <= expected_size, "Asset exceeds reviewed size")
        digest.update(chunk)
    require(size == expected_size, "Asset size differs from review")
    return digest.hexdigest()


def validate_file(path, entry):
    require(path.is_file() and not path.is_symlink(), f"Not a regular non-symlink file: {path.name}")
    with path.open("rb") as stream:
        require(hash_stream(stream, entry["size"]) == entry["sha256"], f"Hash mismatch: {path.name}")


def load_review(path, directory):
    raw = path.read_bytes()
    review = json.loads(raw, object_pairs_hook=unique_object)
    exact_keys(review, {"schema", "repository", "version", "tag", "revision", "notes", "assets", "review"}, "manifest")
    require(type(review["schema"]) is int and review["schema"] == 1, "Unsupported schema")
    require(review["repository"] == REPO, "Only the approved public repository is supported")
    version = review["version"]
    require(isinstance(version, str) and re.fullmatch(r"0\.[1-9][0-9]*\.(?:0|[1-9][0-9]*)", version), "Expected stable 0.x.y desktop version, not a preview")
    require(review["tag"] == f"desktop-v{version}", "Expected desktop-v<version> tag")
    require(isinstance(review["revision"], str) and re.fullmatch(r"[0-9a-f]{64}", review["revision"]), "A full 64-character lowercase Git revision is required")
    require(isinstance(review["notes"], str) and 0 < len(review["notes"]) <= 10000, "Reviewed release notes required")
    exact_keys(review["assets"], expected_names(version), "asset allowlist")
    for entry in review["assets"].values():
        exact_keys(entry, {"sha256", "size"}, "asset")
        require(isinstance(entry["sha256"], str) and re.fullmatch(r"[0-9a-f]{64}", entry["sha256"]), "Invalid SHA-256")
        require(type(entry["size"]) is int and entry["size"] > 0, "Positive asset size required")
    attestation = review["review"]
    exact_keys(attestation, ASSERTIONS | {"reviewer", "reviewed_at"}, "attestation")
    require(isinstance(attestation["reviewer"], str) and attestation["reviewer"].strip(), "Named reviewer required")
    require(all(attestation[key] is True for key in ASSERTIONS), "Every review assertion must be true")
    require(isinstance(attestation["reviewed_at"], str), "Review time required")
    reviewed = dt.datetime.fromisoformat(attestation["reviewed_at"].replace("Z", "+00:00"))
    require(reviewed.tzinfo is not None, "Review time must include timezone")
    age = dt.datetime.now(dt.timezone.utc) - reviewed
    require(dt.timedelta(minutes=-5) <= age <= dt.timedelta(days=7), "Review expired or in the future; obtain fresh review")
    require(directory.is_dir() and not directory.is_symlink(), "Asset directory required")
    require({p.name for p in directory.iterdir()} == set(review["assets"]), "Missing or extra local assets")
    for name, entry in review["assets"].items():
        validate_file(directory / name, entry)
    return review, hashlib.sha256(raw).hexdigest()


def gh_json(endpoint, method="GET", payload=None):
    # Existing gh authentication only. Never print subprocess output on failure.
    command = ["gh", "api", "--hostname", "github.com", "--method", method, endpoint]
    if payload is not None:
        command += ["--input", "-"]
    result = subprocess.run(command, input=None if payload is None else json.dumps(payload).encode(), capture_output=True, check=False)
    require(result.returncode == 0, f"GitHub {method} failed; inspect remote state before retrying")
    return json.loads(result.stdout)


class PublicRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        parsed = urllib.parse.urlsplit(newurl)
        require(parsed.scheme == "https" and parsed.hostname in {
            "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com",
        } and not parsed.username and not parsed.password and parsed.port in (None, 443), "Unexpected public download redirect")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def public_open(url):
    # No gh, token, netrc, cookies, environment proxy or Authorization header.
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}), PublicRedirect())
    request = urllib.request.Request(url, headers={"User-Agent": "Shelfskip-desktop-release-review", "Accept": "application/octet-stream" if "/releases/download/" in url else "application/vnd.github+json"})
    return opener.open(request, timeout=60)


def public_json(endpoint):
    with public_open(f"https://api.github.com/{endpoint}") as response:
        return json.load(response)


def android_release(getter):
    latest = getter(f"{API}/releases/latest")
    require(latest["tag_name"] == ANDROID and not latest["draft"] and not latest["prerelease"], "Android build-629 must remain latest")
    assets = {a['name']: (a['id'], a['digest']) for a in latest['assets'] if a['state'] == 'uploaded'}
    require(assets.get('shelfskip.apk') == (983243696, 'sha256:5eb9e77065eb729804eba28b34969d1e30573d3aa58a45e1855c6b699c3d8eb0')
            and assets.get('SHA256SUMS') == (983243687, 'sha256:2917140071ab2d31ce7fe6feefb6e6fa6867ee0ffd3013d8f4e8bae3bf759a7a'),
            'Android updater assets changed')
    return latest['id']


def context(review, getter):
    repo = getter(API)
    require(repo["full_name"] == REPO and repo["private"] is False, "Repository must be the approved public repository")
    latest_id = android_release(getter)
    ref = getter(f"{API}/git/ref/tags/{review['tag']}")
    require(ref["ref"] == f"refs/tags/{review['tag']}", "Existing exact desktop tag required")
    target = ref["object"]
    for _ in range(8):
        if target["type"] != "tag":
            break
        target = getter(f"{API}/git/tags/{target['sha']}")["object"]
    require(target["type"] == "commit" and target["sha"] == review["revision"], "Tag does not identify the reviewed full revision")
    commit = getter(f"{API}/commits/{review['revision']}")
    require(commit["sha"] == review["revision"], "Reviewed revision is not publicly available")
    return latest_id


def body(review, digest):
    sums = "\n".join(f"{entry['sha256']}  {name}" for name, entry in sorted(review["assets"].items()))
    return f"{review['notes']}\n\nCorresponding sources and notices are attached.\nRevision: {review['revision']}\nReviewed manifest SHA-256: {digest}\n\n### Asset SHA-256 checksums\n\n```text\n{sums}\n```\n"


def find_release(tag):
    # Authenticated listing includes drafts; GET releases/tags does not promise that.
    matches = []
    for page in range(1, 101):
        batch = gh_json(f"{API}/releases?per_page=100&page={page}")
        require(isinstance(batch, list), "Invalid release list")
        matches.extend(release for release in batch if release["tag_name"] == tag)
        if len(batch) < 100:
            require(len(matches) <= 1, "Duplicate releases for tag")
            return gh_json(f"{API}/releases/{matches[0]['id']}") if matches else None
    raise ValueError("Release listing did not finish; refusing an incomplete draft search")


def asset_list(release_id, getter):
    assets = []
    for page in range(1, 11):
        batch = getter(f"{API}/releases/{release_id}/assets?per_page=100&page={page}")
        require(isinstance(batch, list), "Invalid asset list")
        assets.extend(batch)
        if len(batch) < 100:
            return assets
    raise ValueError("Too many release assets")


def check_release(review, digest, release, draft):
    require(release["tag_name"] == review["tag"] and release["draft"] is draft and release["prerelease"] is False, "Wrong release tag or state")
    require(release["target_commitish"] == review["revision"], "Release target differs from review")
    require(release["name"] == f"Shelfskip desktop {review['version']}" and release["body"] == body(review, digest), "Release metadata differs from reviewed draft")


def check_assets(review, release, getter, anonymous=False):
    assets = asset_list(release["id"], getter)
    require(len(assets) == len(review["assets"]) and {a["name"] for a in assets} == set(review["assets"]), "Missing, duplicate or extra remote assets")
    for asset in assets:
        name = asset["name"]
        entry = review["assets"][name]
        require(asset["state"] == "uploaded" and asset["size"] == entry["size"], f"Incomplete or stale asset: {name}")
        require(asset.get('label') in (None, ''), 'Unexpected asset label')
        if anonymous:
            expected_url = f"https://github.com/{REPO}/releases/download/{review['tag']}/{name}"
            require(asset["browser_download_url"] == expected_url, "Unexpected asset URL")
            with public_open(expected_url) as stream:
                actual = hash_stream(stream, entry["size"])
        else:
            process = subprocess.Popen(["gh", "api", "--allow-escape-sequences", "--hostname", "github.com", "-H", "Accept: application/octet-stream", f"{API}/releases/assets/{asset['id']}"], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
            try:
                actual = hash_stream(process.stdout, entry["size"])
                status = process.wait(timeout=60)
            except BaseException:
                if process.poll() is None:
                    process.terminate()
                process.wait()
                raise
            finally:
                process.stdout.close()
            require(status == 0, "Draft asset download failed")
        require(actual == entry["sha256"], f"Downloaded hash mismatch: {name}")
        print(f"Verified {'signed-out' if anonymous else 'draft'}: {name} {actual}")


def latest_unchanged(latest_id, getter):
    require(android_release(getter) == latest_id, "STOP: Android latest changed; do not retry or change settings")


def verify_public(review, digest):
    latest_id = context(review, public_json)
    release = public_json(f"{API}/releases/tags/{review['tag']}")
    check_release(review, digest, release, False)
    check_assets(review, release, public_json, anonymous=True)
    latest_unchanged(latest_id, public_json)
    print("Signed-out exact downloads match review; Android build-629 remains latest.")


def operate(args):
    review, digest = load_review(args.manifest, args.assets)
    print(f"Reviewed manifest SHA-256: {digest}")
    require(not args.execute or args.command != "verify-downloads", "verify-downloads is read-only; use --online")
    require(not args.online or args.command == "verify-downloads", "--online is only for signed-out verification")
    require(args.approve is None or args.execute, "--approve requires --execute")
    if not args.execute and not args.online:
        print(f"DRY RUN (local only): {args.command} {REPO} {review['tag']} at {review['revision']}")
        print("Would verify public repository, exact existing tag, full revision and Android build-629 latest.")
        print("Would reject existing releases when staging; reject changed metadata/assets when publishing.")
        print("Stage: create DRAFT with make_latest=false and upload only the six reviewed files.")
        print("Publish: re-download draft hashes, separately publish make_latest=false, then verify signed-out downloads.")
        print("No remote checks performed, no GitHub calls or writes; signing and compliance are reviewer attestations.")
        return
    if args.command == "verify-downloads":
        verify_public(review, digest)
        return
    require(args.approve == f"{args.command}:{digest}", "Explicit command-specific approval must match the reviewed manifest hash")
    # Force gh to the public GitHub host, with no enterprise host or debug trace override.
    require(not os.environ.get("GH_DEBUG"), "Unset GH_DEBUG before using credentials")
    latest_id = context(review, gh_json)
    release = find_release(review["tag"])
    if args.command == "stage":
        require(release is None, "Release already exists; inspect manually, never overwrite or resume automatically")
        release = gh_json(f"{API}/releases", "POST", {
            "tag_name": review["tag"], "target_commitish": review["revision"],
            "name": f"Shelfskip desktop {review['version']}", "body": body(review, digest),
            "draft": True, "prerelease": False, "make_latest": "false",
        })
        check_release(review, digest, release, True)
        endpoint = f"{API}/releases/{release['id']}"
        for name, entry in review["assets"].items():
            with tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp) / name
                shutil.copyfile(args.assets / name, path, follow_symlinks=False)
                validate_file(path, entry)
                upload = f"https://uploads.github.com/{API}/releases/{release['id']}/assets?name={urllib.parse.quote(name, safe='')}"
                result = subprocess.run(["gh", "api", "--hostname", "github.com", "--method", "POST", upload, "-H", "Content-Type: application/octet-stream", "--input", str(path.absolute())], capture_output=True, check=False)
            require(result.returncode == 0, "Upload failed; draft may be partial, inspect before any retry")
        release = gh_json(endpoint)
        check_release(review, digest, release, True)
        check_assets(review, release, gh_json)
        latest_unchanged(latest_id, gh_json)
        print("Draft staged and hashes checked. STOP for separate owner review; nothing was published.")
    else:
        require(release is not None, "An independently reviewed staged draft is required")
        endpoint = f"{API}/releases/{release['id']}"
        check_release(review, digest, release, True)
        check_assets(review, release, gh_json)
        latest_unchanged(latest_id, gh_json)
        require(context(review, gh_json) == latest_id, "Remote context changed during draft verification")
        fresh = gh_json(endpoint)
        require(fresh["id"] == release["id"] and fresh["updated_at"] == release["updated_at"], "Draft changed during verification")
        check_release(review, digest, fresh, True)
        published = gh_json(f"{API}/releases/{release['id']}", "PATCH", {"draft": False, "make_latest": "false"})
        check_release(review, digest, published, False)
        latest_unchanged(latest_id, gh_json)
        verify_public(review, digest)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["stage", "publish", "verify-downloads"])
    parser.add_argument("--manifest", required=True, type=Path)
    parser.add_argument("--assets", required=True, type=Path)
    parser.add_argument("--execute", action="store_true", help="Enable the separately approved stage or publish operation")
    parser.add_argument("--approve", help="stage:<manifest SHA-256> or publish:<manifest SHA-256>")
    parser.add_argument("--online", action="store_true", help="Read-only, signed-out verification (verify-downloads only)")
    args = parser.parse_args()
    try:
        operate(args)
    except (ValueError, KeyError, TypeError, OSError, urllib.error.URLError, json.JSONDecodeError, subprocess.TimeoutExpired) as error:
        # Do not print remote responses, signed URLs, credential helpers or exception bodies.
        message = str(error) if isinstance(error, ValueError) and not isinstance(error, json.JSONDecodeError) else type(error).__name__
        print(f"STOP: {message}. If a write was attempted, inspect remote state; do not blindly retry.", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
