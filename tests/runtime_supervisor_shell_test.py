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
