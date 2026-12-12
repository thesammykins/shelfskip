"""Measure the already-installed release on the Pocket TV Pro. See docs/device/performance.md."""

import argparse
import hashlib
import math
import os
from pathlib import Path
import re
import statistics
import subprocess
import sys
import time

import history


PACKAGE = 'com.sammykins.player'
ACTIVITY = PACKAGE + '/.MainActivity'
APK = Path(os.environ.get('PLAYER_PERF_APK', 'app/build/outputs/apk/release/app-release.apk'))
# The calibrated title as `server/title` Plex IDs. Kept out of the repository with the title it names.
TITLE = os.environ.get('PLAYER_PERF_TITLE', '')
TITLE_PATTERN = r'[A-Za-z0-9_-]{1,128}/[0-9]{1,20}'
LOG_LINE = re.compile(r'^\s*(\d+\.\d+)\s+.*?(PlayerPerf|PlayerFocus|PlayerMonitor):\s+([^\n]+)$', re.M)

# Three-run medians on e8b7157, Pocket TV Pro, 2026-12-11, confirmed speed-profile.
BASELINE = {
    'cold_ms': (540, 1.25),
    'home_pss_kib': (95577, 1.15),
    'home_p50_ms': (23, 1.20),
    'home_p90_ms': (48, 1.25),
    'library_p50_ms': (19, 1.20),
    'library_p90_ms': (38, 1.25),
    'apk_bytes': (32794630, 1.01),
}

MEDIA_BASELINES = {
    'stream cbd3aeb8050bc3010e8cc172047daaeab423b140656a2c9704bcb9c7581bbff5': {
        'details_ms': (931, 1.25), 'video_ms': (2094, 1.25), 'video_pss_kib': (143344, 1.15),
    },
    # Preserve the original local-playback limits rather than applying the streaming allowance.
    'download 895d19227d42696f345dd9cf267db3fcee1d26662e591d580bb6db5189c093ad': {
        'details_ms': (786, 1.25), 'video_ms': (936, 1.25), 'video_pss_kib': (120720, 1.15),
    },
}


def shell(*args):
    return subprocess.check_output(['adb', '-s', os.environ['ANDROID_SERIAL'], 'shell', *args],
                                   text=True, timeout=45).strip()


def number(pattern, output):
    match = re.search(pattern, output, re.M)
    if not match:
        raise ValueError(f'Missing device counter: {pattern}')
    return int(match[1])


def cold():
    if 'mWakefulness=Awake' not in shell('dumpsys', 'power'):
        sys.exit('Wake the box and keep the display on during the run.')
    shell('am', 'force-stop', PACKAGE)
    launch = shell('am', 'start', '-W', '-n', ACTIVITY)
    if 'LaunchState: COLD' not in launch:
        raise ValueError('Expected a cold start')
    time.sleep(10)
    if 'PlayerFocus: home' not in logs(shell('pidof', PACKAGE)):
        raise ValueError('No focused Home card after the cold start')
    return number(r'^TotalTime: (\d+)', launch)


def key(name, count=1, delay=.35):
    for _ in range(count):
        shell('input', 'keyevent', 'DPAD_' + name)
        time.sleep(delay)


def pss():
    return number(r'TOTAL PSS:\s+(\d+)', shell('dumpsys', 'meminfo', PACKAGE))


def logs(pid):
    return shell('logcat', '-d', '-v', 'threadtime', '-v', 'monotonic', '--pid=' + pid,
                 '-s', 'PlayerPerf:D', 'PlayerFocus:D', 'PlayerMonitor:D')


