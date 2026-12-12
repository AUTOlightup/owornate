'use strict';
const fs = require('node:fs');
const vm = require('node:vm');
const path = require('node:path');
const os = require('node:os');
const { execFileSync } = require('node:child_process');

const assert = require('node:assert/strict');
let passed = 0;
let failed = 0;
function check(value, name) {
  if (value) {
    passed++;
    console.log('PASS ' + name);
  } else {
    failed++;
    console.log('FAIL ' + name);
  }
}
function assertSpecShape(ow2Spec, ow3pSpec, label) {
  const isObj = v => v !== null && typeof v === 'object' && !Array.isArray(v);
  assert.ok(isObj(ow2Spec) && isObj(ow3pSpec), label + ': specs must be objects');
  const ow2Keys = Object.keys(ow2Spec).sort();
  const ow3pKeys = Object.keys(ow3pSpec).sort();
  assert.deepEqual(ow2Keys, ow3pKeys, label + ': key sets must match');
  for (const key of ow2Keys) {
    const a = ow2Spec[key], b = ow3pSpec[key], sub = label + '.' + key;
    if (a === null || b === null) continue;
    if (Array.isArray(a) || Array.isArray(b)) {
      assert.ok(Array.isArray(a) && Array.isArray(b), sub + ': array mismatch');
      continue;
    }
    if (typeof a === 'object' || typeof b === 'object') {
      assertSpecShape(a, b, sub);
    } else {
      assert.equal(typeof a, typeof b, sub + ': primitive type mismatch');
    }
  }
  passed++;
  console.log('PASS ' + label + ' shape symmetry');
}

function method(fn) {
  fn.overload = function () { return fn; };
  return fn;
}

function createHookHarness(options) {
  const o = options || {};
  const h = {
    policy: o.policy === undefined ? null : o.policy,
    usableBytes: o.usableBytes === undefined ? 220 * 1048576 : o.usableBytes,
    origInitialValue: 524288000,
    origNextValue: 209715200,
    origShowCalls: 0,
    globalWrites: [],
    receipts: [],
    logs: [],
    reports: [],
    observer: null
  };

  const SettingsSystem = {
    getString: method((_res, _key) => h.policy),
    getUriFor: key => 'content://settings/system/' + key
  };
  const SettingsGlobal = {
    putLong: {
      overload: () => function (_res, key, val) {
        h.globalWrites.push({ key, val: Number(val) });
        return true;
      }
    }
  };
  const bInitial = () => h.origInitialValue;
  const bUsable = () => h.usableBytes;
  const bFindNext = () => h.origNextValue;
  const hShow = () => { h.origShowCalls++; };
  const B = {
    b: {
      overload(...sig) {
        return sig.length === 0 ? bInitial : bUsable;
      }
    },
    a: {
      overload: () => bFindNext
    }
  };
  const isOw3p = o.profile === 'ow3p';
  const StorageService = isOw3p ? { i: { overload: () => hShow } } : { h: { overload: () => hShow } };
  const thresholdCls = isOw3p ? 'c.f.b.e.i.b.c' : 'b.e.a.p.k.j.b';
  const serviceCls = isOw3p ? 'c.f.b.e.i.m' : 'b.e.a.p.k.h';
  const showMethodName = isOw3p ? 'i' : 'h';
  const resolver = {
    registerContentObserver: {
      overload: () => function (_uri, _notify, obs) { h.observer = obs; }
    }
  };
  const context = {
    getContentResolver: () => resolver
  };
  const File = function () {};
  File.$new = p => ({
    path: p,
    getParentFile: () => ({ mkdirs() {} })
  });
  const FileOutputStream = function () {};
  FileOutputStream.$new = file => ({
    write(bytes) {
      h.receipts.push({ path: file.path, text: Buffer.from(bytes).toString('utf8') });
    },
    close() {}
  });
  const JavaString = function () {};
  JavaString.$new = str => ({
    getBytes: () => Buffer.from(String(str), 'utf8')
  });

  const Java = {
    use(name) {
      const map = {
        'android.provider.Settings$System': SettingsSystem,
        'android.provider.Settings$Global': SettingsGlobal,
        'android.util.Log': {
          i: (_t, m) => h.logs.push(String(m)),
          e: (_t, m) => h.logs.push('E:' + String(m))
        },
        'android.os.Process': { myPid: () => 16114 },
        'java.io.File': File,
        'java.io.FileOutputStream': FileOutputStream,
        'java.lang.String': JavaString,
        [thresholdCls]: B,
        [serviceCls]: StorageService,
        'android.os.Handler': { $new: () => ({}) },
        'android.os.Looper': { getMainLooper: () => ({}) },
        'android.database.ContentObserver': function () {}
      };
      if (!map[name]) throw new Error('unexpected Java.use: ' + name);
      return map[name];
    },
    retain: v => v,
    registerClass: spec => {
      const ctor = function () {};
      ctor.$new = () => {
        const inst = { $super: { $init() {} } };
        Object.keys(spec.methods).forEach(k => {
          if (k === '$init') return;
          inst[k] = (...args) => spec.methods[k].implementation.apply(inst, args);
        });
        return inst;
      };
      return ctor;
    }
  };

  const hookPath = path.resolve(__dirname, '../plugins/storage-threshold/hooks/systemui.js');
  const hookSource = fs.readFileSync(hookPath, 'utf8');
  const wrapped = "globalThis.__watchWorkshopSystemUI.register('dev.owornate.storage-threshold', function (plugin) {\n"
    + hookSource + '\n});\n';
  const sandbox = { Java, globalThis: null, console };
  sandbox.globalThis = sandbox;
  if (o.profile) sandbox.__owTestProfile = o.profile;
  let exposed = null;
  sandbox.__watchWorkshopSystemUI = {
    register(id, factory) {
      factory({ id, context, report: e => h.reports.push(String(e)), expose: v => { exposed = Object.assign(exposed || {}, v); } });
    }
  };
  try {
    vm.runInNewContext(wrapped, sandbox);
  } finally {
    delete sandbox.__owTestProfile;
  }
  h.exposed = exposed;
  h.callInitial = B.b.overload().implementation;
  h.callFindNext = B.a.overload('android.content.Context').implementation;
  h.callShowIfNeeded = StorageService[showMethodName].overload().implementation;
  return h;
}

