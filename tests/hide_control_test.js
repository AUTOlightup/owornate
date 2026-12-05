'use strict';
// Runs the real plugins/hide/control.sh under bash with fake `settings` and `pidof`.
// Only the four fixed device-path assignments are rewritten into a temporary root.
// The fake `settings put owornate_hide_request` plays the Launcher component's side
// (ack + live record), so request sequencing and confirmation are exercised end to end.
//   node tests/hide_control_test.js [path-to-bash]
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { spawnSync } = require('node:child_process');

const bash = process.argv[2] || 'C:\\Program Files\\Git\\bin\\bash.exe';
const project = path.join(__dirname, '..');
const root = fs.mkdtempSync(path.join(os.tmpdir(), 'owo-hide-'));
const posix = p => p.replace(/\\/g, '/').replace(/^([A-Za-z]):/, (_m, d) => '/' + d.toLowerCase());
const R = posix(root);
let checks = 0;
function ok(condition, label) { assert.ok(condition, label); checks++; }
function eq(actual, expected, label) { assert.deepEqual(actual, expected, label); checks++; }

const paths = {
  SHARED: R + '/tmp/owornate-plugins/dev.owornate.hide',
  OUT: R + '/launcher/owornate-hide',
  SOUT: R + '/settings-app/owornate-hide',
  LEGACY: R + '/watchhide'
};
let script = fs.readFileSync(path.join(project, 'plugins', 'hide', 'control.sh'), 'utf8');
for (const [name, value] of Object.entries(paths)) {
  const pattern = new RegExp('^' + name + '=\\S+$', 'm');
  assert.ok(pattern.test(script), name + ' assignment present');
  script = script.replace(pattern, name + '=' + value);
}
fs.writeFileSync(path.join(root, 'control.sh'), script);
fs.mkdirSync(path.join(root, 'bin'));
fs.mkdirSync(path.join(root, 'data'));
fs.mkdirSync(path.join(root, 'kv'));
fs.mkdirSync(path.join(root, 'pid'));
fs.writeFileSync(path.join(root, 'bin', 'pidof'),
  '#!/bin/sh\n[ -r "' + R + '/pid/$1" ] && cat "' + R + '/pid/$1"\n', { mode: 0o755 });
fs.writeFileSync(path.join(root, 'bin', 'settings'), `#!/bin/sh
kv="${R}/kv"
[ "$2" = system ] || exit 2
case "$1" in
  get) if [ -f "$kv/$3" ]; then cat "$kv/$3"; else echo null; fi ;;
  delete) rm -f "$kv/$3" ;;
  put)
    printf '%s\\n' "$4" >"$kv/$3"
    [ "$3" = owornate_hide_request ] || exit 0
    mode=$(cat "${R}/launcher-mode" 2>/dev/null)
    [ -n "$mode" ] && [ "$mode" != silent ] || exit 0
    seq=\${4%%:*}; cmd=\${4#*:}
    state=$(cat "$kv/owornate_hide_state" 2>/dev/null || echo 0)
    rev=$(sed -n 's/.*"rev":"\\([0-9a-f]*\\)".*/\\1/p' "${paths.SHARED}/config.json" 2>/dev/null)
    code=ok
    case "$cmd" in hide) state=1;; show) state=0;; reload) [ "$mode" = reject ] && code=config;; esac
    [ "$code" = ok ] && printf '%s\\n' "$state" >"$kv/owornate_hide_state"
    mkdir -p "${paths.OUT}"
    printf '{"pid":%s,"state":%s,"rev":"%s","error":"%s"}' "$(cat "${R}/pid/com.heytap.wearable.launcher")" "$state" "$rev" \\
      "$( [ "$code" = ok ] || echo 'config: rejected' )" >"${paths.OUT}/live.json"
    printf '%s %s %s %s\\n' "$seq" "$state" "\${rev:--}" "$code" >"${paths.OUT}/ack" ;;
esac
`, { mode: 0o755 });

