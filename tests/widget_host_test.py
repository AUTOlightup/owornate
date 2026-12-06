"""Exercise the real widget host script with simulated Android commands.

python tests/widget_host_test.py --bash "C:/Program Files/Git/bin/bash.exe"

This verifies read-only checks, whitelist writes, backup/permission preservation,
and idempotent repair on a host filesystem. It does not touch a watch.
"""
from pathlib import Path
import argparse
import hashlib
import os
import shutil
import stat
import subprocess
import tempfile

parser = argparse.ArgumentParser()
parser.add_argument('--bash', default=shutil.which('bash') or 'bash')
args = parser.parse_args()
project = Path(__file__).resolve().parents[1]
work = Path.cwd() / 'work'
work.mkdir(exist_ok=True)
count = 0
PKG = 'dev.codex.watchworkshop'


def check(condition, label):
    global count
    assert condition, label
    count += 1

v11_source = (project / 'widget-host/WatchHide-Launcher-Hook-v11.js').read_bytes()
v12_source = (project / 'widget-host/WatchHide-Launcher-Hook-v12.js').read_bytes()
v13_source = (project / 'widget-host/WatchHide-Launcher-Hook-v13.js').read_bytes()
V12_SHA = '4bc93055211b1c070155b45808955b6e41380c51edc63010ba8f0f759c508ac0'
V13_SHA = 'd0d3406f1ce940f20f2089b2962c41d5eb0830249cd781887f37fecc90c088d7'
LEGACY_THEME_SHA = '706205ab96a67bfca062bca5152f89fe7cfaddc5ed9db2fe121d1697723dca74'
check(v12_source.startswith(v11_source), 'v12 preserves the complete v11 byte prefix')
check(hashlib.sha256(v12_source).hexdigest() == V12_SHA, 'v12 remains the released v12 bytes')
check(hashlib.sha256(v13_source).hexdigest() == V13_SHA, 'v13 matches the integrated payload hash')
check(v13_source.startswith(v11_source), 'v13 preserves the complete v11 byte prefix')
check(v13_source == v11_source + b'\n'
      + (project / 'widget-host/capture-controls.js').read_bytes() + b'\n'
      + (project / 'widget-host/capture-indicator.js').read_bytes(),
      'v13 exactly matches v11 + current controls + indicator')