def scroll(screen, extended):
    pid = shell('pidof', PACKAGE)
    before = len(events(logs(pid)))
    shell('dumpsys', 'gfxinfo', PACKAGE, 'reset')
    if screen == 'home':
        key('RIGHT', 8); key('LEFT', 8); key('DOWN', delay=.6); key('RIGHT', 6)
        key('DOWN', delay=.6); key('UP', 2, .6)
    else:
        key('DOWN', 6); key('RIGHT', 4); key('UP', 6)
    time.sleep(1)
    gfx = shell('dumpsys', 'gfxinfo', PACKAGE)
    frames = number(r'Total frames rendered: (\d+)', gfx)
    route = events(logs(pid))[before:]
    moves = sum(tag == 'PlayerFocus' and message == screen for _, tag, message in route)
    if frames < 16 or moves < 6:
        raise ValueError(f'Incomplete {screen} route ({frames} frames, {moves} card focus events)')
    print(f'{screen}: {frames} frames, {moves} focus events', flush=True)
    result = {f'{screen}_p{p}_ms': number(fr'{p}th percentile: (\d+)ms', gfx) for p in (50, 90)}
    if extended:
        timings = focus_latencies(route, screen)
        if len(timings) < 6:
            raise ValueError(f'Only {len(timings)} timed {screen} focus moves')
        result[f'{screen}_focus_ms'] = timings
    return result


def events(log):
    return [(round(float(ts) * 1000), tag, message) for ts, tag, message in LOG_LINE.findall(log)]


def focus_latencies(route, screen):
    timings = []
    start = None
    for ts, tag, message in route:
        if tag == 'PlayerMonitor' and message.startswith('dpad-down '):
            start = int(message.split()[1])
        elif tag == 'PlayerFocus' and message == screen and start is not None:
            # Match the first focus move before the next key. Ignore focus before any key.
            if ts >= start:
                timings.append(ts - start)
            start = None
    return timings


def await_event(pid, tag, pattern, after=0):
    deadline = time.monotonic() + 30
    regex = re.compile(pattern)
    while time.monotonic() < deadline:
        route = events(logs(pid))
        for index, (ts, source, message) in enumerate(route[after:], after + 1):
            if source == tag and regex.fullmatch(message):
                return ts, message, index
        time.sleep(.25)
    raise ValueError('Did not reach ' + pattern)


def open_details(pid, title):
    after = len(events(logs(pid)))
    shell('am', 'start', '--activity-single-top', '-a', 'android.intent.action.VIEW',
          '-d', 'notinfuse://details/' + title, '-n', ACTIVITY)
    start, _, after = await_event(pid, 'PlayerPerf', 'open-details', after)
    end, _, after = await_event(pid, 'PlayerPerf', 'details-ready', after)
    return end - start, after


def play(pid, start_marker, after):
    key('CENTER')
    start, _, after = await_event(pid, 'PlayerPerf', start_marker, after)
    _, fixture, after = await_event(pid, 'PlayerFocus', r'fixture (stream|download) [0-9a-f]{64}', after)
    end, _, after = await_event(pid, 'PlayerPerf', 'video-frame', after)
    return end - start, fixture.removeprefix('fixture '), after


def cache_counts(route, prefix):
    hits = sum(tag == 'PlayerMonitor' and message.split()[0] == prefix + '-hit' for _, tag, message in route)
    misses = sum(tag == 'PlayerMonitor' and message == prefix + '-miss' for _, tag, message in route)
    return [hits, misses]


def sample(expected_fixture, season, season_keys):
    extended = bool(season)
    result = {'cold_ms': cold(), 'home_pss_kib': pss(), **scroll('home', extended)}
    if extended:
        route = events(logs(shell('pidof', PACKAGE)))
        result['home_snapshot'] = cache_counts(route, 'home-snapshot')
        if not sum(result['home_snapshot']):
            raise ValueError('Missing Home snapshot outcome')
        ages = [int(m.split()[1]) for _, tag, m in route if tag == 'PlayerMonitor' and m.startswith('home-snapshot-hit ')]
        if ages:
            result['home_snapshot_age_s'] = max(ages)
    cold()
    key('LEFT', delay=.8); key('DOWN', delay=.8); key('CENTER', delay=5)
    result.update(scroll('library', extended))
    cold()
    pid = shell('pidof', PACKAGE)
    # Opens Details over Home by ID, so other viewing on the account can't move the title in Continue Watching.
    result['details_ms'], after = open_details(pid, TITLE)
    result['video_ms'], fixture, video_end = play(pid, 'play', after)
    if expected_fixture is not None and fixture != expected_fixture:
        raise ValueError(f'Playback fixture changed: expected {expected_fixture}, got {fixture}')
    time.sleep(5)
    result['video_pss_kib'] = pss()
    shell('input', 'keyevent', 'BACK')
    if extended:
        result['details_handoff'] = cache_counts(events(logs(pid))[after:video_end], 'handoff')
        if fixture.startswith('stream ') and sum(result['details_handoff']) != 1:
            raise ValueError('Missing streamed Details handoff outcome')
        time.sleep(1)
        extended_sample(result, fixture, season, season_keys)
    return result, fixture


