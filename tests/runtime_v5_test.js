'use strict';
// Exercises the v5 additions of standalone/runtime-manage.sh on a simulated host:
// Settings/SystemUI payloads of third-party modules, their published composites and masks,
// process restarts, in-place v4 use, and migration from known v5 layouts.
// Fixed device paths and public pins are rewritten into a temporary root; the supervisor
// is a stub. Run from PowerShell:  node tests/runtime_v5_test.js [path-to-bash]
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

const bash = process.argv[2] || 'C:\\Program Files\\Git\\bin\\bash.exe';
const runtimeSection = process.env.OW_RUNTIME_SECTION || 'all';
const project = path.join(__dirname, '..');
const managerSource = fs.readFileSync(path.join(project, 'standalone', 'runtime-manage.sh'), 'utf8');
const serviceSource = fs.readFileSync(path.join(project, 'standalone', 'runtime-service.sh'), 'utf8');
const sha = data => crypto.createHash('sha256').update(data).digest('hex');
let checks = 0;
function ok(condition, label) { assert.ok(condition, label); checks++; }
function eq(actual, expected, label) { assert.deepEqual(actual, expected, label); checks++; }
function assignment(name) {
  const match = new RegExp('^' + name + '=(\\S+)$', 'm').exec(managerSource);
  assert.ok(match, 'missing ' + name);
  return match[1];
}

// Pins in the real script match the real foundation files.
for (const [name, file] of [['CORE_SHA', 'runtime-core.js'], ['COMMIT_SHA', 'runtime-commit.js'],
  ['SERVICE_SHA', 'runtime-service.sh'], ['SETTINGS_CORE_SHA', 'settings-core.js'], ['SETTINGS_COMMIT_SHA', 'settings-commit.js'],
  ['SYSTEMUI_CORE_SHA', 'systemui-core.js'], ['SYSTEMUI_COMMIT_SHA', 'systemui-commit.js']]) {
  eq(assignment(name), sha(fs.readFileSync(path.join(project, 'standalone', file))), name + ' matches ' + file);
}
eq(assignment('V4_SERVICE_SHA'), 'a474d0e4a2c395e694b7ea8fc3e2e3fdbd19bf2312aff504cc70a0df70e80841', 'released v4 service pin retained');
eq(assignment('V5_PREVIOUS_SERVICE_SHA'), 'b86aa2c9eca3e8c7bfbc00b3d60775e77949d5455d3a77fc51e56da074017f1e', 'code40 v5 service pin retained exactly');
eq(assignment('V5_BEFORE_SYSTEMUI_SERVICE_SHA'), '0fe04506164c59241a8bd5193c4788d03ea67295b060697b762c0be9ac38294f', 'pre-SystemUI source service pin retained exactly');
ok(/settings_live=/.test(serviceSource) && /settings-hook\.js/.test(serviceSource), 'supervisor reports and injects the Settings composite');
ok(/systemui_live=/.test(serviceSource) && /systemui-hook\.js/.test(serviceSource), 'supervisor reports and injects the SystemUI composite');

const CORE = 'fixture core\n', COMMIT = 'fixture commit\n';
const SCORE = 'fixture settings core\n', SCOMMIT = 'fixture settings commit\n';
const UCORE = 'fixture systemui core\n', UCOMMIT = 'fixture systemui commit\n';
const FRIDA = 'fixture frida\n';
const HIDE = 'dev.owornate.hide', OTHER = 'dev.example.plain';
const PAYLOAD = { [HIDE]: '// hide launcher\nplugin.ok = 1;', [OTHER]: '// plain launcher\n', capture: '// capture\n' };
const SETTINGS_PAYLOAD = '// hide settings\nplugin.settings = 1;\n';
const serviceStub = v => `#!/bin/sh
# fixture supervisor ${v}
BASE="$SIM_ROOT/base"
case "\${1:-status}" in
  ensure)
    p=$(cat "$SIM_ROOT/pid")
    ext=$(cat "$SIM_ROOT/settings/owornate_launcher_plugins" 2>/dev/null || echo '{}')
    c=false; [ -f "$BASE/modules/capture" ] && [ ! -f "$BASE/modules/capture.disabled" ] && c=true
    printf '{"version":2,"pid":%s,"error":"","monet":false,"widgets":false,"capture":%s,"extensions":%s}\\n' "$p" "$c" "$ext" >"$SIM_ROOT/marker.json"
    exit 0;;
  stop) exit 0;;
  status) echo 'service_pid='; exit 0;;
esac
`;
const V5_SERVICE = serviceStub('v5'), V4_SERVICE = serviceStub('v4');
const PREVIOUS_SERVICE = serviceStub('code40-v5');