function findBash() {
  if (process.env.BASH && fs.existsSync(process.env.BASH)) return process.env.BASH;
  const gitBash = 'C:\\Program Files\\Git\\bin\\bash.exe';
  if (fs.existsSync(gitBash)) return gitBash;
  return 'bash';
}

function toBashPath(winPath) {
  return winPath.replace(/\\/g, '/').replace(/^([A-Za-z]):/, (_, d) => '/' + d.toLowerCase());
}

function runControlTests() {
  const bash = findBash();
  const tmp = fs.mkdtempSync(path.join(os.tmpdir(), 'ow-storage-test-'));
  try {
    const binDir = path.join(tmp, 'bin');
    const dataDir = path.join(tmp, 'data');
    const stateDir = path.join(tmp, 'state');
    fs.mkdirSync(binDir);
    fs.mkdirSync(dataDir);
    fs.mkdirSync(stateDir);

    const sysSettingsFile = path.join(stateDir, 'system.kv');
    const globSettingsFile = path.join(stateDir, 'global.kv');
    fs.writeFileSync(sysSettingsFile, '');
    fs.writeFileSync(globSettingsFile, 'sys_storage_threshold_percentage=20\nsys_storage_threshold_max_bytes=209715200\n');

    const mockSettings = `#!/bin/sh
op=$1; ns=$2; key=$3; val=\${4:-}
if [ "$ns" = "system" ]; then f="${toBashPath(sysSettingsFile)}"; else f="${toBashPath(globSettingsFile)}"; fi
case "$op" in
  get)
    res=$(grep -E "^$key=" "$f" 2>/dev/null | tail -n 1 | cut -d= -f2-)
    if [ -n "$res" ]; then echo "$res"; else echo "null"; fi
    ;;
  put)
    grep -v -E "^$key=" "$f" >"$f.tmp" 2>/dev/null || true
    printf '%s=%s\\n' "$key" "$val" >>"$f.tmp"
    mv -f "$f.tmp" "$f"
    ;;
  delete)
    grep -v -E "^$key=" "$f" >"$f.tmp" 2>/dev/null || true
    mv -f "$f.tmp" "$f"
    ;;
esac
`;
    const mockStat = `#!/bin/sh
echo "  File: \\"/data\\""
echo "Block Size: 4096    Fundamental block size: 4096"
echo "Blocks: Total: 999595  Free: 71026  Available: 56609"
`;
    const mockPidof = `#!/bin/sh
echo "16114"
`;
    fs.writeFileSync(path.join(binDir, 'settings'), mockSettings, { mode: 0o755 });
    fs.writeFileSync(path.join(binDir, 'stat'), mockStat, { mode: 0o755 });
    fs.writeFileSync(path.join(binDir, 'pidof'), mockPidof, { mode: 0o755 });

    const controlSh = path.resolve(__dirname, '../plugins/storage-threshold/control.sh');
    const cfgFile = path.join(dataDir, 'config.json');
    const pendingCfg = path.join(dataDir, '.config-pending.json');

    function runCtrl(action, cfgPath) {
      const env = Object.assign({}, process.env, {
        OW_PLUGIN_DATA: toBashPath(dataDir),
        OW_PLUGIN_CONFIG: toBashPath(cfgPath || cfgFile)
      });
      const cmd = 'export PATH="' + toBashPath(binDir) + ':/usr/bin:/bin"; exec sh "' + toBashPath(controlSh) + '" "$0"';
      return execFileSync(bash, ['-c', cmd, action], { env, encoding: 'utf8' }).trim();
    }

    function readGlobal(key) {
      const lines = fs.readFileSync(globSettingsFile, 'utf8').split('\n');
      const hit = lines.find(l => l.startsWith(key + '='));
      return hit ? hit.slice(key.length + 1) : null;
    }

    function readSys(key) {
      const lines = fs.readFileSync(sysSettingsFile, 'utf8').split('\n');
      const hit = lines.find(l => l.startsWith(key + '='));
      return hit ? hit.slice(key.length + 1) : null;
    }

    check(runCtrl('status') === 'OWORNATE_PLUGIN_V1 disabled', 'control.sh initial status is disabled');
    check(runCtrl('enable') === 'OWORNATE_PLUGIN_V1 enabled', 'control.sh enable succeeds with default config');
    check(readGlobal('sys_storage_threshold_percentage') === '1', 'enable sets fallback percentage=1 for 20 MiB');
    check(readGlobal('sys_storage_threshold_max_bytes') === '20971520', 'enable sets max_bytes=20971520');
    check(JSON.parse(readSys('owornate_storage_threshold_policy')).thresholdMb === 20, 'enable writes policy thresholdMb=20');

    fs.writeFileSync(pendingCfg, '{"schema":1,"thresholdMb":50,"suppressPopup":true}');
    check(runCtrl('configure', pendingCfg) === 'OWORNATE_PLUGIN_V1 enabled', 'configure 50 MiB while enabled');
    check(readGlobal('sys_storage_threshold_percentage') === '2', 'configure 50 MiB sets percentage=2');
    check(readGlobal('sys_storage_threshold_max_bytes') === '52428800', 'configure 50 MiB sets max_bytes=52428800');
    check(JSON.parse(readSys('owornate_storage_threshold_policy')).suppressPopup === true, 'configure updates suppressPopup=true');

    fs.writeFileSync(cfgFile, '{"schema":1,"thresholdMb":0,"suppressPopup":false}');
    check(runCtrl('configure', cfgFile) === 'OWORNATE_PLUGIN_V1 enabled', 'configure 0 MiB while enabled');
    check(readGlobal('sys_storage_threshold_percentage') === '0', 'configure 0 MiB sets percentage=0');
    check(readGlobal('sys_storage_threshold_max_bytes') === '0', 'configure 0 MiB sets max_bytes=0');

    const stateOut = runCtrl('state', cfgFile);
    check(stateOut.startsWith('OWORNATE_APP_V1 '), 'state outputs OWORNATE_APP_V1 prefix');
    const stateJson = JSON.parse(stateOut.slice('OWORNATE_APP_V1 '.length));
    const stateOk = stateJson.enabled === true && stateJson.thresholdMb === 0 && stateJson.totalKib === 3998380 && stateJson.usableKib === 226436 && stateJson.allocatableKib === 226436;
    if (!stateOk) console.log('DEBUG stateJson:', stateJson);
    check(stateOk, 'state reports accurate KiB values without 32-bit overflow');

    check(runCtrl('restore', cfgFile) === 'OWORNATE_PLUGIN_V1 enabled', 'restore reapplies enabled state');

    check(runCtrl('disable', cfgFile) === 'OWORNATE_PLUGIN_V1 disabled', 'disable succeeds');
    check(readGlobal('sys_storage_threshold_percentage') === '20', 'disable restores original percentage=20');
    check(readGlobal('sys_storage_threshold_max_bytes') === '209715200', 'disable restores original max_bytes=209715200');
    check(JSON.parse(readSys('owornate_storage_threshold_policy')).enabled === false, 'disable sets policy enabled=false');

    fs.writeFileSync(pendingCfg, '{"schema":1,"thresholdMb":501,"suppressPopup":false}');
    let rejected = false;
    try { runCtrl('configure', pendingCfg); } catch (_) { rejected = true; }
    check(rejected, 'configure rejects thresholdMb > 500');

    check(runCtrl('uninstall', cfgFile) === 'OWORNATE_PLUGIN_V1 disabled', 'uninstall succeeds');
    check(readSys('owornate_storage_threshold_policy') === null, 'uninstall deletes policy key');
  } finally {
    fs.rmSync(tmp, { recursive: true, force: true });
  }
}

