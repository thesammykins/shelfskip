"""Check a reviewed Shelfskip ZIP. Only --submit signs and sends it to Apple."""

import argparse
import json
import os
import plistlib
import re
import shutil
import subprocess
import tempfile
from pathlib import Path

from package import check_macos_floor, digest, output, run


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive', type=Path)
    parser.add_argument('--sha256', required=True, help='Reviewed input SHA-256')
    parser.add_argument('--version', required=True)
    parser.add_argument('--submit', action='store_true')
    parser.add_argument('--identity', help='Developer ID Application keychain identity fingerprint')
    parser.add_argument('--profile', help='Existing notarytool keychain profile instead of Amp signing')
    args = parser.parse_args()
    if not re.fullmatch(r'0\.\d+\.\d+', args.version):
        parser.error('Expected a desktop release version')
    if args.submit and not re.fullmatch(r'[A-F0-9]{40}', args.identity or ''):
        parser.error('Select a Developer ID Application identity from security find-identity -v -p codesigning')
    dest = args.archive.with_name(f'Shelfskip-{args.version}-macos-arm64-notarized.zip')
    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        source = root / 'input.zip'
        shutil.copyfile(args.archive, source)
        if digest(source) != args.sha256:
            parser.error('Archive differs from review')
        run('ditto', '-x', '-k', source, root / 'input')
        app = root / 'input/Shelfskip.app'
        contents = app / 'Contents'
        if app.is_symlink() or any(p.is_symlink() for p in app.rglob('*')):
            parser.error('Unexpected symbolic link in Shelfskip')
        info = plistlib.loads((contents / 'Info.plist').read_bytes())
        expected = {'CFBundleIdentifier': 'com.sammykins.shelfskip', 'CFBundleExecutable': 'shelfskip',
                    'CFBundleShortVersionString': args.version, 'CFBundleVersion': args.version,
                    'LSMinimumSystemVersion': '15.0'}
        if any(info.get(k) != v for k, v in expected.items()):
            parser.error('Wrong app, version or minimum OS')
        run('codesign', '--verify', '--deep', '--strict', app)
        check_macos_floor(contents)
        libs = sorted((contents / 'Frameworks').iterdir())
        if not libs or any(not p.is_file() or p.suffix != '.dylib' for p in libs):
            parser.error('Unexpected framework layout')
        print(f'Checked Shelfskip {args.version} and {len(libs)} libraries')
        if not args.submit:
            print('Preflight only. No signing or submission.')
            return
        if dest.exists():
            parser.error('Refusing to replace a previous output')
        team = os.environ.get('APPLE_TEAM_ID', '')
        if not re.fullmatch(r'[A-Z0-9]{10}', team):
            parser.error('Set APPLE_TEAM_ID to the reviewed team')
        identities = output('security', 'find-identity', '-v', '-p', 'codesigning')
        if not re.search(rf'\s{args.identity} "Developer ID Application: [^"\n]+ \({team}\)"', identities):
            parser.error('No valid matching Developer ID Application identity and private key')
        if args.profile:
            auth = ['--keychain-profile', args.profile]
        else:
            auth = ['--key', os.environ['ASC_KEY_PATH'], '--key-id', os.environ['ASC_KEY_ID'],
                    '--issuer', os.environ['ASC_ISSUER_ID']]
        for path in [*libs, app]:
            run('codesign', '--force', '--options', 'runtime', '--timestamp', '--sign', args.identity, path)
        run('codesign', '--verify', '--deep', '--strict', app)
        upload = root / 'submit.zip'
        run('ditto', '-c', '-k', '--keepParent', app, upload)
        result = json.loads(output('xcrun', 'notarytool', 'submit', upload, *auth, '--wait', '--output-format', 'json'))
        print('Apple submission:', result['id'], result['status'])
        if result['status'] != 'Accepted':
            raise SystemExit('Notarization failed. Inspect the Apple submission log.')
        run('xcrun', 'stapler', 'staple', app)
        final = root / 'final.zip'
        run('ditto', '-c', '-k', '--keepParent', app, final)
        run('ditto', '-x', '-k', final, root / 'verify')
        checked = root / 'verify/Shelfskip.app'
        run('xcrun', 'stapler', 'validate', checked)
        run('codesign', '--verify', '--deep', '--strict', checked)
        run('spctl', '--assess', '--type', 'execute', '--verbose', checked)
        with dest.open('xb') as out, final.open('rb') as src:
            shutil.copyfileobj(src, out)
        print(f'{digest(dest)}  {dest.name}')


if __name__ == '__main__':
    try:
        main()
    except subprocess.CalledProcessError as error:
        raise SystemExit(f'{error.cmd[0]} failed. Check the submission state before retrying.') from None