function harness(name) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'owo-v5-' + name + '-'));
  const dirs = ['base/modules', 'source/plugins', 'shared', 'legacy', 'settings', 'bin', 'proc'];
  dirs.forEach(d => fs.mkdirSync(path.join(root, d), { recursive: true }));
  const w = (rel, text) => { fs.mkdirSync(path.dirname(path.join(root, rel)), { recursive: true }); fs.writeFileSync(path.join(root, rel), text); };
  const proc = (pid, pkg) => {
    w('proc/' + pid + '/cmdline', pkg + '\0\0\0\0');
    w('proc/' + pid + '/stat', '123 (' + pkg + ') S' + ' 0'.repeat(18) + ' ' + (1000 + pid) + '\n');
    w('proc/' + pid + '/maps', '');
  };
  w('pid', '4000\n'); proc(4000, 'com.heytap.wearable.launcher');
  w('spid', '7000\n'); proc(7000, 'com.android.settings');
  w('uipid', '8100\n'); proc(8100, 'com.heytap.wearable.systemui');
  w('base/frida-inject', FRIDA); w('base/manager-ready', '');
  w('source/runtime-core.js', CORE); w('source/runtime-commit.js', COMMIT);
  w('source/runtime-service.sh', V5_SERVICE);
  w('source/settings-core.js', SCORE); w('source/settings-commit.js', SCOMMIT);
  w('source/systemui-core.js', UCORE); w('source/systemui-commit.js', UCOMMIT);
  for (const id of Object.keys(PAYLOAD)) w('source/plugins/' + id + '/hook.js', PAYLOAD[id]);
  w('source/plugins/' + HIDE + '/settings.js', SETTINGS_PAYLOAD);
  const stub = (cmd, body) => { w('bin/' + cmd, '#!/bin/sh\n' + body); fs.chmodSync(path.join(root, 'bin', cmd), 0o755); };
  stub('getprop', 'case "$1" in ro.product.model) echo OW20W1;; ro.build.display.id) echo OW20W1_11_A.92;; ro.build.version.sdk) echo 27;; ro.product.cpu.abi) echo armeabi-v7a;; esac\n');
  stub('id', 'echo 0\n');
  stub('pidof', 'case "$1" in com.heytap.wearable.launcher) cat "$SIM_ROOT/pid";; com.android.settings) cat "$SIM_ROOT/spid" 2>/dev/null;; com.heytap.wearable.systemui) cat "$SIM_ROOT/uipid" 2>/dev/null;; esac; exit 0\n');
  stub('sleep', 'exit 0\n'); stub('chown', 'exit 0\n'); stub('setsid', 'exec "$@"\n');
  stub('am', 'echo "am $*" >>"$SIM_ROOT/actions"\n');
  stub('settings', 'case "$1" in get) cat "$SIM_ROOT/settings/$3" 2>/dev/null || echo null;; put) printf "%s\\n" "$4" >"$SIM_ROOT/settings/$3";; esac\n');
  let text = managerSource;
  const set = (key, value) => {
    const pattern = new RegExp('^' + key + '=\\S+$', 'm');
    assert.ok(pattern.test(text), key);
    text = text.replace(pattern, key + '=' + value);
  };
  set('CORE_SHA', sha(CORE)); set('COMMIT_SHA', sha(COMMIT)); set('SERVICE_SHA', sha(V5_SERVICE));
  set('V4_SERVICE_SHA', sha(V4_SERVICE)); set('SETTINGS_CORE_SHA', sha(SCORE)); set('SETTINGS_COMMIT_SHA', sha(SCOMMIT));
  set('SYSTEMUI_CORE_SHA', sha(UCORE)); set('SYSTEMUI_COMMIT_SHA', sha(UCOMMIT));
  set('V5_PREVIOUS_SERVICE_SHA', sha(PREVIOUS_SERVICE));
  set('V5_BEFORE_SYSTEMUI_SERVICE_SHA', sha(PREVIOUS_SERVICE));
  set('FRIDA_SHA', sha(FRIDA));
  text = text.replace('BASE=/data/local/tmp/watchworkshop-runtime', 'BASE=./base')
    .replace('SOURCE=/data/user/0/dev.codex.watchworkshop/files/monet', 'SOURCE=./source')
    .replace('SHARED=/data/local/tmp/watchhide/hook.js', 'SHARED=./shared/hook.js')
    .replace('LEGACY=/data/local/tmp/watch-monet/hook.js', 'LEGACY=./legacy/hook.js')
    .replace('MARK=/data/user_de/0/com.heytap.wearable.launcher/files/watchworkshop-runtime.json', 'MARK=./marker.json')
    .replace('/data/user_de/0/$SYSTEMUI_PKG/files/watchworkshop-systemui.json', './systemui-marker.json')
    .replace('/data/user_de/0/$SETTINGS_PKG/files/watchworkshop-settings.json', './settings-marker.json')
    .split('/proc/').join('./proc/');
  text = text.replace('#!/system/bin/sh\n', `#!/system/bin/sh
export PATH="$PWD/bin:$PATH"
export SIM_ROOT="$PWD"
kill() {
  echo "kill $*" >>"$SIM_ROOT/actions"
  [ "$1" = -9 ] || return 0
  if [ "$2" = "$(cat "$SIM_ROOT/pid")" ]; then
    next=$(($2 + 1)); printf '%s\\n' "$next" >"$SIM_ROOT/pid"; mkdir -p "$SIM_ROOT/proc/$next"
    printf 'com.heytap.wearable.launcher\\0' >"$SIM_ROOT/proc/$next/cmdline"
    printf '123 (x) S 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 %s\\n' "$((1000 + next))" >"$SIM_ROOT/proc/$next/stat"
  elif [ "$2" = "$(cat "$SIM_ROOT/spid" 2>/dev/null)" ]; then rm -f "$SIM_ROOT/spid"; fi
  if [ "$2" = "$(cat "$SIM_ROOT/uipid" 2>/dev/null)" ]; then
    next=$(($2 + 1)); printf '%s\\n' "$next" >"$SIM_ROOT/uipid"; mkdir -p "$SIM_ROOT/proc/$next"
    printf 'com.heytap.wearable.systemui\\0' >"$SIM_ROOT/proc/$next/cmdline"
    printf '123 (x) S 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 %s\\n' "$((2000 + next))" >"$SIM_ROOT/proc/$next/stat"
    if [ -f "$SIM_ROOT/base/systemui-hook.js" ]; then
      ext=$(cat "$SIM_ROOT/settings/owornate_systemui_plugins" 2>/dev/null || echo '{}')
      printf '{"version":1,"pid":%s,"error":"","extensions":%s}\\n' "$next" "$ext" >"$SIM_ROOT/systemui-marker.json"
    else rm -f "$SIM_ROOT/systemui-marker.json"; fi
  fi
}
`);
  w('source/runtime-manage.sh', text);
  const read = rel => { try { return fs.readFileSync(path.join(root, rel), 'utf8'); } catch (_) { return null; } };
  return {
    root, w, read, proc,
    run(...args) {
      const r = spawnSync(bash, ['--noprofile', '--norc', './source/runtime-manage.sh', ...args],
        { cwd: root, encoding: 'utf8', timeout: 60000 });
      return { code: r.status, out: ((r.stdout || '') + (r.stderr || '')).trim() };
    },
    ok(...args) {
      const r = this.run(...args);
      const trace = r.code === 0 ? null : spawnSync(bash,
        ['--noprofile', '--norc', '-x', './source/runtime-manage.sh', 'status', HIDE],
        { cwd: this.root, encoding: 'utf8', timeout: 60000 });
      const detail = r.code === 0 ? '' : '\nmarker=' + (this.read('marker.json') || '') +
        '\nsettings=' + (this.read('settings-marker.json') || '') + '\nmasks=' + (this.read('settings/owornate_settings_plugins') || '') +
        '\nstatus-hide=' + this.run('status', HIDE).out + '\nstatus-other=' + this.run('status', OTHER).out +
        '\ntrace=' + ((trace && (trace.stdout || '') + (trace.stderr || '')) || '').slice(-5000);
      assert.equal(r.code, 0, args.join(' ') + ': ' + r.out + detail);
      checks++; return r.out;
    },
    setting: key => { const v = read('settings/' + key); return v === null ? null : v.trim(); },
    actions: () => read('actions') || '',
    clearActions() { fs.rmSync(path.join(root, 'actions'), { force: true }); },
    settingsRunning(pid) {
      w('spid', pid + '\n'); proc(pid, 'com.android.settings');
      let extensions = {};
      try { extensions = JSON.parse(this.setting('owornate_settings_plugins') || '{}'); } catch (_) {}
      w('settings-marker.json', JSON.stringify({ version: 1, pid, error: '', extensions }));
    },
    cleanup() { fs.rmSync(root, { recursive: true, force: true }); }
  };
}
const wrapLauncher = (id, body) => "Java.perform(function(){globalThis.__watchWorkshop.register('" + id + "',function(plugin){\n" + body + '\n;\n});});\n';
const wrapSettings = (id, body) => "Java.perform(function(){globalThis.__watchWorkshopSettings.register('" + id + "',function(plugin){\n" + body + '\n;\n});});\n';

