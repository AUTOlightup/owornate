'use strict';
// Exercises shared-v14 SystemUI composition without QQ on the independent-runtime path and
// with the existing qq hook/supervisor contract on the shared path.
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

const bash = process.argv[2] || 'C:\\Program Files\\Git\\bin\\bash.exe';
const project = path.join(__dirname, '..');
const source = fs.readFileSync(path.join(project, 'widget-host/widget-manage.sh'), 'utf8');
const sha = value => crypto.createHash('sha256').update(value).digest('hex');
let checks = 0;
function ok(condition, label) { assert.ok(condition, label); checks++; }
function eq(actual, expected, label) { assert.deepEqual(actual, expected, label); checks++; }

const V14 = '// fixture shared base\n', CORE = '// launcher core\n', COMMIT = '// launcher commit\n';
const SCORE = '// settings core\n', SCOMMIT = '// settings commit\n';
const UCORE = '// systemui core\n', UCOMMIT = '// systemui commit\n';
const QQ = '// qq base v3\nJava.perform(function () { /* qq */ });\n';
const THEME = 'PK\nfixture theme\n';
const ID = 'dev.example.systemui';

function harness(name) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'owo-systemui-' + name + '-'));
  const w = (rel, value) => {
    const file = path.join(root, rel);
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, value);
  };
  const proc = (pid, pkg) => {
    w('proc/' + pid + '/cmdline', pkg + '\0');
    w('proc/' + pid + '/stat', '123 (' + pkg + ') S' + ' 0'.repeat(18) + ' ' + (3000 + pid) + '\n');
    w('proc/' + pid + '/maps', 'frida-agent-32.so\n');
  };
  ['base/qq', 'base/settings', 'base/owornate', 'source/widget-host', 'source/monet/plugins/' + ID,
    'source/shared-qq', 'settings', 'bin', 'proc'].forEach(d => fs.mkdirSync(path.join(root, d), { recursive: true }));
  w('base/hook.js', V14); w('base/injected.marker', 'pid=5000 at=fixture\n');
  w('source/widget-host/WatchHide-Launcher-Hook-v14.js', V14);
  w('source/monet/runtime-core.js', CORE); w('source/monet/runtime-commit.js', COMMIT);
  w('source/monet/settings-core.js', SCORE); w('source/monet/settings-commit.js', SCOMMIT);
  w('source/monet/systemui-core.js', UCORE); w('source/monet/systemui-commit.js', UCOMMIT);
  w('source/theme.jar', THEME);
  w('base/qq/hook.js', QQ);
  w('source/monet/plugins/' + ID + '/hook.js', '// launcher payload\nplugin.id;\n');
  w('source/monet/plugins/' + ID + '/settings.js', '// settings payload\nplugin.id;\n');
  w('source/monet/plugins/' + ID + '/systemui.js', '// systemui payload\nplugin.id;\n');
  w('lpid', '5000\n'); proc(5000, 'com.heytap.wearable.launcher');
  w('uipid', '6000\n'); proc(6000, 'com.heytap.wearable.systemui');
  const stub = (name, body) => { w('bin/' + name, '#!/bin/sh\n' + body); fs.chmodSync(path.join(root, 'bin', name), 0o755); };
  stub('getprop', 'case "$1" in ro.product.model) echo OW20W1;; ro.build.display.id) echo OW20W1_11_A.92;; esac\n');
  stub('id', 'echo 0\n');
  stub('pidof', 'case "$1" in com.heytap.wearable.launcher) cat "$SIM_ROOT/lpid";; com.android.settings) cat "$SIM_ROOT/spid" 2>/dev/null;; com.heytap.wearable.systemui) cat "$SIM_ROOT/uipid";; esac\n');
  stub('sleep', 'exit 0\n'); stub('chown', 'exit 0\n');
  stub('am', 'exit 0\n');
  stub('mv', 'if [ -f "$SIM_ROOT/fail-base-publish" ] && [ "$3" = "./base/qq/hook.base.js" ]; then rm -f "$SIM_ROOT/fail-base-publish"; exit 5; fi\nexec /usr/bin/mv "$@"\n');
  stub('settings', 'case "$1" in get) cat "$SIM_ROOT/settings/$3" 2>/dev/null || echo null;; put) printf "%s\\n" "$4" >"$SIM_ROOT/settings/$3";; delete) rm -f "$SIM_ROOT/settings/$3";; esac\n');
  let text = source;
  const set = (key, value) => {
    const re = new RegExp('^' + key + '=.*$', 'm');
    assert.ok(re.test(text), key);
    text = text.replace(re, key + '=' + value);
  };
  set('V14', sha(V14)); set('V14_LEN', String(Buffer.byteLength(V14))); set('THEME', sha(THEME));
  set('CORE_SHA', sha(CORE)); set('COMMIT_SHA', sha(COMMIT));
  set('SETTINGS_CORE_SHA', sha(SCORE)); set('SETTINGS_COMMIT_SHA', sha(SCOMMIT));
  set('SYSTEMUI_CORE_SHA', sha(UCORE)); set('SYSTEMUI_COMMIT_SHA', sha(UCOMMIT));
  set('QQ_BASE_KNOWN', sha(QQ));
  text = text.replace('BASE=/data/local/tmp/watchhide', 'BASE=./base')
    .replace('SOURCE=/data/user/0/dev.codex.watchworkshop/files/widget-host', 'SOURCE=./source/widget-host')
    .replace('MONET_SRC=/data/user/0/dev.codex.watchworkshop/files/monet', 'MONET_SRC=./source/monet')
    .replace('RUNTIME_JSON=/data/user_de/0/$LAUNCHER/files/watchworkshop-runtime.json', 'RUNTIME_JSON=./runtime.json')
    .replace('UIMARK=/data/user_de/0/$SYSTEMUI_PKG/files/watchworkshop-systemui.json', 'UIMARK=./systemui-marker.json')
    .replace('QQ_BASE_SOURCE=/data/user/0/dev.codex.watchworkshop/files/shared-qq/qq-hook.js', 'QQ_BASE_SOURCE=./source/shared-qq/qq-hook.js')
    .replace('/data/local/tmp/watchface-theme/theme.jar', './source/theme.jar')
    .split('/proc/').join('./proc/');
  text = text.replace('#!/system/bin/sh\n', `#!/system/bin/sh
export PATH="$PWD/bin:$PATH"
export SIM_ROOT="$PWD"
kill() {
  echo "kill $*" >>"$SIM_ROOT/actions"
  [ "$1" = -9 ] || return 0
  if [ "$2" = "$(cat "$SIM_ROOT/lpid")" ]; then
    n=$(($2 + 1)); printf '%s\\n' "$n" >"$SIM_ROOT/lpid"; mkdir -p "$SIM_ROOT/proc/$n"
    printf 'com.heytap.wearable.launcher\\0' >"$SIM_ROOT/proc/$n/cmdline"
    printf '123 (x) S 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 %s\\n' "$((3000+n))" >"$SIM_ROOT/proc/$n/stat"
    ext=$(cat "$SIM_ROOT/settings/owornate_launcher_plugins" 2>/dev/null || echo '{}')
    printf '{"version":2,"pid":%s,"error":"","monet":false,"widgets":false,"capture":false,"extensions":%s}\\n' "$n" "$ext" >"$SIM_ROOT/runtime.json"
    printf 'pid=%s mode=eternalize at=fixture\\n' "$n" >"$SIM_ROOT/base/injected.marker"
  elif [ "$2" = "$(cat "$SIM_ROOT/spid" 2>/dev/null)" ]; then rm -f "$SIM_ROOT/spid"
  elif [ "$2" = "$(cat "$SIM_ROOT/uipid")" ]; then
    if [ -f "$SIM_ROOT/fail-systemui-restart" ]; then rm -f "$SIM_ROOT/fail-systemui-restart"; return 0; fi
    n=$(($2 + 1)); printf '%s\\n' "$n" >"$SIM_ROOT/uipid"; mkdir -p "$SIM_ROOT/proc/$n"
    printf 'com.heytap.wearable.systemui\\0' >"$SIM_ROOT/proc/$n/cmdline"
    printf '123 (x) S 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 %s\\n' "$((4000+n))" >"$SIM_ROOT/proc/$n/stat"
    if grep -q __watchWorkshopSystemUI "$SIM_ROOT/base/qq/hook.js" 2>/dev/null; then
      ext=$(cat "$SIM_ROOT/settings/owornate_systemui_plugins" 2>/dev/null || echo '{}')
      printf '{"version":1,"pid":%s,"error":"","extensions":%s}\\n' "$n" "$ext" >"$SIM_ROOT/systemui-marker.json"
    else rm -f "$SIM_ROOT/systemui-marker.json"; fi
  fi
}
`);
  w('source/widget-manage.sh', text);
  const read = rel => { try { return fs.readFileSync(path.join(root, rel), 'utf8'); } catch (_) { return null; } };
  return {
    root, w, read,
    run(...args) {
      const r = spawnSync(bash, ['--noprofile', '--norc', './source/widget-manage.sh', ...args],
        { cwd: root, encoding: 'utf8', timeout: 60000 });
      return { code: r.status, out: ((r.stdout || '') + (r.stderr || '')).trim() };
    },
    ok(...args) {
      const r = this.run(...args);
      assert.equal(r.code, 0, args.join(' ') + ': ' + r.out);
      checks++;
      return r.out;
    },
    setting(key) { const v = this.read('settings/' + key); return v === null ? null : v.trim(); },
    actions() { return this.read('actions') || ''; },
    clearActions() { fs.rmSync(path.join(root, 'actions'), { force: true }); },
    cleanup() { fs.rmSync(root, { recursive: true, force: true }); }
  };
}