def extended_sample(result, fixture, season, season_keys):
    cold()
    pid = shell('pidof', PACKAGE)
    _, after = open_details(pid, season)
    _, _, after = await_event(pid, 'PlayerMonitor', r'season-ready \d+', after)
    for direction in season_keys:
        key(direction)
    start, selection, after = await_event(pid, 'PlayerMonitor', r'season-select \d+', after)
    end, _, after = await_event(pid, 'PlayerMonitor', 'season-ready ' + selection.split()[1], after)
    result['season_ms'] = end - start

    after = len(events(logs(pid)))
    shell('input', 'keyevent', 'BACK')
    _, event, after = await_event(pid, 'PlayerMonitor', r'back-up \d+', after)
    end, _, after = await_event(pid, 'PlayerPerf', 'home-card-drawn', after)
    result['back_home_ms'] = end - int(event.split()[1])
    if result['back_home_ms'] < 0:
        raise ValueError('Back input and Home draw timestamps are not on the same clock')

    # Android 14's am needs numeric NEW_TASK | CLEAR_TASK to recreate the activity without killing the process.
    launch = shell('am', 'start', '-W', '-f', '0x10008000', '-n', ACTIVITY)
    if 'LaunchState: WARM' not in launch or pid != shell('pidof', PACKAGE):
        raise ValueError('Expected Android WARM launch with the same app process')
    result['warm_ms'] = number(r'^TotalTime: (\d+)', launch)

    # A fresh Home visit puts the just-played title first on Continue Watching. Reject a different part or source.
    cold()
    pid = shell('pidof', PACKAGE)
    after = len(events(logs(pid)))
    result['resume_home_ms'], resumed, _ = play(pid, 'resume-home', after)
    if resumed != fixture:
        raise ValueError('Home resumed a different fixture; check the first Continue Watching card.')