// Part A: Hook unit tests
const h1 = createHookHarness({ policy: null });
check(h1.callInitial() === 524288000 && h1.callFindNext({}) === 209715200, 'hook passthrough when policy is missing');
h1.callShowIfNeeded();
check(h1.origShowCalls === 1, 'hook passthrough StorageService.h() when disabled');
check(JSON.parse(h1.receipts[0].text).enabled === false, 'hook writes disabled receipt');

const h2 = createHookHarness({
  policy: '{"version":1,"enabled":true,"thresholdMb":20,"suppressPopup":false}',
  usableBytes: 220 * 1048576
});
check(h2.callInitial() === 20971520, 'hook overrides b.b() to 20 MiB');
check(h2.callFindNext({}) === 20971520, 'hook overrides b.a(ctx) to 20 MiB when usable > 20 MiB');
check(h2.globalWrites.some(w => w.key === 'sys_storage_threshold_max_bytes' && w.val === 20971520),
  'hook syncs sys_storage_threshold_max_bytes to 20 MiB on init');
h2.callShowIfNeeded();
check(h2.origShowCalls === 1, 'hook allows StorageService.h() when suppressPopup=false');

h2.usableBytes = 15 * 1048576;
check(h2.callFindNext({}) === 0, 'hook steps down to 0 when usable <= threshold');
h2.usableBytes = 60 * 1048576;
check(h2.callFindNext({}) === 20971520, 'hook recovers to 20 MiB when usable rises above threshold');