with tempfile.TemporaryDirectory(prefix='widget-host-', dir=work) as scratch:
    root = Path(scratch)
    assert root.resolve().parent == work.resolve()
    base = root / 'base'
    source = root / 'source'
    bin_dir = root / 'bin'
    system = root / 'system'
    proc = root / 'proc' / '424242'
    for directory in (base, source, bin_dir, system, proc):
        directory.mkdir(parents=True, exist_ok=True)

    shutil.copyfile(project / 'widget-host' / 'WatchHide-Launcher-Hook-v13.js', source / 'WatchHide-Launcher-Hook-v13.js')
    shutil.copyfile(project / 'widget-host' / 'WatchHide-Launcher-Hook-v13.js', base / 'hook.js')
    shutil.copyfile(project / 'widget-host' / 'WatchHide-Launcher-Hook-v10.js', root / 'hook-v10.js')
    shutil.copyfile(project / 'plugins/launcher/monet/theme.jar', root / 'shared-theme.jar')
    (base / 'watchhide-bootstrap.sh').write_text('#!/bin/sh\necho supervisor_pid=123\n', encoding='utf-8', newline='\n')
    (proc / 'cmdline').write_bytes(b'com.heytap.wearable.launcher' + b'\0' * 48)
    (root / 'pid').write_text('424242\n', encoding='utf-8', newline='\n')

    def write_cmd(name, body):
        path = bin_dir / name
        path.write_text('#!/bin/sh\n' + body, encoding='utf-8', newline='\n')
        path.chmod(0o755)

    write_cmd('id', 'echo 0\n')
    write_cmd('getprop', 'case "$1" in\nro.product.model) echo OW20W1;;\nro.build.display.id) echo OW20W1_11_A.92;;\nesac\n')
    write_cmd('pidof', 'cat "$SIM_ROOT/pid" 2>/dev/null || true\n')
    write_cmd('sleep', 'exit 0\n')
    write_cmd('chown', 'exit 0\n')
    write_cmd('am', 'echo "am $*" >> "$SIM_ROOT/actions"\n')
    write_cmd('settings', 'case "$1" in\nget) cat "$SIM_ROOT/settings-$3" 2>/dev/null || echo null;;\nput) printf "%s\\n" "$4" > "$SIM_ROOT/settings-$3";;\nesac\n')

    control = (project / 'widget-host' / 'widget-manage.sh').read_text(encoding='utf-8')
    check(V13_SHA in control, 'widget script pins the v13 payload')
    check(f'THEME={LEGACY_THEME_SHA}' in control, 'widget script pins the legacy shared theme')
    shared_theme_sha = hashlib.sha256((root / 'shared-theme.jar').read_bytes()).hexdigest()
    control = control.replace(f'THEME={LEGACY_THEME_SHA}', f'THEME={shared_theme_sha}', 1)
    control = control.replace('BASE=/data/local/tmp/watchhide', 'BASE=./base')
    control = control.replace('SOURCE=/data/user/0/dev.codex.watchworkshop/files/widget-host', 'SOURCE=./source')
    control = control.replace('SYS=/data/system/sys_process_switch_list.xml', 'SYS=./system/sys_process_switch_list.xml')
    control = control.replace('/data/local/tmp/watchface-theme/theme.jar', './shared-theme.jar')
    control = control.replace('/proc/', './proc/')
    killer = (
        'kill() {\n'
        '  echo "kill $*" >> "$SIM_ROOT/actions"\n'
        '  echo 424243 > "$SIM_ROOT/pid"\n'
        '  touch "$SIM_ROOT/base/hook.js"\n'
        '  printf \'pid=424243 mode=ok at=0\\n\' > "$SIM_ROOT/base/injected.marker"\n'
        '}\n'
    )
    control = 'export PATH="$PWD/bin:$PATH"\nexport SIM_ROOT="$PWD"\n' + killer + control
    (root / 'control.sh').write_text(control, encoding='utf-8', newline='\n')

    def snapshot():
        result = {}
        for path in sorted(root.rglob('*')):
            rel = path.relative_to(root).as_posix()
            if path.is_dir():
                result[rel + '/'] = None
            else:
                result[rel] = (path.read_bytes(), stat.S_IMODE(path.stat().st_mode))
        return result

    def run(action, ok=True):
        p = subprocess.run(
            [args.bash, '--noprofile', '--norc', 'control.sh', action],
            cwd=root, capture_output=True, text=True, timeout=30)
        check((p.returncode == 0) == ok,
              f'{action}: rc={p.returncode} out={p.stdout!r} err={p.stderr!r}')
        return p.stdout.strip().splitlines()

    def sys_path():
        return system / 'sys_process_switch_list.xml'

    def backup_path():
        return base / 'sys_process_switch_list.before-owornate.xml'

    def tmp_path():
        return base / 'sys_process_switch_list.owornate-new'

    def write_sys(entries, closing=True):
        lines = ['<?xml version="1.0" encoding="utf-8"?>', '<process_switch_list>']
        lines.extend(f'  <allow_process>{entry}</allow_process>' for entry in entries)
        if closing:
            lines.append('</process_switch_list>')
        sys_path().write_bytes(('\n'.join(lines) + '\n').encode())
        os.chmod(sys_path(), 0o640)

    def bash_mode(path):
        p = subprocess.run(
            [args.bash, '--noprofile', '--norc', '-c', f'stat -c %a "{path.as_posix()}"'],
            cwd=root, capture_output=True, text=True, timeout=10)
        check(p.returncode == 0, f'stat failed: {p.stderr}')
        return p.stdout.strip()

    def set_ready(pid='424242'):
        shutil.copyfile(project / 'widget-host' / 'WatchHide-Launcher-Hook-v13.js', base / 'hook.js')
        (root / 'pid').write_text(pid + '\n', encoding='utf-8', newline='\n')
        (base / 'injected.marker').write_text(f'pid={pid} mode=ok at=0\n', encoding='utf-8', newline='\n')

    def check_read_only(expected, label):
        before = snapshot()
        lines = run('check')
        check(lines == expected, f'{label}: {lines}')
        check(snapshot() == before, f'{label}: fixtures changed')
        check(not backup_path().exists(), f'{label}: check created a backup')
        check(not tmp_path().exists(), f'{label}: check created a temp file')

    entries = ['com.example.one', 'com.example.two']

    check((project / 'widget-host' / 'widget-manage.sh').read_bytes()
          == (project / 'assets' / 'widget-host' / 'widget-manage.sh').read_bytes(),
          'APK asset mirrors the widget script')

    # check: host + whitelist, with no write of any kind.
    write_sys(entries + [PKG])
    set_ready()
    check_read_only(['ready', 'present'], 'ready/present')
    before = snapshot()
    run('check')
    check(snapshot() == before, 'second check kept fixtures unchanged')

    write_sys(entries)
    (base / 'injected.marker').unlink()
    check_read_only(['installed', 'missing'], 'installed/missing')

    sys_path().unlink()
    shutil.copyfile(root / 'hook-v10.js', base / 'hook.js')
    check_read_only(['available', 'unavailable'], 'available/unavailable')

    write_sys(entries, closing=False)
    set_ready()
    check_read_only(['ready', 'unavailable'], 'malformed/unavailable')

    # keepalive: append once, preserve every original entry, mode, and a backup.
    write_sys(entries)
    original = sys_path().read_bytes()
    original_mode = bash_mode(sys_path())
    lines = run('keepalive')
    check(lines == ['added'], f'keepalive added: {lines}')
    text = sys_path().read_text(encoding='utf-8')
    check(text.count(f'<allow_process>{PKG}</allow_process>') == 1, 'package added once')
    check(all(f'<allow_process>{entry}</allow_process>' in text for entry in entries), 'original entries preserved')
    check(text.index(entries[0]) < text.index(entries[1]) < text.index(PKG), 'original order preserved')
    check(backup_path().read_bytes() == original, 'backup is the original bytes')
    check(bash_mode(backup_path()) == original_mode, 'backup mode preserved')
    check(bash_mode(sys_path()) == original_mode, 'whitelist mode preserved')
    check(not tmp_path().exists(), 'keepalive left no temp file')

    after_first = sys_path().read_bytes()
    backup_first = backup_path().read_bytes()
    lines = run('keepalive')
    check(lines == ['present'], f'second keepalive: {lines}')
    check(sys_path().read_bytes() == after_first, 'repeated keepalive is idempotent')
    check(backup_path().read_bytes() == backup_first, 'backup unchanged on repeat')
    check(not tmp_path().exists(), 'repeat left no temp file')

    lines = run('repair')
    check(lines == ['ready', 'present'], f'repair present: {lines}')
    check(not (root / 'actions').exists(), 'repair does not reload the Launcher')
    check(sys_path().read_bytes() == after_first, 'repair does not rewrite a present entry')
    check(backup_path().read_bytes() == backup_first, 'repair kept the backup')
    check(not tmp_path().exists(), 'repair left no temp file')

    # repair from missing: add on first call, then stay byte-identical.
    sys_path().write_bytes(original)
    os.chmod(sys_path(), 0o640)
    backup_path().unlink()
    original_mode = bash_mode(sys_path())
    lines = run('repair')
    check(lines == ['ready', 'added'], f'repair added: {lines}')
    repaired = sys_path().read_bytes()
    check(repaired.count(f'<allow_process>{PKG}</allow_process>'.encode()) == 1, 'repair added once')
    check(backup_path().read_bytes() == original, 'repair backed up the original')
    check(bash_mode(sys_path()) == original_mode, 'repair preserved mode')
    check(not tmp_path().exists(), 'repair left no temp file')
    lines = run('repair')
    check(lines == ['ready', 'present'], f'repeated repair: {lines}')
    check(sys_path().read_bytes() == repaired, 'repeated repair is idempotent')
    check(backup_path().read_bytes() == original, 'repeated repair kept the backup')
    check(not tmp_path().exists(), 'repeated repair left no temp file')

    # repair unavailability is explicit and does not invent a file.
    sys_path().unlink()
    backup_path().unlink()
    lines = run('repair', ok=False)
    check(any('KEEP_UNAVAILABLE' in line for line in lines), f'repair unavailable: {lines}')
    check(not sys_path().exists(), 'repair did not create the system file')
    check(not backup_path().exists(), 'repair did not create a backup')
    check(not tmp_path().exists(), 'repair did not create a temp file')

    # v11 and v12 remain known; v13 is the install target.
    shutil.copyfile(project / 'widget-host' / 'WatchHide-Launcher-Hook-v11.js', base / 'hook.js')
    (base / 'injected.marker').write_text('pid=424242 mode=ok at=0\n', encoding='utf-8', newline='\n')
    write_sys(entries + [PKG])
    check(run('check') == ['ready', 'present'], 'v11 remains a known shared host')
    check(run('capture-status') == ['available'], 'v11 has no capture controls')
    check(run('breeno-hide') == ['hidden'], 'v11 breeno hide preserved')
    check(run('breeno-show') == ['shown'], 'v11 breeno show preserved')

    shutil.copyfile(project / 'widget-host' / 'WatchHide-Launcher-Hook-v12.js', base / 'hook.js')
    (base / 'injected.marker').write_text('pid=424242 mode=ok at=0\n', encoding='utf-8', newline='\n')
    check(run('check') == ['ready', 'present'], 'v12 remains a known shared host')
    check(run('capture-enable') == ['enabled'], 'v12 capture can be enabled')
    check(run('capture-status') == ['ready'], 'v12 capture status ready')
    check(run('capture-disable') == ['disabled'], 'v12 capture can be disabled')
    check(run('capture-status') == ['disabled'], 'v12 capture status disabled')
    check(run('breeno-hide') == ['hidden'], 'v12 breeno hide preserved')
    check(run('breeno-show') == ['shown'], 'v12 breeno show preserved')

    # Explicit install upgrades a compatible v12 host to v13.
    if (base / 'hook-before-v13.js').exists():
        (base / 'hook-before-v13.js').unlink()
    lines = run('install')
    check(lines == ['ready', 'present'], f'v12 upgrade: {lines}')
    check((base / 'hook.js').read_bytes() == v13_source, 'v12 install upgraded to v13')
    check((base / 'hook-before-v13.js').read_bytes()
          == (project / 'widget-host' / 'WatchHide-Launcher-Hook-v12.js').read_bytes(),
          'v12 upgrade kept the prior payload')
    check(run('breeno-hide') == ['hidden'], 'v13 breeno hide')
    check(run('breeno-show') == ['shown'], 'v13 breeno show')

    # A deployed v13 revision remains usable and upgrades to the current bytes.
    # Substitute its digest in the fixture rather than shipping old payloads.
    old_v13 = b'previous supported v13 revision'
    old_digest = hashlib.sha256(old_v13).hexdigest()
    for previous in ('aff84e9105a66738234398db5e5beef4fd67b384a804308479cfda472ef349a1',
                     'fdbf56b324eb29fd37f9d92644b051194503024ea34fcca4b1ddcdd9ecb3d46a',
                     '46b4ae970215c889e36524c3969b66e45bba45100afd973daae07947f531ea19'):
        check(previous in control, 'known deployed v13 revision is recognized')
        (root / 'control.sh').write_text(control.replace(previous, old_digest),
                                        encoding='utf-8', newline='\n')
        (base / 'hook.js').write_bytes(old_v13)
        (root / 'pid').write_text('424242\n', encoding='utf-8', newline='\n')
        (base / 'injected.marker').write_text('pid=424242 mode=ok at=0\n',
                                             encoding='utf-8', newline='\n')
        (base / 'hook-before-v13.js').unlink(missing_ok=True)
        check(run('capture-enable') == ['enabled'], 'previous v13 can still be enabled')
        before = snapshot()
        check(run('capture-status') == ['ready'], 'previous v13 status remains ready')
        check(snapshot() == before, 'previous v13 status is read-only')
        check(run('capture-install') == ['ready', 'present'], 'previous v13 upgrades normally')
        check((base / 'hook.js').read_bytes() == v13_source, 'previous v13 bytes replaced')
        check((base / 'hook-before-v13.js').read_bytes() == old_v13, 'previous v13 backed up')
    (root / 'control.sh').write_text(control, encoding='utf-8', newline='\n')

    # install: v10 -> v13, one reload, then keepalive.
    shutil.copyfile(root / 'hook-v10.js', base / 'hook.js')
    if (base / 'hook-before-v13.js').exists():
        (base / 'hook-before-v13.js').unlink()
    (base / 'injected.marker').unlink()
    (root / 'pid').write_text('424242\n', encoding='utf-8', newline='\n')
    write_sys(entries)
    if backup_path().exists():
        backup_path().unlink()
    actions = root / 'actions'
    if actions.exists():
        actions.unlink()
    lines = run('install')
    check(lines == ['ready', 'added'], f'install added: {lines}')
    check((base / 'hook.js').read_bytes() == (source / 'WatchHide-Launcher-Hook-v13.js').read_bytes(), 'install deployed v13')
    check((base / 'hook-before-v13.js').read_bytes() == (root / 'hook-v10.js').read_bytes(), 'install kept the v10 backup')
    check(PKG in sys_path().read_text(encoding='utf-8'), 'install added the whitelist entry')
    check('kill -9 424242' in actions.read_text(encoding='utf-8'), 'install reloaded the Launcher')
    check('am start -a android.intent.action.MAIN -c android.intent.category.HOME -p com.heytap.wearable.launcher' in actions.read_text(encoding='utf-8'), 'install requested HOME to restart the background Launcher')
    check(not (base / 'hook.js.widgets-new').exists(), 'install left no payload temp file')

    # A successful hook attach stays successful when keepalive cannot run.
    set_ready()
    sys_path().unlink()
    if backup_path().exists():
        backup_path().unlink()
    if actions.exists():
        actions.unlink()
    lines = run('install')
    check(lines == ['ready', 'unavailable'], f'install with keepalive failure: {lines}')
    check((base / 'hook.js').read_bytes() == (source / 'WatchHide-Launcher-Hook-v13.js').read_bytes(), 'keepalive failure kept v13')
    check(not sys_path().exists(), 'keepalive failure did not create the system file')
    check(not backup_path().exists(), 'keepalive failure did not create a backup')
    check('kill -9 424242' in actions.read_text(encoding='utf-8'), 'keepalive failure did not undo the reload')

    # Capture attachment updates only the Hook, never the process whitelist.
    shutil.copyfile(root / 'hook-v10.js', base / 'hook.js')
    (root / 'pid').write_text('424242\n', encoding='utf-8', newline='\n')
    if (base / 'injected.marker').exists():
        (base / 'injected.marker').unlink()
    write_sys(entries)
    whitelist_before = sys_path().read_bytes()
    check(run('capture-status') == ['available'], 'old hook has no capture buttons')
    lines = run('capture-install')
    check(lines == ['ready', 'missing'], f'capture install: {lines}')
    check((base / 'hook.js').read_bytes() == v13_source, 'capture install deployed v13')
    check(sys_path().read_bytes() == whitelist_before, 'capture install never changes whitelist')
    check(run('capture-status') == ['ready'], 'capture buttons confirmed after attachment')
    actions_before=actions.read_bytes()
    check(run('capture-disable') == ['disabled'], 'capture module can be disabled')
    check(run('capture-status') == ['disabled'], 'capture deployment retained while disabled')
    check(run('capture-enable') == ['enabled'], 'capture module can be enabled again')
    check(run('capture-status') == ['ready'], 'capture re-enable confirmed')
    check(actions.read_bytes() == actions_before, 'module switches never reload Launcher')
    check(sys_path().read_bytes() == whitelist_before, 'module switches never write whitelist')

    # ------------------------------------------------------------------------------------------
    # Hook v14: migration from a known v13 environment, composite hooks, app-v1 components.
    # ------------------------------------------------------------------------------------------
    V14_SHA = '417f6efe67882cb4a4ba82b41ac732f2ea20cb93e015ba5bde8bf794f1dc0c0c'
    v14_source = (project / 'widget-host/WatchHide-Launcher-Hook-v14.js').read_bytes()
    check(hashlib.sha256(v14_source).hexdigest() == V14_SHA, 'v14 matches the pinned hash')
    check(len(v14_source) == 47953, 'v14 length matches the pinned prefix length')
    tail = b'\n// QQ blue point v2'
    check(v13_source[v13_source.index(tail):] == v14_source[v14_source.index(tail):],
          'v14 keeps everything after the base block byte for byte')
    for forbidden in (b'codex_watchhide_native', b'hiddenAppPackages', b'hiddenTiles', b'setmode',
                      b'WatchHideSettings'):
        check(forbidden not in v14_source, f'v14 has no {forbidden.decode()}')
    # The retained capture block names the NFC tile class but only wraps an existing Q.g hook.
    check(b"nfc.implementation = function" in v14_source and b"typeof previousNfc === 'function'" in v14_source
          and b"Q').g.overload()" in v14_source and b"Q.g.overload().implementation" not in v14_source,
          'v14 installs no Q.g hook of its own')
    check(b'themestatus' in v14_source and b'com.example.wristai' in v14_source
          and b'codex_qc_hide_breeno' in v14_source and b'OWCaptureTiles' in v14_source,
          'v14 keeps theme, WristAI, Breeno and capture parts')
    control_source = (project / 'widget-host/widget-manage.sh').read_text(encoding='utf-8')
    check(V14_SHA in control_source, 'widget script pins v14')
    manage_source = (project / 'standalone/runtime-manage.sh').read_text(encoding='utf-8')
    check(V14_SHA in manage_source and 'SHARED_V14_LEN=47953' in manage_source, 'runtime manager pins v14')
    for name, file in (('CORE_SHA', 'runtime-core.js'), ('COMMIT_SHA', 'runtime-commit.js'),
                       ('SETTINGS_CORE_SHA', 'settings-core.js'), ('SETTINGS_COMMIT_SHA', 'settings-commit.js'),
                       ('SYSTEMUI_CORE_SHA', 'systemui-core.js'), ('SYSTEMUI_COMMIT_SHA', 'systemui-commit.js')):
        digest = hashlib.sha256((project / 'standalone' / file).read_bytes()).hexdigest()
        check(f'\n{name}={digest}\n' in control_source, f'widget script pins {file} like the runtime manager')
    check((project / 'widget-host/WatchHide-Launcher-Hook-v14.js').read_bytes()
          == (project / 'assets/widget-host/WatchHide-Launcher-Hook-v14.js').read_bytes(), 'APK asset mirrors v14')

    HIDE = 'dev.owornate.hide'
    old_settings_hook = (project / 'tests/fixtures/watchhide-settings-hook-v13.js').read_bytes()
    h14 = root / 'h14'
    for directory in ('base/settings', 'base/qq', 'source', 'monet/plugins/' + HIDE, 'bin', 'proc/424242', 'proc/7000', 'system'):
        (h14 / directory).mkdir(parents=True, exist_ok=True)
    shutil.copyfile(project / 'widget-host/WatchHide-Launcher-Hook-v13.js', h14 / 'source/WatchHide-Launcher-Hook-v13.js')
    shutil.copyfile(project / 'widget-host/WatchHide-Launcher-Hook-v14.js', h14 / 'source/WatchHide-Launcher-Hook-v14.js')
    for file in ('runtime-core.js', 'runtime-commit.js', 'settings-core.js', 'settings-commit.js',
                 'systemui-core.js', 'systemui-commit.js'):
        shutil.copyfile(project / 'standalone' / file, h14 / 'monet' / file)
    shutil.copyfile(project / 'plugins/launcher/monet/theme.jar', h14 / 'shared-theme.jar')
    hide_hook = b'// hide launcher payload\nplugin.ok = 1;'
    hide_settings = b'// hide settings payload\nplugin.settings = 1;\n'
    (h14 / 'monet/plugins' / HIDE / 'hook.js').write_bytes(hide_hook)
    (h14 / 'monet/plugins' / HIDE / 'settings.js').write_bytes(hide_settings)
    (h14 / 'base/watchhide-bootstrap.sh').write_text('#!/bin/sh\necho supervisor_pid=123\n', encoding='utf-8', newline='\n')
    (h14 / 'base/hook.js').write_bytes(v13_source)
    (h14 / 'base/settings/hook.js').write_bytes(old_settings_hook)
    (h14 / 'base/qq/hook.js').write_bytes(b'// qq companion, must never change\n')
    (h14 / 'base/injected.marker').write_text('pid=424242 mode=ok at=0\n', encoding='utf-8', newline='\n')
    for pid, package in ((424242, 'com.heytap.wearable.launcher'), (7000, 'com.android.settings')):
        (h14 / f'proc/{pid}/cmdline').write_bytes(package.encode() + b'\0' * 24)
    (h14 / 'pid').write_text('424242\n', encoding='utf-8', newline='\n')
    (h14 / 'spid').write_text('7000\n', encoding='utf-8', newline='\n')
    (h14 / 'settings-codex_watchhide_native').write_text('0\n', encoding='utf-8', newline='\n')
    (h14 / 'settings-codex_capture_enabled').write_text('1\n', encoding='utf-8', newline='\n')

    def write14(name, body):
        path = h14 / 'bin' / name
        path.write_text('#!/bin/sh\n' + body, encoding='utf-8', newline='\n')
        path.chmod(0o755)

    write14('id', 'echo 0\n')
    write14('getprop', 'case "$1" in\nro.product.model) echo OW20W1;;\nro.build.display.id) echo OW20W1_11_A.92;;\nesac\n')
    write14('pidof', 'case "$1" in\ncom.heytap.wearable.launcher) [ -s "$SIM_ROOT/pid" ] && cat "$SIM_ROOT/pid" || exit 1;;\ncom.android.settings) [ -s "$SIM_ROOT/spid" ] && cat "$SIM_ROOT/spid" || exit 1;;\n*) exit 1;;\nesac\n')
    write14('sleep', 'exit 0\n')
    write14('chown', 'exit 0\n')
    write14('am', 'echo "am $*" >> "$SIM_ROOT/actions"\n')
    write14('settings', 'case "$1" in\nget) cat "$SIM_ROOT/settings-$3" 2>/dev/null || echo null;;\n'
                        'put) printf "%s\\n" "$4" > "$SIM_ROOT/settings-$3";;\ndelete) rm -f "$SIM_ROOT/settings-$3";;\nesac\n')
    script14 = (project / 'widget-host/widget-manage.sh').read_text(encoding='utf-8')
    check(f'THEME={LEGACY_THEME_SHA}' in script14, 'v14 widget script pins the legacy shared theme')
    shared14_sha = hashlib.sha256((h14 / 'shared-theme.jar').read_bytes()).hexdigest()
    script14 = script14.replace(f'THEME={LEGACY_THEME_SHA}', f'THEME={shared14_sha}', 1)
    for old, new in (('BASE=/data/local/tmp/watchhide', 'BASE=./base'),
                     ('SOURCE=/data/user/0/dev.codex.watchworkshop/files/widget-host', 'SOURCE=./source'),
                     ('SYS=/data/system/sys_process_switch_list.xml', 'SYS=./system/sys_process_switch_list.xml'),
                     ('MONET_SRC=/data/user/0/dev.codex.watchworkshop/files/monet', 'MONET_SRC=./monet'),
                     ('RUNTIME_JSON=/data/user_de/0/$LAUNCHER/files/watchworkshop-runtime.json', 'RUNTIME_JSON=./runtime.json'),
                     ('/data/local/tmp/watchface-theme/theme.jar', './shared-theme.jar'),
                     ('/proc/', './proc/')):
        check(old in script14, f'script keeps the device path {old}')
        script14 = script14.replace(old, new)
    killer14 = '''kill() {
  echo "kill $*" >> "$SIM_ROOT/actions"
  [ "$1" = -9 ] || return 0
  if [ "$2" = "$(cat "$SIM_ROOT/pid")" ]; then
    n=$(($2 + 1))
    echo "$n" > "$SIM_ROOT/pid"
    mkdir -p "$SIM_ROOT/proc/$n"
    printf 'com.heytap.wearable.launcher\\0\\0\\0\\0' > "$SIM_ROOT/proc/$n/cmdline"
    printf 'pid=%s mode=ok at=0\\n' "$n" > "$SIM_ROOT/base/injected.marker"
    [ -f "$SIM_ROOT/no-runtime" ] && return 0
    printf '{"version":2,"pid":%s,"error":"","monet":false,"widgets":false,"capture":false,"extensions":%s}\\n' \\
      "$n" "$(cat "$SIM_ROOT/settings-owornate_launcher_plugins" 2>/dev/null || echo '{}')" > "$SIM_ROOT/runtime.json"
  elif [ "$2" = "$(cat "$SIM_ROOT/spid" 2>/dev/null)" ]; then
    rm -f "$SIM_ROOT/spid"
  fi
}
'''
    (h14 / 'control.sh').write_text('export PATH="$PWD/bin:$PATH"\nexport SIM_ROOT="$PWD"\n' + killer14 + script14,
                                    encoding='utf-8', newline='\n')

    def run14(*words, ok=True):
        p = subprocess.run([args.bash, '--noprofile', '--norc', 'control.sh', *words],
                           cwd=h14, capture_output=True, text=True, timeout=60)
        check((p.returncode == 0) == ok, f'{" ".join(words)}: rc={p.returncode} out={p.stdout!r} err={p.stderr!r}')
        return p.stdout.strip().splitlines()

    def sha14(path):
        return hashlib.sha256(path.read_bytes()).hexdigest()

    def snap14():
        return {p.relative_to(h14).as_posix(): p.read_bytes() for p in sorted((h14 / 'base').rglob('*')) if p.is_file()}

    def actions14():
        path = h14 / 'actions'
        return path.read_text(encoding='utf-8').splitlines() if path.exists() else []

    def reloads14():
        return sum(1 for line in actions14() if line.startswith('kill -9 4242'))

    def setting14(key):
        path = h14 / f'settings-{key}'
        return path.read_text(encoding='utf-8').strip() if path.exists() else None

    def wrapped(wrapper, plugin_id, body):
        return (f"Java.perform(function(){{globalThis.{wrapper}.register('{plugin_id}',function(plugin){{\n").encode() \
            + body + b'\n;\n});});\n'

    core_b = (project / 'standalone/runtime-core.js').read_bytes()
    commit_b = (project / 'standalone/runtime-commit.js').read_bytes()
    score_b = (project / 'standalone/settings-core.js').read_bytes()
    scommit_b = (project / 'standalone/settings-commit.js').read_bytes()

    def expect_launcher(*payloads):
        parts = [v14_source, b'\n;\n', core_b, b'\n;\n']
        for plugin_id, body in payloads:
            parts += [wrapped('__watchWorkshop', plugin_id, body), b'\n;\n']
        return b''.join(parts) + commit_b

    def expect_settings(*payloads):
        parts = [score_b, b'\n;\n']
        for plugin_id, body in payloads:
            parts += [wrapped('__watchWorkshopSettings', plugin_id, body), b'\n;\n']
        return b''.join(parts) + scommit_b

    # A v13 environment cannot take plugin components and keeps working as before.
    check(run14('plugin', 'kind', HIDE) == ['shared-v13'], 'v13 reports shared-v13 for plugins')
    before = snap14()
    check(run14('plugin', 'install', HIDE, ok=False) == ['SHARED_V13'], 'v13 refuses plugin install')
    check(snap14() == before, 'refused install changes nothing')

    # Migration preconditions: each failure leaves the environment byte for byte unchanged.
    (h14 / 'settings-codex_watchhide_native').write_text('1\n', encoding='utf-8', newline='\n')
    check(run14('migrate', ok=False) == ['MIGRATE_HIDDEN'], 'migration refuses while the old hide is active')
    (h14 / 'settings-codex_watchhide_native').write_text('0\n', encoding='utf-8', newline='\n')
    (h14 / 'base/settings/hook.js').write_bytes(old_settings_hook + b'// modified\n')
    check(run14('migrate', ok=False) == ['MIGRATE_PRECONDITION'], 'migration refuses an unknown settings hook')
    (h14 / 'base/settings/hook.js').write_bytes(old_settings_hook)
    check(snap14() == before and not (h14 / 'actions').exists(), 'failed preconditions changed nothing and reloaded nothing')

    qq_before = (h14 / 'base/qq/hook.js').read_bytes()
    check(run14('migrate') == ['MIGRATED'], 'migration succeeds')
    check((h14 / 'base/hook-before-v14.js').read_bytes() == v13_source, 'v13 hook backed up')
    check((h14 / 'base/settings/hook-before-v14.js').read_bytes() == old_settings_hook, 'old settings hook backed up')
    check((h14 / 'base/hook.js').read_bytes() == expect_launcher(), 'hook.js is v14 + core + commit')
    check((h14 / 'base/settings/hook.js').read_bytes() == expect_settings(), 'settings hook is the empty composite')
    check((h14 / 'base/owornate/composite.sha256').read_text().strip() == sha14(h14 / 'base/hook.js'), 'composite receipt')
    check((h14 / 'base/qq/hook.js').read_bytes() == qq_before, 'QQ companion untouched')
    check(setting14('owornate_launcher_plugins') == '{}' and setting14('owornate_settings_plugins') == '{}', 'empty masks')
    check(setting14('codex_watchhide_native') == '0', 'old state key untouched')
    check(actions14().count('kill -9 424242') == 1 and 'kill -9 7000' in actions14(), 'one Launcher reload and a Settings restart')
    check(run14('migrate', ok=False) == ['MIGRATE_PRECONDITION'], 'migration cannot run twice')
    check(run14('plugin', 'kind', HIDE) == ['shared'], 'migrated environment accepts components')
    check(run14('runtime-kind') == ['shared'], 'still the shared runtime')
    check(run14('status') == ['ready'], 'host ready after the migration reload')
    check(run14('capture-status') == ['ready'], 'capture buttons stay ready on v14')
    hook_after_migrate = (h14 / 'base/hook.js').read_bytes()
    for action, expected in (('install', ['ready', 'unavailable']), ('capture-install', ['ready', 'unavailable']),
                             ('update', ['ready', 'unavailable'])):
        reloads = reloads14()
        check(run14(action) == expected, f'v14 {action}: confirms without replacing')
        check((h14 / 'base/hook.js').read_bytes() == hook_after_migrate and reloads14() == reloads,
              f'v14 {action} never goes back to v13 or reloads')

    # Plugin lifecycle.
    check(run14('plugin', 'status', HIDE) == ['available'], 'not installed yet')
    check(run14('plugin', 'fresh', HIDE) == ['stale'], 'not installed is stale')
    check(run14('plugin', 'install', HIDE) == ['INSTALLED'], 'install')
    check(run14('plugin', 'status', HIDE) == ['disabled'], 'installs disabled')
    check((h14 / 'base/hook.js').read_bytes() == expect_launcher((HIDE, hide_hook)), 'composite carries the payload')
    check((h14 / 'base/settings/hook.js').read_bytes() == expect_settings((HIDE, hide_settings)), 'settings composite carries the payload')
    check(setting14('owornate_launcher_plugins') == '{"%s":false}' % HIDE, 'launcher mask false')
    check(run14('plugin', 'fresh', HIDE) == ['fresh'], 'fresh after install')
    (h14 / 'spid').write_text('7100\n', encoding='utf-8', newline='\n')
    (h14 / 'proc/7100').mkdir(exist_ok=True)
    (h14 / 'proc/7100/cmdline').write_bytes(b'com.android.settings' + b'\0' * 24)
    check(run14('plugin', 'enable', HIDE) == ['ENABLED'], 'enable')
    check(setting14('owornate_launcher_plugins') == '{"%s":true}' % HIDE, 'launcher mask true')
    check(setting14('owornate_settings_plugins') == '{"%s":true}' % HIDE, 'settings mask true')
    check('kill -9 7100' in actions14(), 'Settings restarted when its mask changed')
    check(run14('plugin', 'status', HIDE) == ['ready'], 'ready after the reload')
    check(run14('status') == ['ready'], 'host still ready with a plugin')
    reloads = reloads14()
    hook_enabled = (h14 / 'base/hook.js').read_bytes()
    check(run14('plugin', 'update', HIDE) == ['UPDATED'], 'update with identical payload')
    check(reloads14() == reloads and (h14 / 'base/hook.js').read_bytes() == hook_enabled,
          'identical update neither reloads nor rewrites the hook')
    check(run14('status') == ['ready'], 'identical update keeps the host ready')
    new_hook = hide_hook + b'\n// v2'
    (h14 / 'monet/plugins' / HIDE / 'hook.js').write_bytes(new_hook)
    check(run14('plugin', 'fresh', HIDE) == ['stale'], 'changed source is stale')
    check(run14('plugin', 'update', HIDE) == ['UPDATED'], 'update with a new payload')
    check((h14 / 'base/hook.js').read_bytes() == expect_launcher((HIDE, new_hook)), 'new payload deployed')
    check(reloads14() == reloads + 1 and run14('plugin', 'status', HIDE) == ['ready'], 'one more reload, ready again')
    check(run14('plugin', 'disable', HIDE) == ['DISABLED_OR_REMOVED'], 'disable')
    check(run14('plugin', 'status', HIDE) == ['disabled'], 'disabled')
    check(setting14('owornate_launcher_plugins') == '{"%s":false}' % HIDE, 'mask follows disable')
    check(run14('plugin', 'enable', HIDE) == ['ENABLED'], 're-enable')

    # A Launcher that does not confirm the runtime marker is never reported as started.
    (h14 / 'no-runtime').write_text('1', encoding='utf-8')
    (h14 / 'runtime.json').unlink()
    check(run14('plugin', 'disable', HIDE) == ['DISABLED_OR_REMOVED'], 'disable does not need the runtime marker')
    check(run14('plugin', 'enable', HIDE, ok=False) == ['START_UNCONFIRMED'], 'missing runtime marker fails the enable')
    check(run14('plugin', 'status', HIDE) == ['installed'], 'a file-level enable without a live runtime is only installed')
    (h14 / 'no-runtime').unlink()
    check(run14('plugin', 'disable', HIDE) == ['DISABLED_OR_REMOVED'] and run14('plugin', 'enable', HIDE) == ['ENABLED'],
          'recovers once the Launcher starts normally')
    check(run14('plugin', 'status', HIDE) == ['ready'], 'ready again')

    # Missing or invalid sources are refused before anything is written.
    check(run14('plugin', 'install', 'dev.example.other', ok=False) == ['PLUGIN_REQUIRED:dev.example.other'], 'missing source refused')
    check(run14('plugin', 'install', 'Bad.ID', ok=False) == ['INVALID_FEATURE'], 'bad id refused')
    check(run14('plugin', 'install', 'dev.owornate.monet', ok=False) == ['INVALID_FEATURE'], 'official id refused')

    check(run14('plugin', 'disable', HIDE) == ['DISABLED_OR_REMOVED'], 'disable before removal')
    check(run14('plugin', 'uninstall', HIDE) == ['DISABLED_OR_REMOVED'], 'uninstall')
    check((h14 / 'base/hook.js').read_bytes() == expect_launcher(), 'composite back to empty')
    check((h14 / 'base/settings/hook.js').read_bytes() == expect_settings(), 'settings composite back to empty')
    check(run14('plugin', 'status', HIDE) == ['available'] and setting14('owornate_launcher_plugins') == '{}', 'removed')
    check(not (h14 / 'base/owornate/payloads' / HIDE).exists(), 'payload files removed')

    # Rollback restores the exact old files and removes every v14 trace.
    check(run14('rollback-v13') == ['ROLLED_BACK'], 'rollback')
    check((h14 / 'base/hook.js').read_bytes() == v13_source, 'v13 restored byte for byte')
    check((h14 / 'base/settings/hook.js').read_bytes() == old_settings_hook, 'old settings hook restored')
    check(not (h14 / 'base/owornate').exists(), 'owornate state removed')
    check(setting14('owornate_launcher_plugins') is None and setting14('owornate_settings_plugins') is None, 'masks removed')
    check((h14 / 'base/qq/hook.js').read_bytes() == qq_before, 'QQ companion untouched by rollback')
    check(run14('plugin', 'kind', HIDE) == ['shared-v13'], 'v13 again after rollback')

    print(f'Widget host: {count}/{count} checks passed (simulated Android)')