def run():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--apk-only', action='store_true')
    mode.add_argument('--measure', action='store_true')
    mode.add_argument('--history', action='store_true')
    mode.add_argument('--record', metavar='COMMIT', help='Record a full run for the clean checkout at COMMIT')
    parser.add_argument('--extended', action='store_true', help='Also measure interaction latency and cache reuse')
    args = parser.parse_args()
    if args.extended and (args.apk_only or args.history):
        parser.error('--extended needs a box run')
    if args.history:
        return history.report()
    if args.apk_only:
        return compare({'apk_bytes': APK.stat().st_size})
    commit = history.checkout(args.record)
    season = os.environ.get('PLAYER_PERF_SHOW', '') if args.extended else ''
    season_keys = os.environ.get('PLAYER_PERF_SEASON_KEYS', '').split() if args.extended else []
    if args.extended and (not re.fullmatch(TITLE_PATTERN, season) or not season_keys or
                          season_keys[-1] != 'CENTER' or
                          any(k not in ('UP', 'DOWN', 'LEFT', 'RIGHT') for k in season_keys[:-1])):
        parser.error('--extended needs PLAYER_PERF_SHOW=server/title and PLAYER_PERF_SEASON_KEYS="… CENTER"')
    if not os.environ.get('ANDROID_SERIAL'):
        sys.exit('Set ANDROID_SERIAL to the signed-in Pocket TV Pro.')
    if not re.fullmatch(TITLE_PATTERN, TITLE):
        sys.exit('Set PLAYER_PERF_TITLE to the calibrated title as server/title Plex IDs.')
    if shell('getprop', 'ro.board.platform') != 's7d' or shell('getprop', 'ro.product.cpu.abi') != 'armeabi-v7a':
        sys.exit('Device does not match the Pocket TV Pro baseline.')
    for setting in ('animator_duration_scale', 'transition_animation_scale', 'window_animation_scale'):
        if float(shell('settings', 'get', 'global', setting)) != 0:
            sys.exit(f'{setting} differs from baseline (0); no settings changed.')
    if 'com.spocky.projengmenu' in shell('settings', 'get', 'secure', 'enabled_accessibility_services'):
        sys.exit('Projectivy accessibility service is on; baseline used service off.')
    if re.search(r'flags=\[[^\]]*\bDEBUGGABLE\b', shell('dumpsys', 'package', PACKAGE), re.I):
        sys.exit('Expected a non-debuggable release.')
    path = shell('pm', 'path', PACKAGE).removeprefix('package:')
    apk_sha256 = hashlib.sha256(APK.read_bytes()).hexdigest()
    if shell('sha256sum', path).split()[0] != apk_sha256:
        sys.exit('Install this checkout’s release before measuring.')
    profile = shell('am', 'broadcast', '-a', 'androidx.profileinstaller.action.INSTALL_PROFILE',
                    '-n', PACKAGE + '/androidx.profileinstaller.ProfileInstallReceiver')
    if not re.search(r'Broadcast completed: result=1\b', profile):
        sys.exit('AndroidX could not install the bundled baseline profile.')
    if shell('cmd', 'package', 'compile', '-m', 'speed-profile', '-f', PACKAGE) != 'Success':
        sys.exit('Package profile compilation failed.')
    dexopt = shell('dumpsys', 'package', 'dexopt')
    if not re.search(re.escape(path) + r'\s+arm: \[status=speed-profile\]', dexopt):
        sys.exit('ART did not compile the installed base APK with speed-profile.')
    props = {prop: shell('getprop', prop) for prop in ('log.tag.PlayerFocus', 'log.tag.PlayerMonitor')}
    try:
        shell('setprop', 'log.tag.PlayerFocus', 'D')
        shell('setprop', 'log.tag.PlayerMonitor', 'D' if args.extended else 'I')
        runs = []
        fixture = None
        for _ in range(3):
            result, fixture = sample(fixture, season, season_keys)
            if not args.measure and fixture not in MEDIA_BASELINES:
                raise ValueError(f'No budget for {fixture}. Set PLAYER_PERF_TITLE to a calibrated title.')
            runs.append(result)
            print(fixture, result, flush=True)
    finally:
        try:
            shell('am', 'force-stop', PACKAGE)
        finally:
            for prop, previous in props.items():
                shell('setprop', prop, previous or "''")
    apk_bytes = APK.stat().st_size
    record = history.result(commit, fixture, runs, apk_bytes, season, season_keys)
    record['apk_sha256'] = apk_sha256
    measured = history.metrics(record)
    if args.measure:
        print('Calibration summary:', measured)
        return 0
    limits = BASELINE | MEDIA_BASELINES[fixture]
    verdict = compare({name: measured[name] for name in limits}, limits)
    record['budgets'] = {name: math.ceil(base * headroom) for name, (base, headroom) in limits.items()}
    record['passed'] = verdict == 0
    for name, limit in record['budgets'].items():
        spikes = [run[name] for run in runs if run.get(name, 0) > limit]
        if spikes:
            print(f'WARN {name}: {len(spikes)}/3 samples over {limit}: {spikes}')
    history.warn(record, measured)
    if args.record:
        history.save(record)
    return verdict


def compare(measured, limits=BASELINE):
    failed = False
    for name, value in measured.items():
        baseline, headroom = limits[name]
        limit = math.ceil(baseline * headroom)
        passed = 0 < value <= limit
        print(f'{name:18} {value:10}  budget {limit:10}  {"PASS" if passed else "FAIL"}')
        failed |= not passed
    return int(failed)


if __name__ == '__main__':
    sys.exit(run())
