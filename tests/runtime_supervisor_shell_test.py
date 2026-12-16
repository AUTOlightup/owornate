"""Run the production supervisor loop in real background shell processes.

Only Android/Frida step functions and device paths are adapted. The run loop,
PID ownership check, /proc starttime, event log and TERM cleanup stay real.
"""
from pathlib import Path
import argparse
import subprocess
import tempfile
import time


parser = argparse.ArgumentParser()
parser.add_argument('--bash', default=r'C:\Program Files\Git\bin\bash.exe')
args = parser.parse_args()
project = Path(__file__).resolve().parents[1]
source = (project / 'standalone/runtime-service.sh').read_text(encoding='utf-8')


def wait_for(predicate, process):
    deadline = time.monotonic() + 10
    while time.monotonic() < deadline:
        if predicate():
            return
        assert process.poll() is None, 'supervisor exited before completing its loop'
        time.sleep(.05)
    raise AssertionError('supervisor did not reach the expected loop state')


with tempfile.TemporaryDirectory(prefix='owornate-supervisor-') as scratch:
    for mode in ('launcher', 'settings', 'systemui'):
        root = Path(scratch) / mode
        base = root / 'base'
        (base / 'modules').mkdir(parents=True)
        (base / 'payloads/widgets').mkdir(parents=True)
        (base / 'modules/widgets').touch()
        (base / 'payloads/widgets/hook.js').write_text('// widget fixture\n')
        if mode == 'settings':
            (base / 'modules/dev.example.settings').mkdir()
            (base / 'modules/dev.example.settings/installed').touch()
            (base / 'payloads/dev.example.settings').mkdir()
            (base / 'payloads/dev.example.settings/settings.js').write_text('// settings fixture\n')
            (base / 'settings-hook.js').write_text('// composite fixture\n')
        elif mode == 'systemui':
            (base / 'modules/dev.example.systemui').mkdir()
            (base / 'modules/dev.example.systemui/installed').touch()
            (base / 'payloads/dev.example.systemui').mkdir()
            (base / 'payloads/dev.example.systemui/systemui.js').write_text('// systemui fixture\n')
            (base / 'systemui-hook.js').write_text('// composite fixture\n')
        text = source.replace('BASE=/data/local/tmp/watchworkshop-runtime', 'BASE=./base')
        text = text.replace('/data/local/tmp/watchhide/hook.js', './shared-hook.js')
        text = text.replace('/data/local/tmp/watch-monet/hook.js', './legacy-hook.js')
        dispatch = '[ "$(id -u)" = 0 ]'
        assert dispatch in text
        adapters = '''
# Platform adapters; loop scheduling and ownership are production code.
id() { echo 0; }
sleep() { /usr/bin/sleep 0.05; }
launcher_step() { echo launcher >> "$BASE/steps"; }
settings_step() { echo settings >> "$BASE/steps"; }
systemui_step() { echo systemui >> "$BASE/steps"; }
'''
        text = text.replace(dispatch, adapters + '\n' + dispatch, 1)
        script = base / 'runtime-service.sh'
        script.write_text(text, encoding='utf-8', newline='\n')

        def steps():
            file = base / 'steps'
            return file.read_text().splitlines() if file.exists() else []

        def launch():
            return subprocess.Popen([args.bash, '--noprofile', '--norc', './base/runtime-service.sh', 'run'],
                                    cwd=root, stdout=output, stderr=output)

        def signal_term():
            pid = (base / 'service.pid').read_text().strip()
            assert pid.isdecimal() and int(pid) > 1
            subprocess.run([args.bash, '--noprofile', '--norc', '-c', 'kill -TERM ' + pid],
                           cwd=root, check=True, timeout=10)

        with (root / 'output.log').open('w') as output:
            process = launch()
            try:
                wait_for(lambda: steps().count('launcher') >= 3, process)
                assert process.poll() is None
                pid = (base / 'service.pid').read_text().strip()
                assert (base / 'service.start').read_text().strip().isdecimal()
                assert 'service start pid=' + pid + '\n' in (base / 'service.log').read_text()
                if mode == 'settings':
                    assert steps().count('settings') >= 10, 'Settings must run between Launcher checks'
                    assert 'systemui' not in steps()
                elif mode == 'systemui':
                    assert steps().count('systemui') >= 10, 'SystemUI must run between Launcher checks'
                    assert 'settings' not in steps()
                else:
                    assert 'settings' not in steps()
                    assert 'systemui' not in steps()
                signal_term()
                assert process.wait(timeout=10) == 0
                assert not any((base / name).exists() for name in ('service.pid', 'service.start', 'service.lock'))
                print('PASS', root.name, 'stays alive across multiple cycles and cleans up on TERM')

                # A superseded process must exit without deleting the new owner's files.
                (base / 'steps').unlink()
                process = launch()
                wait_for(lambda: steps().count('launcher') >= 2, process)
                (base / 'service.pid').write_text('0\n')
                assert process.wait(timeout=10) == 0
                assert (base / 'service.pid').read_text() == '0\n'
                assert (base / 'service.start').exists() and (base / 'service.lock').is_dir()
                print('PASS', root.name, 'exits when ownership changes without clearing the new owner')
            finally:
                if process.poll() is None:
                    process.terminate()
                    process.wait(timeout=10)