const wrap = (global, id, body) => 'Java.perform(function(){globalThis.' + global +
  ".register('" + id + "',function(plugin){\n" + body + '\n;\n});});\n';
const wrapUI = body => 'Java.perform(function(){globalThis.__watchWorkshopSystemUI.register(\'' + ID +
  "',function(plugin){\n" + body + '\n;\n});});\n';

{
  const h = harness('main');
  try {
    eq(h.ok('plugin', 'kind', ID), 'shared', 'existing v14 shared runtime recognized');
    eq(h.ok('plugin', 'install', ID), 'INSTALLED', 'install all three app-v1 components');
    ok(fs.existsSync(path.join(h.root, 'base/qq/hook.base.js')), 'first use preserves the QQ base sidecar');
    eq(h.read('base/qq/base.sha256'), sha(QQ) + '\n', 'QQ base receipt');
    eq(h.read('base/qq/hook.js'), QQ + '\n;\n' + UCORE + '\n;\n' + wrapUI('// systemui payload\nplugin.id;\n') +
      '\n;\n' + UCOMMIT, 'SystemUI composite preserves QQ base bytes');
    eq(h.setting('owornate_systemui_plugins'), '{"' + ID + '":false}', 'install starts SystemUI payload disabled');

    h.clearActions();
    eq(h.ok('plugin', 'enable', ID), 'ENABLED', 'enable all three components');
    ok(h.actions().includes('kill -9 6001'), 'SystemUI restarted after mask change');
    eq(h.setting('owornate_systemui_plugins'), '{"' + ID + '":true}', 'SystemUI mask enabled');
    eq(h.ok('plugin', 'status', ID), 'ready', 'all targets ready');

    const before = h.read('base/qq/hook.js');
    h.clearActions();
    eq(h.ok('plugin', 'update', ID), 'UPDATED', 'unchanged composite update');
    eq(h.read('base/qq/hook.js'), before, 'unchanged update keeps composite bytes');
    ok(!h.actions().includes('kill -9 6002'), 'unchanged update leaves SystemUI running');

    h.w('source/monet/plugins/' + ID + '/systemui.js', '// systemui payload v2\nplugin.id;\n');
    h.clearActions();
    eq(h.ok('plugin', 'update', ID), 'UPDATED', 'changed SystemUI payload update');
    ok(h.actions().includes('kill -9 6002'), 'changed payload restarts SystemUI via existing supervisor');

    const candidate = '// upgraded qq base\nJava.perform(function () { /* qq v4 */ });\n';
    h.w('source/shared-qq/qq-hook.js', candidate);
    const rejected = h.run('systemui-base-install', sha('wrong'));
    ok(rejected.code !== 0 && rejected.out.includes('BASE_HASH_MISMATCH'), 'base upgrade rejects an explicit SHA mismatch');
    eq(h.read('base/qq/hook.base.js'), QQ, 'rejected base upgrade does not replace the current base');
    h.clearActions();
    eq(h.ok('systemui-base-install', sha(candidate)), 'BASE_APPLIED', 'explicit QQ base integration');
    eq(h.read('base/qq/hook.base.js'), candidate, 'candidate base stored byte-for-byte');
    eq(h.read('base/qq/base.sha256'), sha(candidate) + '\n', 'candidate base receipt');
    ok(h.read('base/qq/hook.js').startsWith(candidate + '\n;\n' + UCORE), 'existing SystemUI payload recomposed over upgraded base');
    ok(h.actions().includes('kill -9 6003'), 'base upgrade reloads SystemUI once');

    const unchangedBase = h.read('base/qq/hook.js');
    h.clearActions();
    eq(h.ok('systemui-base-install', sha(candidate)), 'BASE_APPLIED', 'same base is idempotent');
    eq(h.read('base/qq/hook.js'), unchangedBase, 'idempotent base call preserves composite');
    ok(!h.actions().includes('kill -9 6004'), 'idempotent base call leaves SystemUI running');

    const rejectedCandidate = '// rejected qq base\n';
    h.w('source/shared-qq/qq-hook.js', rejectedCandidate);
    h.w('source/monet/systemui-commit.js', '// invalid commit fixture\n');
    const failedApply = h.run('systemui-base-install', sha(rejectedCandidate));
    ok(failedApply.code !== 0 && failedApply.out.includes('BASE_APPLY_FAILED'), 'base apply failure is reported');
    eq(h.read('base/qq/hook.base.js'), candidate, 'failed recompose restores the previous base');
    eq(h.read('base/qq/hook.js'), unchangedBase, 'failed recompose restores the previous composite');
    h.w('source/monet/systemui-commit.js', UCOMMIT);

    // An old publisher package without hooks/systemui.js must withdraw the component and mask.
    fs.rmSync(path.join(h.root, 'source/monet/plugins/' + ID + '/systemui.js'));
    h.clearActions();
    eq(h.ok('plugin', 'update', ID), 'UPDATED', 'rollback to old package without SystemUI payload');
    ok(!fs.existsSync(path.join(h.root, 'base/owornate/payloads/' + ID + '/systemui.js')), 'old payload removed');
    ok(!fs.existsSync(path.join(h.root, 'base/owornate/systemui.sha256')), 'old composite receipt removed');
    eq(h.setting('owornate_systemui_plugins'), '{}', 'old rollback clears SystemUI mask');
    eq(h.read('base/qq/hook.js'), candidate, 'old rollback restores current QQ base');
    ok(h.actions().includes('kill -9 6005'), 'old rollback reloads SystemUI to unload the removed payload');

    eq(h.ok('plugin', 'uninstall', ID), 'DISABLED_OR_REMOVED', 'uninstall last resident module');
    ok(!fs.existsSync(path.join(h.root, 'base/owornate/modules/' + ID)), 'last module record removed');
    ok(!fs.existsSync(path.join(h.root, 'base/owornate/payloads/' + ID)), 'last payload removed');
    eq(h.setting('owornate_systemui_plugins'), '{}', 'last module leaves an empty SystemUI mask');
    eq(h.read('base/qq/hook.js'), candidate, 'last module leaves the preserved QQ base loaded');
  } finally { h.cleanup(); }
}