// ---- fresh v5 with a Settings payload -------------------------------------------------------
if (runtimeSection === 'all' || runtimeSection === 'fresh') {
  const h = harness('fresh');
  try {
    eq(h.ok('kind', HIDE), 'own', 'base ready is own');
    eq(h.ok('fresh', HIDE), 'stale', 'not installed is stale');
    eq(h.ok('install', HIDE), 'INSTALLED', 'install a module with a Settings payload');
    eq(h.ok('fresh', HIDE), 'fresh', 'deployed payloads equal the source');
    eq(h.read('base/runtime-version'), '5\n', 'staging publishes v5');
    eq(h.read('base/payloads/' + HIDE + '/settings.js'), SETTINGS_PAYLOAD, 'Settings payload deployed byte for byte');
    eq(h.read('base/payloads/' + HIDE + '/settings.sha256'), sha(SETTINGS_PAYLOAD) + '\n', 'Settings payload receipt');
    const composite = SCORE + '\n;\n' + wrapSettings(HIDE, SETTINGS_PAYLOAD) + '\n;\n' + SCOMMIT;
    eq(h.read('base/settings-hook.js'), composite, 'settings-hook.js = core + wrapped payload + commit');
    eq(h.read('base/settings-hook.sha256'), sha(composite) + '\n', 'composite receipt');
    eq(h.read('base/hook.js'), CORE + '\n;\n' + wrapLauncher(HIDE, PAYLOAD[HIDE]) + '\n;\n' + COMMIT, 'Launcher composite unchanged in form');
    eq(h.setting('owornate_settings_plugins'), '{"' + HIDE + '":false}', 'installed disabled: Settings mask false');
    eq(h.ok('status', HIDE), 'disabled', 'installed module starts disabled');
    ok(h.actions().includes('kill -9 7000'), 'Settings process restarted when its composite appeared');
    h.settingsRunning(7100); h.clearActions();
    eq(h.ok('enable', HIDE), 'ENABLED', 'enable');
    eq(h.setting('owornate_settings_plugins'), '{"' + HIDE + '":true}', 'Settings mask follows enable');
    eq(h.ok('status', HIDE), 'ready', 'launcher marker confirms');
    ok(h.actions().includes('kill -9 7100'), 'Settings restarted when its mask changed');
    eq(h.read('base/runtime-version'), '5\n', 'enable does not restage');

    h.settingsRunning(7200); h.clearActions();
    eq(h.ok('install', OTHER), 'INSTALLED', 'install a launcher-only module beside it');
    ok(!h.read('base/payloads/' + OTHER + '/settings.js'), 'no Settings payload for a launcher-only module');
    eq(h.read('base/settings-hook.js'), composite, 'Settings composite unchanged');
    ok(!h.actions().includes('kill -9 7200'), 'Settings left alone when nothing Settings-related changed');
    eq(h.ok('enable', OTHER), 'ENABLED', 'enable launcher-only module');
    eq(h.ok('kind', HIDE), 'own', 'v5 recognized with both modules');

    const payload = path.join(h.root, 'base', 'payloads', HIDE, 'settings.js');
    fs.writeFileSync(payload, SETTINGS_PAYLOAD + '// tampered\n');
    eq(h.ok('kind', HIDE), 'conflict', 'a changed Settings payload is not this deployment');
    fs.writeFileSync(payload, SETTINGS_PAYLOAD);
    fs.writeFileSync(path.join(h.root, 'base', 'payloads', 'capture-extra'), 'x');
    eq(h.ok('kind', HIDE), 'conflict', 'unknown payload entries rejected');
    fs.rmSync(path.join(h.root, 'base', 'payloads', 'capture-extra'));
    eq(h.ok('kind', HIDE), 'own', 'restored');

    // A second update with an unchanged payload keeps the composite.
    eq(h.ok('update', HIDE), 'UPDATED', 'update');
    eq(h.ok('status', HIDE), 'ready', 'update keeps it enabled');
    h.w('source/plugins/' + HIDE + '/settings.js', SETTINGS_PAYLOAD + '// v2\n');
    eq(h.ok('fresh', HIDE), 'stale', 'a changed Settings source is stale');
    h.settingsRunning(7300); h.clearActions();
    eq(h.ok('update', HIDE), 'UPDATED', 'update with a new Settings payload');
    ok(h.read('base/settings-hook.js').includes('// v2'), 'new Settings payload published');
    ok(h.actions().includes('kill -9 7300'), 'Settings restarted for the new composite');
    eq(h.ok('fresh', HIDE), 'fresh', 'fresh after update');
    h.w('source/plugins/' + HIDE + '/hook.js', PAYLOAD[HIDE] + '\n// v3');
    eq(h.ok('fresh', HIDE), 'stale', 'a changed launcher source is stale');
    h.w('source/plugins/' + HIDE + '/hook.js', PAYLOAD[HIDE]);
    fs.rmSync(path.join(h.root, 'source', 'plugins', HIDE, 'settings.js'));
    eq(h.ok('fresh', HIDE), 'stale', 'a removed Settings source is stale');
    h.w('source/plugins/' + HIDE + '/settings.js', SETTINGS_PAYLOAD + '// v2\n');

    eq(h.ok('disable', HIDE), 'DISABLED_OR_REMOVED', 'disable');
    eq(h.setting('owornate_settings_plugins'), '{"' + HIDE + '":false}', 'mask false after disable');
    eq(h.ok('uninstall', HIDE), 'DISABLED_OR_REMOVED', 'uninstall');
    ok(!h.read('base/settings-hook.js') && !h.read('base/settings-hook.sha256'), 'Settings composite removed with the last Settings payload');
    eq(h.setting('owornate_settings_plugins'), '{}', 'empty Settings mask');
    eq([h.read('base/runtime-version'), h.ok('kind', OTHER), h.ok('status', OTHER)], ['5\n', 'own', 'ready'], 'other module unaffected');
    ok(h.read('base/settings-core.js') === SCORE, 'v5 keeps the Settings foundation');

    // An official feature may never carry a Settings payload.
    h.w('source/plugins/capture/settings.js', '// not allowed\n');
    const bad = h.run('install', 'capture');
    ok(bad.code !== 0 && bad.out.includes('PLUGIN_INVALID'), 'official feature with a Settings payload rejected: ' + bad.out);
  } finally { h.cleanup(); }
}

