'use strict';
// Runs the real plugins/hide/hooks/settings.js against a narrow Settings-process fixture.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname, '..', 'plugins', 'hide', 'hooks', 'settings.js'), 'utf8');
const CONFIG = '/data/local/tmp/owornate-plugins/dev.owornate.hide/config.json';
let checks = 0;
function eq(actual, expected, label) { assert.deepEqual(actual, expected, label); checks++; }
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
  checks++;
}

function fixture(options) {
  const settings = new Map(Object.entries(options.settings || {}));
  const files = new Map();
  if (options.config !== undefined) files.set(CONFIG, options.config);
  const observers = [];
  let live = null;
  let adapterSets = 0;
  function object(fields) {
    const value = Object.assign({}, fields);
    value.getClass = () => ({
      getSuperclass: () => null,
      getDeclaredField: name => ({ setAccessible() {}, get: target => {
        if (!(name in target)) throw new Error('missing ' + name);
        return target[name];
      } })
    });
    value.equals = other => other === value;
    return value;
  }
  const rows = () => (options.rows || ['蓝牙', '网络与连接', '显示', 'eSIM管理', '关于']).map(title => object({ title }));
  const activity = object({ mDashBeanList: null, mDashboardAdapter: object({ setmList: () => { adapterSets++; } }) });
  activity.getResources = () => ({
    getIdentifier: name => (options.resources && name in options.resources) ? options.resources[name] : 0,
    getString: id => (options.strings && id in options.strings) ? options.strings[id] : ''
  });
  activity.getPackageName = () => 'com.android.settings';
  const list = {
    items: rows(),
    size() { return this.items.length; }, get(i) { return this.items[i]; }, remove(i) { this.items.splice(i, 1); }
  };
  activity.mDashBeanList = list;
  const onResume = function () { list.items = rows(); };
  const resume = function (...args) { return onResume.apply(this, args); };
  let hooked = false;
  let hookImpl = options.initialImplementation || null;
  Object.defineProperty(resume, 'implementation', {
    get() { return hookImpl; },
    set(fn) { hooked = true; hookImpl = fn; }
  });
  let hookedAtChoose = null;
  const Settings = {
    getString: { overload: () => ({ call: (_s, _r, key) => settings.has(key) ? settings.get(key) : null }) },
    getUriFor: key => 'uri:' + key
  };
  const classes = {
    'com.android.settings.heytap.SettingsMainActivity': { onResume: { overload: () => resume } },
    'com.android.settings.heytap.dashboard.DashboardWatchAdapter': {},
    'java.util.List': {},
    'android.provider.Settings$System': Settings,
    'android.util.Log': { i() {} },
    'android.database.ContentObserver': {},
    'android.os.Handler': { $new: () => ({}) },
    'android.os.Looper': { getMainLooper: () => ({}) },
    'android.os.Process': { myPid: () => 77 }
  };
  const Java = {
    use: name => { if (!(name in classes)) throw new Error('unexpected ' + name); return classes[name]; },
    cast: v => v, retain: v => v,
    choose(_name, cb) {
      if (options.rejectChoose) throw new Error('Java.choose must not run on OW3P');
      hookedAtChoose = hooked; if (options.open && cb.onMatch(activity) === 'stop') {} cb.onComplete();
    },
    scheduleOnMainThread: fn => fn(),
    registerClass: spec => ({ $new: () => ({ onChange: spec.methods.onChange.implementation }) })
  };
  const context = {
    getContentResolver: () => ({ registerContentObserver: { overload: () => ({
      call: (_r, uri, _d, observer) => observers.push({ uri, observer }) }) } })
  };
  let exposed = null;
  const sandbox = vm.createContext({ Java });
  if (options.profile) sandbox.__owTestProfile = options.profile;
  try {
    vm.runInContext('(function (plugin) {\n' + source + '\n})', sandbox)(Object.freeze({
      id: 'dev.owornate.hide', context, report() {},
      expose: v => { exposed = Object.assign(exposed || {}, v); },
      io: { read: p => files.has(p) ? files.get(p) : null, writeLive: text => { live = JSON.parse(text); } }
    }));
  } finally {
    delete sandbox.__owTestProfile;
  }
  return {
    exposed,
    titles: () => list.items.map(r => r.title), live: () => live, files, adapterSets: () => adapterSets,
    hookedAtChoose: () => hookedAtChoose,
    resume: () => resume.implementation.apply(activity, []),
    setState(value) { settings.set('owornate_hide_state', value); observers.forEach(o => o.observer.onChange(false)); }
  };
}

const full = ['蓝牙', '网络与连接', '显示', 'eSIM管理', '关于'];
const short = ['蓝牙', '显示', '关于'];
{
  const f = fixture({ settings: {}, open: true });
  eq(f.titles(), full, 'not hidden: rows untouched on injection');
  eq(f.live(), { pid: 77, removed: 0, error: '' }, 'live record written at load');
  f.setState('1');
  eq(f.titles(), short, 'hiding applies to the open page (default options)');
  f.resume();
  eq(f.titles(), short, 'onResume rebuild is filtered again');
  f.setState('0');
  f.resume();
  eq(f.titles(), full, 'restored on the next onResume');
}
{
  const f = fixture({ settings: { owornate_hide_state: '1' }, open: true,
    config: JSON.stringify({ hideNetworkSettings: false }) });
  eq(f.titles(), full, 'option off: rows stay while hidden');
  f.files.set(CONFIG, JSON.stringify({ hideNetworkSettings: true }));
  f.resume();
  eq(f.titles(), short, 'option read again on each resume');
  eq(f.live().removed, 2, 'removed count reported');
}
{
  const f = fixture({ settings: { owornate_hide_state: '1', codex_watchhide_native: '0' }, open: false });
  f.resume();
  eq(f.titles(), short, 'new key alone drives hiding; the old WatchHide key is ignored');
  f.files.set(CONFIG, '{');
  f.resume();
  eq(f.titles(), full, 'unreadable config leaves the page untouched');
  eq(/JSON|Unexpected|Expected/.test(f.live().error), true, 'and records the error');
}
{
  // Frida 16: Java.choose must run before .implementation = and non-callable implementation getter must not break resume.
  const f = fixture({
    settings: { owornate_hide_state: '1' }, open: true,
    initialImplementation: { handle: '0x1' }
  });
  eq(f.hookedAtChoose(), false, 'Java.choose runs before hooking onResume');
  eq(f.titles(), short, 'initial open page filtered');
  f.resume();
  eq(f.titles(), short, 'onResume still works with non-callable Frida 16 implementation getter');
}
{
  const f = fixture({
    profile: 'ow3p', rejectChoose: true,
    settings: { owornate_hide_state: '1' }, open: false,
    rows: ['WLAN', 'eSIM管理', '蓝牙', '连接与共享', '显示', '关于']
  });
  assertSpecShape(f.exposed.SPECS.ow2, f.exposed.SPECS.ow3p, 'hide/settings SPECS');
  eq(f.exposed.detectProfile(), 'ow2', 'detectProfile resets cleanly when __owTestProfile deleted');
  eq(f.hookedAtChoose(), null, 'OW3P skips Java.choose entirely');
  f.resume();
  eq(f.titles(), ['蓝牙', '显示', '关于'], 'OW3P dashboard network/eSIM/connect/WLAN rows hidden via onResume');
  eq(f.live().removed, 3, 'OW3P removed count reported');
}
console.log('hide_settings_hook_test: OK (' + checks + ' checks)');