function run(action, configText) {
  const configPath = path.join(root, 'data', 'config.json');
  if (configText === undefined) fs.rmSync(configPath, { force: true });
  else fs.writeFileSync(configPath, configText);
  const result = spawnSync(bash, ['-c', 'export PATH="' + R + '/bin:$PATH"; exec sh "' + R + '/control.sh" "$0"', action], {
    env: Object.assign({}, process.env, { OW_PLUGIN_DATA: R + '/data', OW_PLUGIN_CONFIG: R + '/data/config.json' }),
    encoding: 'utf8'
  });
  return { code: result.status, out: (result.stdout || '') + (result.stderr || '') };
}
function last(out) { const lines = out.trim().split('\n'); return lines[lines.length - 1]; }
function receipt(r, value, label) { eq([r.code, last(r.out)], [0, 'OWORNATE_PLUGIN_V1 ' + value], label); }
function json(r, label) {
  eq(r.code, 0, label + ' exit');
  const line = last(r.out);
  ok(line.startsWith('OWORNATE_APP_V1 '), label + ' receipt prefix');
  return JSON.parse(line.slice('OWORNATE_APP_V1 '.length));
}
const kv = name => { try { return fs.readFileSync(path.join(root, 'kv', name), 'utf8').trim(); } catch (_) { return null; } };
const published = () => fs.readFileSync(path.join(root, 'tmp', 'owornate-plugins', 'dev.owornate.hide', 'config.json'), 'utf8').trim();
function launcher(mode) {
  fs.writeFileSync(path.join(root, 'pid', 'com.heytap.wearable.launcher'), '4242\n');
  fs.writeFileSync(path.join(root, 'launcher-mode'), mode);
  fs.mkdirSync(path.join(root, 'launcher', 'owornate-hide'), { recursive: true });
  const state = kv('owornate_hide_state') || '0';
  fs.writeFileSync(path.join(root, 'launcher', 'owornate-hide', 'live.json'),
    '{"pid":4242,"state":' + state + ',"rev":"","error":""}');
}