// ---- SystemUI-only module: independent of QQ and confined to one supervisor -----------------
if (runtimeSection === 'all' || runtimeSection === 'fresh') {
  const h = harness('systemui');
  const UI = 'dev.example.systemui';
  const UI_PAYLOAD = '// generic systemui factory body\nplugin.id;\n';
  try {
    h.w('source/plugins/' + UI + '/systemui.js', UI_PAYLOAD);
    eq(h.ok('install', UI), 'INSTALLED', 'install a SystemUI-only module');
    eq(h.ok('status', UI), 'disabled', 'installed SystemUI module starts disabled');
    eq(h.read('base/payloads/' + UI + '/systemui.js'), UI_PAYLOAD, 'SystemUI payload copied byte-for-byte');
    eq(h.read('base/payloads/' + UI + '/systemui.sha256'), sha(UI_PAYLOAD) + '\n', 'SystemUI payload receipt');
    eq(h.setting('owornate_systemui_plugins'), '{"' + UI + '":false}', 'disabled SystemUI mask');
    ok(h.read('base/systemui-hook.js').startsWith(UCORE + '\n;\n'), 'SystemUI composite starts with its coordinator');
    ok(!h.read('base/payloads/' + UI + '/hook.js'), 'SystemUI-only module has no Launcher payload');

    h.clearActions();
    eq(h.ok('enable', UI), 'ENABLED', 'enable SystemUI-only module');
    ok(h.actions().includes('kill -9 8101'), 'enable reloads SystemUI after its mask changes');
    eq(h.setting('owornate_systemui_plugins'), '{"' + UI + '":true}', 'enabled SystemUI mask');
    eq(h.ok('status', UI), 'ready', 'SystemUI marker confirms readiness without QQ');

    const uiComposite = h.read('base/systemui-hook.js');
    h.clearActions();
    eq(h.ok('update', UI), 'UPDATED', 'same-byte SystemUI update');
    eq(h.read('base/systemui-hook.js'), uiComposite, 'same-byte update preserves composite');
    ok(!h.actions().includes('kill -9 8102'), 'same-byte update does not restart SystemUI');

    h.w('source/plugins/' + UI + '/systemui.js', UI_PAYLOAD + '// changed\n');
    h.clearActions();
    eq(h.ok('update', UI), 'UPDATED', 'changed SystemUI payload update');
    ok(h.actions().includes('kill -9 8102'), 'changed payload removes the old hook via SystemUI restart');
    eq(h.ok('status', UI), 'ready', 'changed payload reinjected');

    h.clearActions();
    eq(h.ok('uninstall', UI), 'DISABLED_OR_REMOVED', 'uninstall last SystemUI module');
    ok(!h.read('base/systemui-hook.js') && !h.read('base/systemui-hook.sha256'), 'last-module cleanup removes SystemUI composite');
    ok(!fs.existsSync(path.join(h.root, 'base/payloads/' + UI)), 'last-module cleanup removes SystemUI payload');
    eq(h.setting('owornate_systemui_plugins'), '{}', 'last-module cleanup clears SystemUI mask');
    ok(!h.read('systemui-marker.json'), 'last-module cleanup removes stale SystemUI marker');
    ok(!h.read('shared/hook.js'), 'independent runtime never creates or uses a QQ hook');
  } finally { h.cleanup(); }
}