{
  const h = harness('base-only');
  const candidate = '// standalone base candidate\n';
  try {
    h.w('source/shared-qq/qq-hook.js', candidate);
    h.w('base/qq/hook.js', '// unrecognized production component\n');
    const rejected = h.run('systemui-base-install', sha(candidate));
    ok(rejected.code !== 0 && rejected.out.includes('BASE_STATE_INVALID'), 'first base update rejects unknown existing hook');
    eq(h.read('base/qq/hook.js'), '// unrecognized production component\n', 'unknown original remains untouched');
    h.w('base/qq/hook.js', QQ);
    h.w('base/qq/hook.base.js', QQ);
    h.w('base/qq/base.sha256', sha(QQ)+'\n');
    h.w('fail-base-publish', '1');
    const failedWrite = h.run('systemui-base-install', sha(candidate));
    ok(failedWrite.code !== 0 && failedWrite.out.includes('BASE_APPLY_FAILED'), 'publication failure enters rollback: ' + failedWrite.out);
    eq(h.read('base/qq/hook.base.js'), QQ, 'failed publication retains original base');
    eq(h.read('base/qq/hook.js'), QQ, 'failed publication retains original hook');
    h.w('fail-systemui-restart', '1');
    const failedReload = h.run('systemui-base-install', sha(candidate));
    ok(failedReload.code !== 0 && failedReload.out.includes('BASE_APPLY_FAILED'), 'base-only reload failure enters rollback');
    eq(h.read('base/qq/hook.base.js'), QQ, 'failed reload restores base');
    eq(h.read('base/qq/hook.js'), QQ, 'failed reload restores hook');
    eq(h.read('base/qq/base.sha256'), sha(QQ)+'\n', 'failed reload restores receipt');
    eq(h.ok('systemui-base-install', sha(candidate)), 'BASE_APPLIED', 'base-only explicit update succeeds');
    eq(h.read('base/qq/hook.js'), candidate, 'base-only hook exact candidate');
    eq(h.read('base/hook.js'), V14, 'QQ update does not republish Launcher');
  } finally { h.cleanup(); }
}
console.log('runtime_systemui_shared_test: OK (' + checks + ' checks)');