try {
  receipt(run('status'), 'disabled', 'starts disabled');
  const valid = '{"tiles":[9,0,0],"apps":["com.b","com.a","com.b"],"gesture":"double","hideNetworkStatus":false}';
  receipt(run('configure', valid), 'disabled', 'disabled configure validates only');
  ok(!fs.existsSync(path.join(root, 'tmp', 'owornate-plugins')), 'nothing published while disabled');

  for (const [bad, reason] of [
    ['{"apps":["com.a"],"extra":1}', '未知字段'],
    ['{"apps":["no-dots"]}', '应用包名'],
    ['{"apps":["com.a"],"apps":["com.b"]}', '字段重复'],
    ['{"tiles":[1],"triggerTile":1}', '快捷格子不能同时'],
    ['{"gesture":"swipe"}', '手势'],
    ['{"schema":2}', 'schema'],
    ['{"apps": ["com.a"]}', '空白'],
    ['{"tiles":["1"]}', '格子标识'],
    ['{"hideNetworkSettings":"no"}', '布尔'],
    ['{"clearNotificationsOnHide":"true"}', '布尔'],
    ['[]', 'JSON 对象']
  ]) {
    const r = run('configure', bad);
    ok(r.code === 4 && r.out.includes(reason), 'rejects ' + bad + ' -> ' + r.out.trim());
  }

  receipt(run('enable', valid), 'enabled', 'enable without live components');
  const canon = published();
  ok(/^\{"schema":1,"rev":"[0-9a-f]{12}","apps":\["com\.a","com\.b"\],"tiles":\[0,9\],"triggerTile":"nfc","gesture":"double","hideNetworkStatus":false,"hideNetworkSettings":true,"clearNotificationsOnHide":false\}$/.test(canon),
    'canonical published config: ' + canon);
  eq(kv('owornate_hide_state'), '0', 'enable starts shown');
  eq(JSON.parse(kv('owornate_hide_public.dev.owornate.hide')).state, 'shown', 'enable publishes shown');
  eq(kv('codex_watchhide_native'), null, 'old WatchHide key untouched');
  ok(run('hide').out.includes('尚未就绪'), 'hide refuses while components are not live');
  let state = json(run('state'), 'state not live');
  eq([state.enabled, state.live, state.persisted, state.launcher], [true, false, 0, null], 'state reports not live');

  launcher('ok');
  state = json(run('hide'), 'hide');
  eq([state.live, state.launcher.state, kv('owornate_hide_state')], [true, 1, '1'], 'hide confirmed by ack');
  ok(/^0000000[1-9]:hide$/.test(kv('owornate_hide_request')), 'request carries a sequence');
  const firstSeq = kv('owornate_hide_request').split(':')[0];
  state = json(run('show'), 'show');
  eq(state.launcher.state, 0, 'show confirmed');
  ok(kv('owornate_hide_request').split(':')[0] !== firstSeq, 'each request has a new sequence');

  const next = '{"apps":["com.c"],"triggerTile":9,"gesture":"long"}';
  receipt(run('configure', next), 'enabled', 'live configure confirmed by reload ack');
  ok(published().includes('"apps":["com.c"]') && published().includes('"triggerTile":9'), 'new config published');
  const before = published();
  launcher('reject');
  const rejected = run('configure', '{"apps":["com.d"]}');
  ok(rejected.code === 5 && rejected.out.includes('已恢复原配置') && rejected.out.includes('rejected'),
    'rejected reload fails with the component reason: ' + rejected.out.trim());
  eq(published(), before, 'previous published config restored');

  launcher('silent');
  const silent = run('hide');
  ok(silent.code === 5 && silent.out.includes('没有响应'), 'unanswered request is not reported as success');

  launcher('ok');
  fs.writeFileSync(path.join(root, 'launcher', 'owornate-hide', 'tiles.json'), '[{"id":5,"nfc":true,"label":"NFC"}]');
  const tiles = json(run('tiles'), 'tiles');
  eq(tiles, { live: true, tiles: [{ id: 5, nfc: true, label: 'NFC' }] }, 'tile catalog passed through');
  fs.writeFileSync(path.join(root, 'pid', 'com.heytap.wearable.launcher'), '5151\n');
  eq(json(run('tiles'), 'stale tiles').live, false, 'a live file from an old Launcher PID is not live');
  launcher('ok');

  fs.writeFileSync(path.join(root, 'pid', 'com.android.settings'), '77\n');
  fs.mkdirSync(path.join(root, 'settings-app', 'owornate-hide'), { recursive: true });
  fs.writeFileSync(path.join(root, 'settings-app', 'owornate-hide', 'live.json'), '{"pid":77,"removed":2,"error":""}');
  state = json(run('state'), 'state with settings');
  eq(state.settings, { running: true, live: { pid: 77, removed: 2, error: '' } }, 'settings component reported');

  fs.mkdirSync(path.join(root, 'watchhide'));
  fs.writeFileSync(path.join(root, 'watchhide', 'hook.js'), [
    "  const hiddenTiles = { 0: true, 1: true, 7: true, 9: true, 13: true }; // 9 = BluetoothTile",
    '  const hiddenAppPackages = {',
    "    'com.heytap.wearable.dialer': true,          // 1  电话",
    "    'com.tencent.qqlite': true,                  // 36 WearQQ",
    '  };',
    "  const other = { 'com.not.listed': true };", ''].join('\n'));
  eq(json(run('legacy'), 'legacy'), { source: paths.LEGACY + '/hook.js',
    apps: ['com.heytap.wearable.dialer', 'com.tencent.qqlite'], tiles: [0, 1, 7, 9, 13] }, 'old lists extracted for import');

  receipt(run('disable'), 'disabled', 'disable');
  eq(JSON.parse(kv('owornate_hide_public.dev.owornate.hide')).state, 'unavailable', 'disable withdraws public state');
  eq(kv('owornate_hide_state'), '0', 'disable restores the shown state');
  ok(run('hide').out.includes('未启用'), 'operations refused while disabled');
  receipt(run('uninstall'), 'disabled', 'uninstall');
  eq(JSON.parse(kv('owornate_hide_public.dev.owornate.hide')).state, 'unavailable', 'uninstall retains explicit withdrawal');
  eq([kv('owornate_hide_state'), kv('owornate_hide_request')], [null, null], 'keys removed');
  ok(!fs.existsSync(path.join(root, 'tmp', 'owornate-plugins')) && !fs.existsSync(path.join(root, 'launcher', 'owornate-hide')),
    'published and component directories removed');
  ok(fs.existsSync(path.join(root, 'data', '.request-seq')), 'plugin data kept');
  console.log('hide_control_test: OK (' + checks + ' checks)');
} finally {
  fs.rmSync(root, { recursive: true, force: true });
}