// ---- deployed v4: used in place, migrated by the next staged change -------------------------
if (runtimeSection === 'all' || runtimeSection === 'v4') {
  const h = harness('v4');
  try {
    const capture = PAYLOAD.capture;
    h.w('base/runtime-core.js', CORE); h.w('base/runtime-commit.js', COMMIT); h.w('base/runtime-service.sh', V4_SERVICE);
    h.w('base/payloads/capture/hook.js', capture); h.w('base/payloads/capture/hook.sha256', sha(capture) + '\n');
    h.w('base/modules/capture', '');
    const hook = CORE + '\n;\n' + capture + '\n;\n' + COMMIT;
    h.w('base/hook.js', hook); h.w('base/hook.sha256', sha(hook) + '\n'); h.w('base/runtime-version', '4\n');
    eq(h.ok('kind', 'capture'), 'own', 'released v4 layout is own');
    eq(h.ok('disable', 'capture'), 'DISABLED_OR_REMOVED', 'v4 disable');
    eq([h.read('base/runtime-version'), h.read('base/runtime-service.sh')], ['4\n', V4_SERVICE], 'enable/disable keep v4 in place');
    eq(h.ok('enable', 'capture'), 'ENABLED', 'v4 enable');
    eq(h.ok('status', 'capture'), 'ready', 'v4 ready');
    h.w('base/settings-hook.js', 'stray');
    eq(h.ok('kind', 'capture'), 'conflict', 'a v4 layout never has a Settings composite');
    fs.rmSync(path.join(h.root, 'base', 'settings-hook.js'));
    eq(h.ok('install', HIDE), 'INSTALLED', 'install into v4 migrates');
    eq([h.read('base/runtime-version'), h.read('base/runtime-service.sh'), h.read('base/settings-core.js')],
      ['5\n', V5_SERVICE, SCORE], 'foundation replaced from the manager');
    eq(h.read('base/payloads/capture/hook.js'), capture, 'capture payload kept');
    eq(h.ok('status', 'capture'), 'ready', 'capture stays enabled');
    eq(h.ok('kind', HIDE), 'own', 'migrated layout is v5 own');
  } finally { h.cleanup(); }
}