print('runtime_supervisor_shell_test: 6 scenarios passed')

# Exercise selinux_patched() and exec_inject() directly from production runtime-service.sh.
with tempfile.TemporaryDirectory(prefix='owornate-selinux-iso-') as iso_scratch:
    iso_root = Path(iso_scratch)
    bin_dir = iso_root / 'bin'
    selinux_dir = iso_root / 'selinux'
    bin_dir.mkdir()
    selinux_dir.mkdir()
    trace_file = iso_root / 'trace.log'
    inject_stub = iso_root / 'frida-inject'
    inject_stub.write_text('#!/bin/sh\necho "INJECT:$*" >> "' + trace_file.as_posix() + '"\n', encoding='utf-8', newline='\n')
    inject_stub.chmod(0o755)
    unshare_stub = bin_dir / 'unshare'
    unshare_stub.write_text(
        '#!/bin/sh\n'
        'if [ "${4:-}" = "true" ]; then exit 0; fi\n'
        'echo "UNSHARE:$*" >> "' + trace_file.as_posix() + '"\n'
        'shift 3\n'
        'exec "$@"\n',
        encoding='utf-8', newline='\n',
    )
    unshare_stub.chmod(0o755)
    mount_stub = bin_dir / 'mount'
    mount_stub.write_text('#!/bin/sh\necho "MOUNT:$*" >> "' + trace_file.as_posix() + '"\n', encoding='utf-8', newline='\n')
    mount_stub.chmod(0o755)

    harness_script = source.replace('BASE=/data/local/tmp/watchworkshop-runtime', 'BASE=./base')
    harness_script = harness_script.replace('/sys/fs/selinux/', selinux_dir.as_posix() + '/')
    harness_script = harness_script.replace('/vendor/bin/busybox', (iso_root / 'no-busybox').as_posix())
    harness_script = harness_script.replace('/system/bin/sh', '/bin/sh')
    harness_script = harness_script.replace('mount -o bind', './bin/mount -o bind')
    harness_script = harness_script.replace(
        '[ "$(id -u)" = 0 ] || { echo \'Root adbd required\'; exit 1; }',
        'id() { echo 0; }\n[ "$(id -u)" = 0 ] || { echo \'Root adbd required\'; exit 1; }',
        1,
    )
    harness_script = harness_script.replace(
        'case "${1:-status}" in',
        'INJECT="' + inject_stub.as_posix() + '"\n'
        'if [ "${1:-}" = "__test_exec_inject" ]; then shift; exec_inject "$@"; fi\n'
        'case "${1:-status}" in',
        1,
    )
    (iso_root / 'base').mkdir()
    test_sh = iso_root / 'runtime-service.sh'
    test_sh.write_text(harness_script, encoding='utf-8', newline='\n')
    env = {'PATH': './bin:/usr/bin:/bin', 'MSYS_NO_PATHCONV': '1'}

    # 1) Fallback when /sys/fs/selinux/load is absent -> direct exec.
    subprocess.run([args.bash, '--noprofile', '--norc', test_sh.as_posix(), '__test_exec_inject', 'inject', '-p', '100'], check=True, env=env, cwd=iso_root, timeout=10)
    assert trace_file.read_text().splitlines() == ['INJECT:-p 100']

    # 2) Policy lacks frida_memfd: inject runs directly, version still isolates.
    trace_file.write_text('', encoding='utf-8')
    (selinux_dir / 'load').write_text('', encoding='utf-8')
    (selinux_dir / 'policy').write_bytes(b'dummy_policy_only')
    subprocess.run([args.bash, '--noprofile', '--norc', test_sh.as_posix(), '__test_exec_inject', 'inject', '-p', '101'], check=True, env=env, cwd=iso_root, timeout=10)
    assert trace_file.read_text().splitlines() == ['INJECT:-p 101']

    trace_file.write_text('', encoding='utf-8')
    subprocess.run([args.bash, '--noprofile', '--norc', test_sh.as_posix(), '__test_exec_inject', 'version', '--version'], check=True, env=env, cwd=iso_root, timeout=10)
    lines = trace_file.read_text().splitlines()
    assert len(lines) == 3 and lines[0].startswith('UNSHARE:-m --propagation slave /bin/sh -c') and lines[1].startswith('MOUNT:-o bind /dev/null ') and lines[2] == 'INJECT:--version'

    # 3) Policy has both frida_memfd and frida_file: inject isolates via unshare + bind /dev/null.
    trace_file.write_text('', encoding='utf-8')
    (selinux_dir / 'policy').write_bytes(b'hdr\x00frida_memfd\x00frida_file\x00end')
    subprocess.run([args.bash, '--noprofile', '--norc', test_sh.as_posix(), '__test_exec_inject', 'inject', '-p', '102', '-e'], check=True, env=env, cwd=iso_root, timeout=10)
    lines = trace_file.read_text().splitlines()
    assert len(lines) == 3 and lines[0].startswith('UNSHARE:-m --propagation slave /bin/sh -c') and lines[1].startswith('MOUNT:-o bind /dev/null ') and lines[2] == 'INJECT:-p 102 -e'

print('runtime_supervisor_shell_test: 4 selinux isolation scenarios passed')
