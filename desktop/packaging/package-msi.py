"""Stage the matched NSIS payload and build a per-user x64 Windows MSI."""

import argparse
import hashlib
import os
import re
import shutil
import subprocess
import tempfile
import uuid
from pathlib import Path

import pefile

HERE = Path(__file__).resolve().parent
FILES = ('Shelfskip.exe', 'libmpv-2.dll', 'vulkan-1.dll', 'Notices.txt')
UPGRADE_CODE = uuid.UUID('3df35e35-1eb7-463a-9443-f17e01d74638')


def sha256(path):
    with path.open('rb') as file:
        return hashlib.file_digest(file, 'sha256').hexdigest()


def stage(args):
    with tempfile.TemporaryDirectory() as temporary:
        work = Path(temporary).resolve()
        installer = work / 'reviewed.exe'
        shutil.copyfile(args.installer, installer)
        if sha256(installer) != args.sha256.lower():
            raise SystemExit('NSIS SHA-256 does not match the reviewed build')
        extracted = work / 'payload'
        subprocess.run(['7z', 'e', '-tNsis', f'-o{extracted}', '--', installer, *FILES], check=True)
        if not all((extracted / name).is_file() and (extracted / name).stat().st_size for name in FILES):
            raise SystemExit('Missing or empty file in the matched Windows payload')
        shutil.copytree(extracted, args.directory)


def check_version(exe, expected):
    try:
        with pefile.PE(str(exe), fast_load=True) as image:
            image.parse_data_directories(directories=[pefile.DIRECTORY_ENTRY['IMAGE_DIRECTORY_ENTRY_RESOURCE']])
            (info,) = image.VS_FIXEDFILEINFO
            if (image.FILE_HEADER.Machine != pefile.MACHINE_TYPE['IMAGE_FILE_MACHINE_AMD64']
                    or info.Signature != 0xFEEF04BD):
                raise ValueError('invalid x64 version resource')
            version = (info.FileVersionMS >> 16, info.FileVersionMS & 0xffff,
                       info.FileVersionLS >> 16, info.FileVersionLS & 0xffff)
    except (AttributeError, ValueError, pefile.PEFormatError) as error:
        raise SystemExit(f'Cannot read the Shelfskip.exe version: {error}') from error
    if version != (*expected, 0):
        raise SystemExit(f'MSI version {".".join(map(str, expected))} differs from Shelfskip.exe {".".join(map(str, version))}')


def pack(args):
    if not re.fullmatch(r'(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)', args.version):
        raise SystemExit('MSI version must have three numeric fields without leading zeroes')
    version = tuple(map(int, args.version.split('.')))
    if any(value > maximum for value, maximum in zip(version, (255, 255, 65535))):
        raise SystemExit('MSI version exceeds Windows Installer limits')
    args.directory.mkdir(parents=True, exist_ok=True)
    filename = f'Shelfskip-{args.version}-windows-x64-unsigned.msi'
    with tempfile.TemporaryDirectory(dir=args.directory) as temporary:
        work = Path(temporary).resolve()
        for name in FILES:
            shutil.copyfile(args.payload / name, work / name)
        check_version(work / 'Shelfskip.exe', version)
        shutil.copyfile(HERE.parent.parent / 'assets/launcher/windows/Shelfskip.ico', work / 'Shelfskip.ico')
        product_code = uuid.uuid5(UPGRADE_CODE, args.version)
        subprocess.run(['wixl', '-a', 'x64', '-D', f'ProductCode={product_code}', '-D',
                        f'Version={args.version}', '-o', filename, HERE / 'windows.wxs'], cwd=work,
                       env=os.environ | {'G_DEBUG': 'fatal-warnings'}, check=True)
        # wixl does not implement MajorUpgrade.Schedule. Remove inside the transaction,
        # just after InstallInitialize (1500), so a failed upgrade can roll back.
        subprocess.run(['msibuild', filename, '-q', 'UPDATE `InstallExecuteSequence` '
                        "SET `Sequence` = 1501 WHERE `Action` = 'RemoveExistingProducts'"],
                       cwd=work, check=True)
        (work / filename).replace(args.directory / filename)
    result = args.directory / filename
    result.with_suffix('.msi.sha256').write_text(f'{sha256(result)}  {filename}\n', encoding='ascii')
    print(result)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(required=True)
    extract = commands.add_parser('stage')
    extract.add_argument('installer', type=Path)
    extract.add_argument('sha256')
    extract.add_argument('directory', type=Path)
    extract.set_defaults(perform=stage)
    build = commands.add_parser('pack')
    build.add_argument('payload', type=Path)
    build.add_argument('version')
    build.add_argument('directory', type=Path)
    build.set_defaults(perform=pack)
    arguments = parser.parse_args()
    arguments.perform(arguments)
