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
  const rows = () => ['蓝牙', '网络与连接', '显示', 'eSIM管理', '关于'].map(title => object({ title }));
  const activity = object({ mDashBeanList: null, mDashboardAdapter: object({ setmList: () => { adapterSets++; } }) });
  activity.getResources = () => ({ getIdentifier: () => 0, getString: () => '' });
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
    choose(_name, cb) { hookedAtChoose = hooked; if (options.open && cb.onMatch(activity) === 'stop') {} cb.onComplete(); },
    scheduleOnMainThread: fn => fn(),
    registerClass: spec => ({ $new: () => ({ onChange: spec.methods.onChange.implementation }) })
  };
  const context = {
    getContentResolver: () => ({ registerContentObserver: { overload: () => ({
      call: (_r, uri, _d, observer) => observers.push({ uri, observer }) }) } })
  };
  const sandbox = vm.createContext({ Java });
  vm.runInContext('(function (plugin) {\n' + source + '\n})', sandbox)(Object.freeze({
    id: 'dev.owornate.hide', context, report() {},
    io: { read: p => files.has(p) ? files.get(p) : null, writeLive: text => { live = JSON.parse(text); } }
  }));
  return {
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
console.log('hide_settings_hook_test: OK (' + checks + ' checks)');