h2.policy = '{"version":1,"enabled":true,"thresholdMb":0,"suppressPopup":true}';
h2.observer.onChange(false);
check(h2.callInitial() === 0 && h2.callFindNext({}) === 0, 'hot-reload to 0 MiB works via ContentObserver');
h2.origShowCalls = 0;
h2.callShowIfNeeded();
check(h2.origShowCalls === 0, 'hot-reload suppressPopup=true suppresses StorageService.h()');

const h3 = createHookHarness({ policy: '{"version":1,"enabled":true,"thresholdMb":999,"suppressPopup":false}' });
check(h3.callInitial() === 524288000 && h3.reports.length === 0, 'malformed/out-of-range policy fails safe to passthrough');
assertSpecShape(h3.exposed.SPECS.ow2, h3.exposed.SPECS.ow3p, 'storage-threshold/systemui SPECS');

const h4 = createHookHarness({
  profile: 'ow3p',
  policy: '{"version":1,"enabled":true,"thresholdMb":30,"suppressPopup":true}',
  usableBytes: 100 * 1048576
});
check(h4.callInitial() === 30 * 1048576 && h4.callFindNext({}) === 30 * 1048576, 'ow3p profile overrides threshold classes cleanly');
h4.callShowIfNeeded();
check(h4.origShowCalls === 0, 'ow3p profile suppresses StorageService.i()');

// Part B: control.sh execution tests
runControlTests();

console.log('passed=' + passed + ' failed=' + failed);
if (failed > 0) process.exit(1);
