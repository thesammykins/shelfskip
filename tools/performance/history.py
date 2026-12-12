"""Read and compare commit-keyed Pocket TV Pro measurements without a device."""

from datetime import datetime, timezone
import hashlib
import json
import math
from pathlib import Path
import statistics
import subprocess
import sys


HISTORY = Path(__file__).resolve().parents[2] / 'docs/device/performance-history'


def checkout(requested):
    def git(*args):
        return subprocess.check_output(['git', *args], text=True).strip()

    head = git('rev-parse', 'HEAD')
    if requested:
        if git('rev-parse', '--verify', requested + '^{commit}') != head:
            sys.exit('--record must name the checked-out commit.')
        if git('status', '--porcelain', '--untracked-files=no'):
            sys.exit('--record needs a clean tracked checkout.')
    return head


def result(commit, fixture, samples, apk_bytes, season, keys):
    extended = hashlib.sha256(' '.join([season, *keys]).encode()).hexdigest() if season else None
    return {'schema': 1, 'commit': commit, 'utc': datetime.now(timezone.utc).isoformat(timespec='seconds'),
            'fixture': fixture, 'extended': extended, 'samples': samples, 'apk_bytes': apk_bytes}


def records():
    return sorted((json.loads(path.read_text()) for path in HISTORY.glob('*.json')), key=lambda r: r['utc'])


def save(record):
    path = HISTORY / f"{record['utc'][:19].replace(':', '')}Z-{record['commit'][:12]}.json"
    with path.open('x') as dest:
        json.dump(record, dest, indent=2)
        dest.write('\n')
    print('Recorded:', path.relative_to(HISTORY.parents[1].parent))


def metrics(record):
    result = {'apk_bytes': record['apk_bytes']}
    values = {}
    for sample in record['samples']:
        for name, value in sample.items():
            values.setdefault(name, []).append(value)
    for name, rows in values.items():
        if name in ('home_snapshot', 'details_handoff'):
            hits, misses = map(sum, zip(*rows))
            if hits + misses:
                result[name + '_pct'] = round(100 * hits / (hits + misses), 1)
        elif name.endswith('_focus_ms'):
            for p in (50, 90):
                tails = [sorted(row)[math.ceil(p * len(row) / 100) - 1] for row in rows]
                result[name.replace('_ms', f'_p{p}_ms')] = statistics.median(tails)
        else:
            result[name] = statistics.median(rows)
    return result


def warn(record, measured):
    earlier = [r for r in records() if r['schema'] == record['schema'] and r['fixture'] == record['fixture']
               and r['commit'] != record['commit']]
    for name, value in measured.items():
        if name not in record['budgets']:
            print(f'{name:24} {value:10}  monitor only')
        comparable = [(r['commit'][:8], metrics(r).get(name)) for r in earlier
                      if name in record['budgets'] or r['extended'] == record['extended']]
        comparable = [(commit, old) for commit, old in comparable if old is not None]
        if not comparable:
            continue
        # The anchor catches slow creep. The latest matching commit catches a step even after an improvement.
        for commit, old in dict.fromkeys((comparable[0], comparable[-1])):
            delta = value - old
            if name.endswith('_pct'):
                changed = abs(delta) >= 20  # Percentage points, in either direction.
            else:
                floor = 5 if name.endswith('_ms') else 60 if name.endswith('_s') else 1024 if name.endswith('_kib') else 32768
                fraction = .005 if name == 'apk_bytes' else .10
                changed = delta >= max(floor, abs(old) * fraction)
            if changed:
                print(f'WARN {name}: {old} → {value} ({delta:+g}) vs {commit}')


def report():
    for record in records():
        verdict = 'PASS' if record['passed'] else 'FAIL'
        print(record['utc'], record['commit'][:12], record['fixture'][:17],
              (record['extended'] or 'standard')[:8], verdict)
        print('  ' + '  '.join(f'{name}={value}' for name, value in metrics(record).items()))
        for name in ('home_snapshot', 'details_handoff'):
            counts = [row[name] for row in record['samples'] if name in row]
            if counts:
                hits, misses = map(sum, zip(*counts))
                print(f'  {name}: {hits} hits, {misses} misses')
    return 0