// ---- known code40 v5: read-only recognition, then repair without losing module intent ---------
if (runtimeSection === 'all' || runtimeSection === 'previous') {
  const h = harness('previous-v5');
  try {
    h.ok('install', 'capture'); h.ok('enable', 'capture');
    h.ok('install', HIDE); h.ok('enable', HIDE);
    const hook = h.read('base/hook.js'), settings = h.read('base/settings-hook.js');
    h.w('base/runtime-service.sh', PREVIOUS_SERVICE);
    eq(h.ok('kind', HIDE), 'own', 'known code40 v5 remains owned');
    eq(h.ok('fresh', HIDE), 'stale', 'an unchanged plugin still needs its supervisor repaired');
    eq(h.read('base/runtime-service.sh'), PREVIOUS_SERVICE, 'read-only queries do not replace the service');
    h.ok('disable', HIDE);
    eq(h.read('base/runtime-service.sh'), PREVIOUS_SERVICE, 'disable remains usable without restaging');
    eq(h.ok('enable', HIDE), 'ENABLED', 'enable repairs the known old supervisor');
    eq(h.read('base/runtime-service.sh'), V5_SERVICE, 'enable installs the current foundation');
    eq([h.read('base/hook.js'), h.read('base/settings-hook.js')], [hook, settings], 'repair preserves both composites');
    eq([h.ok('status', HIDE), h.ok('status', 'capture')], ['ready', 'ready'], 'repair preserves other enabled modules');
    eq(h.ok('fresh', HIDE), 'fresh', 'repaired foundation and payloads are fresh');

    h.w('base/runtime-service.sh', PREVIOUS_SERVICE);
    h.w('source/runtime-service.sh', 'unknown source bytes\n');
    const bad = h.run('update', HIDE);
    ok(bad.code !== 0 && bad.out.includes('PAYLOAD_INVALID'), 'old v5 repair requires a validated new foundation');
    eq(h.read('base/runtime-service.sh'), PREVIOUS_SERVICE, 'failed validation preserves the deployed supervisor');
    eq([h.read('base/hook.js'), h.read('base/settings-hook.js')], [hook, settings], 'failed repair preserves composites');
    eq([h.setting('owornate_launcher_plugins'), h.setting('owornate_settings_plugins')],
      ['{"' + HIDE + '":true}', '{"' + HIDE + '":true}'], 'failed repair preserves enable masks');
    h.w('source/runtime-service.sh', V5_SERVICE);
    eq(h.ok('update', HIDE), 'UPDATED', 'update repairs the known old supervisor');
    eq(h.read('base/runtime-service.sh'), V5_SERVICE, 'update replaces old bytes instead of copying them back');
    eq(h.ok('status', 'capture'), 'ready', 'update keeps the other module enabled');

    h.w('base/runtime-service.sh', PREVIOUS_SERVICE + '# unknown change\n');
    eq(h.ok('kind', HIDE), 'conflict', 'only the exact previous supervisor is accepted');
    const rejected = h.run('enable', HIDE);
    ok(rejected.code !== 0 && rejected.out.includes('UNKNOWN_FILES'), 'unknown supervisor is never repaired by overwriting it');
  } finally { h.cleanup(); }
}

console.log('runtime_v5_test: OK (' + checks + ' checks)');
