'use strict';
// Runs the real plugins/hide/hooks/launcher.js against a narrow Frida/Android fixture.
// It checks the plugin's own decisions (gestures, filtering, request/ack, hook ownership); it
// does not prove that the A.92 private classes behave like this fixture. Hooks follow the
// Frida 16 behavior seen on the watch: one implementation per method, the last assignment
// wins, reading .implementation gives a non-callable object, and call/apply run the original.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const source = fs.readFileSync(path.join(__dirname, '..', 'plugins', 'hide', 'hooks', 'launcher.js'), 'utf8');
const ID = 'dev.owornate.hide';
const CONFIG = '/data/local/tmp/owornate-plugins/' + ID + '/config.json';
const OUT = '/data/user_de/0/com.heytap.wearable.launcher/files/owornate-hide';
const NFC = 'e.e.c.b.u.f.a.Q';
let checks = 0;
function ok(condition, label) { assert.ok(condition, label); checks++; }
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

function config(fields) {
  return JSON.stringify(Object.assign({ schema: 1, rev: 'aaaaaaaaaaaa', apps: [], tiles: [],
    triggerTile: 'nfc', gesture: 'single', hideNetworkStatus: true, hideNetworkSettings: true }, fields));
}

class FakeList {
  constructor(items) { this.items = (items || []).slice(); }
  size() { return this.items.length; }
  get(i) { return this.items[i]; }
  remove(i) { return this.items.splice(i, 1)[0]; }
  add(a, b) { if (b === undefined) this.items.push(a); else this.items.splice(a, 0, b); return true; }
  addAll(other) { this.items.push(...other.items); return true; }
  equals(other) { return this === other; }
  contains(item) { return this.items.indexOf(item) >= 0; }
}

function fixture(options) {
  options = options || {};
  const events = [];
  const settings = new Map(Object.entries(options.settings || {}));
  const files = new Map();
  if (options.config !== undefined) files.set(CONFIG, options.config);
  const observers = [];
  const timers = [];
  let now = 1000;
  const classes = new Map();
  const instances = new Map();

  function object(name, fields) {
    const value = Object.assign({}, fields);
    value.getClass = () => ({
      getName: () => name,
      getSuperclass: () => null,
      getDeclaredField(field) {
        return {
          setAccessible() {},
          get(target) {
            if (!(field in target)) throw new Error('missing field ' + field);
            return target[field];
          }
        };
      }
    });
    value.equals = other => other === value;
    return value;
  }
  function method(native) {
    let impl = null;
    const m = function (...args) { return native.apply(this, args); };
    Object.defineProperty(m, 'implementation', {
      get: () => impl === null ? null : { notCallable: true },
      set: fn => { impl = fn; }
    });
    m.hooked = () => impl;
    return m;
  }
  function klass(name, members) {
    const wrapper = { $name: name, class: { isInstance: v => !!(v && v.$kinds && v.$kinds.indexOf(name) >= 0) } };
    Object.keys(members || {}).forEach(key => {
      const sigs = members[key];
      const table = {};
      Object.keys(sigs).forEach(sig => { table[sig] = method(sigs[sig]); });
      wrapper[key] = { overload: (...types) => {
        const found = table[types.join(',')];
        if (!found) throw new Error(name + '.' + key + ' overload ' + types.join(','));
        return found;
      } };
      wrapper['$' + key] = table;
    });
    classes.set(name, wrapper);
    return wrapper;
  }
  // Dispatch as Android would: through the installed implementation when present.
  function invoke(cls, name, sig, self, args) {
    const m = classes.get(cls)['$' + name][sig];
    return m.hooked() ? m.hooked().apply(self, args) : m.apply(self, args);
  }

  // ---- Views --------------------------------------------------------------------------------
  function view(label, kinds) {
    const v = object('android.view.View', {
      $kinds: kinds || ['android.view.View'], mListenerInfo: null, clickable: false, longClickable: false,
      parent: null, visibility: 0, label: label, children: []
    });
    v.getContentDescription = () => v.label === undefined ? null : v.label;
    v.findViewById = id => v.children.find(c => c.id === id) || null;
    v.info = () => { if (!v.mListenerInfo) v.mListenerInfo = object('android.view.View$ListenerInfo', { mOnClickListener: null, mOnLongClickListener: null }); return v.mListenerInfo; };
    v.setOnClickListener = l => { v.info().mOnClickListener = l; v.clickable = true; };
    v.setOnLongClickListener = l => { v.info().mOnLongClickListener = l; v.longClickable = true; };
    v.setClickable = c => { v.clickable = c; };
    v.setLongClickable = c => { v.longClickable = c; };
    v.isClickable = () => v.clickable;
    v.isLongClickable = () => v.longClickable;
    v.setVisibility = x => { v.visibility = x; };
    v.getVisibility = () => v.visibility;
    v.getParent = () => v.parent;
    v.getLayoutParams = () => null;
    v.getTag = () => v.tag === undefined ? null : v.tag;
    v.getChildCount = () => v.children.length;
    v.getChildAt = i => v.children[i];
    v.indexOfChild = c => v.children.indexOf(c);
    v.tap = () => v.mListenerInfo && v.mListenerInfo.mOnClickListener && v.mListenerInfo.mOnClickListener.onClick(v);
    v.press = () => v.mListenerInfo && v.mListenerInfo.mOnLongClickListener && v.mListenerInfo.mOnLongClickListener.onLongClick(v);
    return v;
  }
  function tile(id, cls, label) {
    const image = view(label);
    image.id = 7;
    const content = view(undefined, ['android.view.View', 'android.view.ViewGroup']);
    content.children.push(image);
    image.setOnClickListener(object('TileClick', { onClick: () => events.push('original-click ' + id) }));
    image.setOnLongClickListener(object('TileLong', { onLongClick: () => { events.push('original-long ' + id); return true; } }));
    const t = object(cls, { a: { intValue: () => id }, d: content });
    t.image = image;
    t.v = () => events.push('refresh ' + id);
    t.m = () => 'key' + id;
    return t;
  }
  const tiles = [tile(0, 'e.e.c.b.u.f.a.Mobile', '移动数据'), tile(1, 'e.e.c.b.u.f.a.Wifi', 'Wi-Fi'),
    tile(5, NFC, 'NFC'), tile(9, 'e.e.c.b.u.f.a.Bt', '蓝牙')];
  // Page 1 is an H, page 2 a J (it overrides onMeasure); both sit under a pager inside G.
  function page(name) {
    const p = object(name, { h: new FakeList(), views: [] });
    p.removeView = v => { p.views = p.views.filter(x => x !== v); v.parent = null; };
    p.addView = v => { p.views.push(v); v.parent = p; };
    p.requestLayout = () => {}; p.invalidate = () => {};
    p.getChildCount = () => p.views.length;
    p.getParent = () => pager;
    return p;
  }
  const presenter = object('e.e.c.b.u.e.b', { c: new FakeList(tiles) });
  const g = object('e.e.c.b.u.h.G', { $kinds: ['e.e.c.b.u.h.G'], mPresenter: presenter });
  const pager = object('androidx.viewpager.widget.ViewPager', { $kinds: ['android.view.View'], getParent: () => null });
  g.d = new FakeList([page('e.e.c.b.u.h.H'), page('e.e.c.b.u.h.J')]);
  if (!options.noChoose) instances.set('e.e.c.b.u.h.G', [g]);
  klass('e.e.c.b.u.h.G', {
    // Original G.a: rebuilds the pages from the presenter's list (a hidden tile comes back).
    a: { 'java.util.concurrent.CopyOnWriteArrayList': function (list) {
      this.d.items.forEach(p => { p.views.forEach(v => { v.parent = null; }); p.views = []; p.h = new FakeList(); });
      list.items.forEach(t => { this.d.get(0).h.add(t); this.d.get(0).addView(t.d); });
      events.push('render ' + list.size());
    } },
    initView: { 'android.view.View': function () {} }
  });
  klass('e.e.c.b.u.h.H', { onMeasure: { 'int,int': function () {} } });
  klass('e.e.c.b.u.h.J', { onMeasure: { 'int,int': function () {} } });
  klass('e.e.c.b.u.e.b', { a: { 'android.view.View': function () {}, 'android.view.View,java.util.ArrayList': function (v, list) { list.push(v); } } });
  const phone = view('phone'), air = view('air'), mobile = view('mobile'), gps = view('gps'), wifi = view('wifi');
  const net = object('com.heytap.wearable.launcher.statusbar.view.NetSignalView', { a: mobile, g: wifi });
  net.children = [phone, air, mobile, gps, wifi];
  net.children.forEach(c => { c.parent = net; });
  net.getChildCount = () => net.children.length;
  net.indexOfChild = c => net.children.indexOf(c);
  net.removeView = v => { net.children = net.children.filter(x => x !== v); v.parent = null; };
  net.addView = (v, index) => {
    if (index < 0 || index > net.children.length) throw new RangeError('IndexOutOfBounds: ' + index);
    net.children.splice(index, 0, v);
    v.parent = net;
  };
  instances.set('com.heytap.wearable.launcher.statusbar.view.NetSignalView', [net]);
  klass('com.heytap.wearable.launcher.statusbar.view.NetSignalView', {
    a: { 'android.view.View,int': function (v, vis) { v.setVisibility(vis); } },
    f: { '': function () { this.g.setVisibility(0); } },
    e: { '': function () { this.a.setVisibility(0); } },
    onAttachedToWindow: { '': function () {} }
  });
  const shown = [];
  const appsView = object('com.heytap.wearable.launcher.allapps.view.AllAppsContainerView', {});
  const appsPresenter = object('e.e.c.b.a.d.d', {});
  appsView.mPresenter = appsPresenter;
  const allApps = ['com.a', 'com.b', 'dev.codex.watchworkshop', 'com.b'].map(p => object('AppInfo', { a: p }));
  klass('com.heytap.wearable.launcher.allapps.view.AllAppsContainerView', {
    onLoadInstalledApp: { 'java.util.List,boolean': function (list) { shown.splice(0, shown.length, ...list.items.map(i => i.a)); } }
  });
  klass('e.e.c.b.a.d.d', { b: { '': function () {
    invoke('com.heytap.wearable.launcher.allapps.view.AllAppsContainerView', 'onLoadInstalledApp',
      'java.util.List,boolean', appsView, [new FakeList(allApps), true]);
  } } });
  instances.set('com.heytap.wearable.launcher.allapps.view.AllAppsContainerView', [appsView]);
  // Frida wrappers expose the class's methods on cast instances.
  appsPresenter.b = classes.get('e.e.c.b.a.d.d').b;
  net.e = classes.get('com.heytap.wearable.launcher.statusbar.view.NetSignalView').e;
  const panel = object('com.heytap.wearable.launcher.statusbar.view.StatusPanelView', { b: g });
  klass('com.heytap.wearable.launcher.statusbar.view.StatusPanelView', {
    onViewStartShowing: { '': function () {} }, onViewAllShow: { '': function () {} }
  });
  klass('e.e.c.b.u.f.l');
  const listenerInfoField = { setAccessible() {}, get: v => v.mListenerInfo };
  const View = klass('android.view.View');
  View.class.getDeclaredField = name => { assert.equal(name, 'mListenerInfo'); return listenerInfoField; };
  klass('android.view.ViewGroup'); klass('android.widget.TextView');
  klass('java.lang.Integer'); klass('android.util.Log');
  classes.get('android.util.Log').i = () => {};
  classes.set('java.util.ArrayList', { $new: () => new FakeList() });
  klass('java.util.concurrent.CopyOnWriteArrayList');
  const resolver = {
    registerContentObserver: { overload: () => ({ call: (_r, uri, _d, observer) => observers.push({ uri, observer }) }) }
  };
  const Settings = {
    getString: { overload: () => ({ call: (_s, _r, key) => settings.has(key) ? settings.get(key) : null }) },
    putString: { overload: () => ({ call: (_s, _r, key, value) => {
      if (options.failWrites) return false;
      settings.set(key, value);
      observers.filter(o => o.uri === 'uri:' + key).forEach(o => o.observer.onChange(false));
      return true;
    } }) },
    getUriFor: key => 'uri:' + key
  };
  classes.set('android.provider.Settings$System', Settings);
  klass('android.view.View$OnClickListener'); klass('android.view.View$OnLongClickListener');
  klass('android.database.ContentObserver');
  classes.set('android.os.Handler', { $new: () => ({}) });
  classes.set('android.os.Looper', { getMainLooper: () => ({}) });
  classes.set('android.os.Process', { myPid: () => 4242 });

  const Java = {
    perform: fn => fn(),
    use(name) {
      if (!classes.has(name)) throw new Error('unexpected class ' + name);
      return classes.get(name);
    },
    cast: v => v,
    retain: v => v,
    choose(name, callbacks) {
      for (const v of instances.get(name) || []) if (callbacks.onMatch(v) === 'stop') break;
      callbacks.onComplete();
    },
    scheduleOnMainThread: fn => fn(),
    registerClass(spec) {
      return { $new() {
        const instance = object(spec.name, {});
        Object.keys(spec.methods).forEach(key => {
          const m = spec.methods[key];
          if (key === '$init') return;
          instance[key] = typeof m === 'function' ? m : m.implementation;
        });
        return instance;
      } };
    }
  };
  const context = {
    getContentResolver: () => resolver,
    getPackageManager: () => ({ getApplicationInfo(name) {
      if ((options.installed || ['com.a', 'com.b', 'dev.codex.watchworkshop']).indexOf(name) < 0) throw new Error('gone');
    } }),
    getResources: () => ({ getIdentifier: (name, type) => name === 'tile_image' && type === 'id' ? 7 : 0 })
  };
  const sandbox = vm.createContext({
    Java, Date: { now: () => now },
    setTimeout: (fn, ms) => { timers.push({ fn, at: now + ms }); return timers.length; },
    clearTimeout: handle => { if (timers[handle - 1]) timers[handle - 1].fn = null; }
  });

  // The screenshot/record payload as the shared Hook ships it: its own G.a and panel hooks,
  // original called through .call, controllers re-created whenever the list lacks one.
  const claimed = [];
  function claim(cls, name, sig) { claimed.push({ cls, name, sig, impl: () => classes.get(cls)['$' + name][sig].hooked() }); }
  function appendCapture(control) {
    const second = control.d.get(1);
    if (second.h.items.some(t => t.a.intValue() === 10041)) return;
    const controller = tile(10041, 'dev.codex.owornate.CaptureTileController', '截屏');
    second.h.add(controller); second.addView(controller.d);
    events.push('capture-append');
  }
  if (options.captureFirst) {
    const render = classes.get('e.e.c.b.u.h.G').$a['java.util.concurrent.CopyOnWriteArrayList'];
    render.implementation = function (list) {
      const result = render.call(this, list);
      appendCapture(this);
      return result;
    };
    ['onViewStartShowing', 'onViewAllShow'].forEach(name => {
      const original = classes.get('com.heytap.wearable.launcher.statusbar.view.StatusPanelView')['$' + name][''];
      original.implementation = function () { const r = original.call(this); appendCapture(this.b); return r; };
    });
    claim('e.e.c.b.u.h.G', 'a', 'java.util.concurrent.CopyOnWriteArrayList');
    claim('com.heytap.wearable.launcher.statusbar.view.StatusPanelView', 'onViewStartShowing', '');
    claim('com.heytap.wearable.launcher.statusbar.view.StatusPanelView', 'onViewAllShow', '');
  }
  claim('e.e.c.b.u.h.G', 'initView', 'android.view.View');
  const before = claimed.map(c => c.impl());
  // The control center was already rendered before injection.
  classes.get('e.e.c.b.u.h.G').$a['java.util.concurrent.CopyOnWriteArrayList'].apply(g, [presenter.c]);
  if (options.captureFirst) appendCapture(g);
  events.length = 0;
  let api = null;
  const factory = vm.runInContext('(function (plugin) {\n' + source + '\n})', sandbox);
  factory(Object.freeze({
    id: ID, context,
    report(error) { events.push('report ' + error); },
    expose(value) { api = Object.assign(api || {}, value); },
    io: { read: p => files.has(p) ? files.get(p) : null, write: (p, text) => { files.set(p, text); } }
  }));
  const f = {
    api, events, settings, files, g, tiles, panel, shown, net, mobile, wifi,
    nfc: tiles[2],
    live: () => JSON.parse(files.get(OUT + '/live.json')),
    visibleIds: () => [].concat(...g.d.items.map(p => p.h.items.map(t => t.a.intValue()))),
    pageIds: index => g.d.get(index).h.items.map(t => t.a.intValue()),
    // Android measures the pages after every change to their children.
    settle: () => g.d.items.forEach(p => invoke(p.getClass().getName(), 'onMeasure', 'int,int', p, [0, 0])),
    // True while the hooks that were there before the plugin loaded are still the installed ones.
    untouched: () => claimed.every((c, i) => c.impl() === before[i]),
    render: () => { invoke('e.e.c.b.u.h.G', 'a', 'java.util.concurrent.CopyOnWriteArrayList', g, [presenter.c]); f.settle(); },
    showPanel: () => { invoke('com.heytap.wearable.launcher.statusbar.view.StatusPanelView', 'onViewStartShowing', '', panel, []); f.settle(); },
    request(value) { settings.set('owornate_hide_request', value); observers.filter(o => o.uri === 'uri:owornate_hide_request').forEach(o => o.observer.onChange(false)); },
    ack: () => files.get(OUT + '/ack'),
    advance(ms) {
      now += ms;
      timers.filter(t => t.fn && t.at <= now).forEach(t => { const fn = t.fn; t.fn = null; fn(); });
    },
    collect: v => { const list = []; invoke('e.e.c.b.u.e.b', 'a', 'android.view.View,java.util.ArrayList', presenter, [v, list]); return list; }
  };
  return f;
}

// ---- pure parts ----------------------------------------------------------------------------
{
  const { api } = fixture();
  assertSpecShape(api.SPECS.ow2, api.SPECS.ow3p, 'hide/launcher SPECS');
  eq(api.detectProfile(), 'ow2', 'detectProfile defaults to ow2 without OWW211 model');
  const defaults = api.parseConfig(null);
  eq([defaults.triggerTile, defaults.gesture, defaults.hideNetworkStatus, defaults.hideNetworkSettings],
    ['nfc', 'single', true, true], 'defaults when no configuration is published');
  const parsed = api.parseConfig(config({ apps: ['com.a'], tiles: [0, 9], triggerTile: 3, gesture: 'triple' }));
  ok(parsed.apps['com.a'] && parsed.tiles[0] && parsed.tiles[9] && parsed.triggerTile === 3, 'lists and trigger parsed');
  for (const bad of [config({ schema: 2 }), config({ rev: 'x' }), config({ apps: ['bad name'] }),
    config({ tiles: [-1] }), config({ triggerTile: 'wifi' }), config({ gesture: 'swipe' }),
    config({ hideNetworkStatus: 'yes' }), '[]', '{']) {
    assert.throws(() => api.parseConfig(bad)); checks++;
  }
  eq(Object.keys(api.hiddenTileIds(api.parseConfig(config({ tiles: [0, 5, 9] })), 5)), ['0', '9'],
    'the trigger tile is never hidden');

  // Gesture recognizers with a manual clock and timer.
  function recognizer(mode) {
    let clock = 0;
    const timers = [];
    const calls = [];
    const g = api.createGesture(mode, () => clock, {
      set: (fn, ms) => { timers.push({ fn, at: clock + ms }); return timers.length; },
      clear: h => { timers[h - 1].fn = null; }
    }, { toggle: () => calls.push('toggle'), click: () => calls.push('click'), longClick: () => { calls.push('long'); return true; } });
    return { g, calls, tap(at) { clock = at; g.click('v'); }, run(at) { clock = at; timers.filter(t => t.fn && t.at <= at).forEach(t => { const fn = t.fn; t.fn = null; fn(); }); } };
  }
  let r = recognizer('single');
  r.tap(0); r.tap(100); r.tap(500); r.tap(700);
  eq(r.calls, ['toggle', 'toggle'], 'single: one toggle per tap; taps within the gap are absorbed');
  r = recognizer('double');
  r.tap(0); r.run(299); r.tap(250);
  eq(r.calls, ['toggle'], 'double: two taps toggle once without the original action');
  r.tap(400); r.run(1000);
  eq(r.calls, ['toggle'], 'double: a third tap right after success is absorbed');
  r.tap(2000); r.run(2300);
  eq(r.calls, ['toggle', 'click'], 'double: a lone tap runs the original action once after the window');
  r = recognizer('triple');
  r.tap(0); r.tap(200); r.run(600);
  eq(r.calls, ['click'], 'triple: two taps run the original action once');
  r.tap(1000); r.tap(1200); r.tap(1400); r.run(2000);
  eq(r.calls, ['click', 'toggle'], 'triple: three taps toggle once');
  r = recognizer('long');
  r.tap(0);
  ok(r.g.longClick('v') === true, 'long: consumes the long press');
  eq(r.calls, ['click', 'toggle'], 'long: click stays original, long press toggles');
  r = recognizer('single');
  ok(r.g.longClick('v') === true && r.calls[0] === 'long', 'single: long press stays original');
}

// ---- load, binding and tile toggle ---------------------------------------------------------
{
  const f = fixture({ config: config({ apps: ['com.b', 'dev.codex.watchworkshop'], tiles: [0, 5, 10041] }), captureFirst: true });
  eq(f.settings.get('owornate_hide_state'), undefined, 'loading does not write state');
  ok(f.live().state === 0 && f.live().trigger.tile === 5, 'live record names the NFC trigger');
  eq(f.shown, ['com.a', 'com.b', 'dev.codex.watchworkshop', 'com.b'], 'initial app reload is unfiltered while shown');
  const tilesJson = JSON.parse(f.files.get(OUT + '/tiles.json'));
  ok(tilesJson.some(t => t.id === 5 && t.nfc && t.label === 'NFC'), 'catalog marks the NFC tile');
  ok(tilesJson.some(t => t.id === 10041 && t.page === 1), 'catalog lists the capture tile found on the second page');
  ok(f.untouched(), 'loading leaves the shared Hook\'s G.a, G.initView and panel implementations alone');
  eq(f.visibleIds(), [0, 1, 5, 9, 10041], 'nothing is removed while shown');

  f.nfc.image.tap();
  eq(f.settings.get('owornate_hide_state'), '1', 'tile tap writes the new key');
  ok(!f.events.includes('original-click 5'), 'single tap does not call the NFC action');
  ok(f.events.includes('refresh 5'), 'the trigger tile is refreshed after toggling');
  eq(f.visibleIds(), [1, 5, 9], 'selected tiles removed, trigger and capture rules respected');
  eq(f.pageIds(1), [], 'the capture tile left the second page');
  ok(f.untouched(), 'hiding does not replace the capture hooks');
  eq(f.shown, ['com.a'], 'all entries of selected packages removed, OWOrnate included');
  ok(f.live().state === 1, 'live record follows the toggle');
  ok(f.mobile.parent === null && f.wifi.parent === null, 'network icons detached while hidden');
  eq(f.collect({ getTag: () => 'wifi' }).length, 0, 'status page skips Wi-Fi while hidden');

  f.events.length = 0;
  f.showPanel();
  ok(f.events.includes('capture-append'), 'the capture payload still runs on panel show');
  eq(f.visibleIds(), [1, 5, 9], 'the page is pruned again after the capture payload re-adds its tile');
  f.showPanel(); f.showPanel();
  eq(f.api.parkedCount(), 2, 'a re-created capture tile replaces the parked one instead of piling up');
  f.render();
  eq(f.visibleIds(), [1, 5, 9], 'a full re-render while hidden is pruned at the next measure');
  ok(f.untouched(), 'still the same capture hooks after renders');

  f.events.length = 0;
  f.nfc.image.tap();                    // absorbed: within the gap
  f.advance(400);
  f.nfc.image.tap();
  eq(f.settings.get('owornate_hide_state'), '0', 'second toggle restores');
  eq(f.visibleIds(), [0, 1, 5, 9, 10041], 'restore puts every tile back at its place, one capture tile');
  eq(f.api.parkedCount(), 0, 'nothing stays parked after restoring');
  ok(!f.events.some(e => e.startsWith('render')), 'restoring does not re-render the control center');
  eq(f.shown, ['com.a', 'com.b', 'dev.codex.watchworkshop', 'com.b'], 'apps restored without reload');
  ok(f.mobile.parent === f.net && f.wifi.parent === f.net, 'network icons re-attached');
  eq(f.collect({ getTag: () => 'wifi' }).length, 1, 'status page lists Wi-Fi again');
  ok(!f.settings.has('codex_watchhide_native'), 'old WatchHide key never written');
}

// ---- requests and acknowledgements ---------------------------------------------------------
{
  const f = fixture({ config: config({ tiles: [0] }), settings: { owornate_hide_request: '0000000a:hide', owornate_hide_state: '0' } });
  eq(f.ack(), undefined, 'a request left from an earlier process is not executed');
  f.request('0000000b:hide');
  eq(f.ack(), '0000000b 1 aaaaaaaaaaaa ok\n', 'hide request acknowledged with state and rev');
  eq(f.visibleIds(), [1, 5, 9], 'hide request applied');
  f.request('0000000b:hide');
  eq(f.ack(), '0000000b 1 aaaaaaaaaaaa ok\n', 'an unchanged request value is not repeated');
  f.files.set(CONFIG, config({ rev: 'bbbbbbbbbbbb', tiles: [1], gesture: 'long' }));
  f.request('0000000c:reload');
  eq(f.ack(), '0000000c 1 bbbbbbbbbbbb ok\n', 'reload acknowledges the new rev');
  eq(f.visibleIds(), [0, 5, 9], 'reload applies the new tile list while hidden');
  f.nfc.image.tap();
  ok(f.events.includes('original-click 5'), 'long mode restores the original click listener');
  ok(f.nfc.image.press() === true && f.settings.get('owornate_hide_state') === '0', 'long press toggles');
  f.files.set(CONFIG, '{broken');
  f.request('0000000d:hide');
  eq(f.ack(), '0000000d 0 bbbbbbbbbbbb state\n', 'hide with unreadable config fails and keeps state');
  ok(f.live().error.indexOf('hide') === 0, 'failure reason recorded in the live file');
  f.request('0000000e:show');
  eq(f.ack(), '0000000e 0 bbbbbbbbbbbb partial\n', 'show still works but reports the unreadable config');
  f.request('garbage');
  eq(f.ack(), '0000000e 0 bbbbbbbbbbbb partial\n', 'malformed requests are ignored');
}

// ---- trigger changes and failures ---------------------------------------------------------
{
  const f = fixture({ config: config({ triggerTile: 9 }), settings: { owornate_hide_state: '1' } });
  eq(f.visibleIds(), [0, 1, 5, 9], 'persisted hidden state applies at load (no tiles selected)');
  f.nfc.image.tap();
  ok(f.events.includes('original-click 5'), 'NFC keeps its own action when another tile is the trigger');
  f.tiles[3].image.tap();
  eq(f.settings.get('owornate_hide_state'), '0', 'chosen tile toggles');
  f.files.set(CONFIG, config({ rev: 'cccccccccccc', triggerTile: 'nfc' }));
  f.request('00000001:reload');
  f.advance(1000);
  f.tiles[3].image.tap();
  ok(f.events.includes('original-click 9'), 'previous trigger gets its original listener back');
  const g = fixture({ config: config({}), failWrites: true });
  g.nfc.image.tap();
  ok(g.live().state === 0 && /state write failed/.test(g.live().error), 'a failed state write keeps the old state');
}

// ---- pages prune themselves, with or without a known control center ---------------------------
// G is not an ancestor of its pages on the watch, so nothing may depend on finding it from a page.
{
  const f = fixture({ config: config({ tiles: [0, 10041] }), settings: { owornate_hide_state: '1' }, noChoose: true, captureFirst: true });
  eq(f.visibleIds(), [0, 1, 5, 9, 10041], 'nothing is pruned before the first page measure');
  f.settle();
  eq(f.visibleIds(), [1, 5, 9], 'a persisted hidden state is applied at the pages\' own measure');
  f.showPanel();
  eq(f.visibleIds(), [1, 5, 9], 'a re-created capture tile is pruned again');
  f.render();
  eq(f.visibleIds(), [1, 5, 9], 'a full render is pruned again');
  ok(f.untouched(), 'the shared hooks stay in place');
  f.request('0000000a:show');
  eq(f.visibleIds(), [0, 1, 5, 9, 10041], 'showing restores the tiles without a control center reference');
  eq(f.api.parkedCount(), 0, 'nothing stays parked');
  f.settle();
  eq(f.visibleIds(), [0, 1, 5, 9, 10041], 'later measures leave the shown pages alone');
}

// ---- hook ownership -----------------------------------------------------------------------
{
  // Methods the shared Hook already replaces; a second replacement silently drops the first.
  const code = source.split('\n').filter(line => !/^\s*\/\//.test(line)).join('\n');
  for (const forbidden of [/\bG\.a\b/, /\bG\.initView\b/, /onViewStartShowing/, /onViewAllShow/, /onViewGone/,
    /a\.Q'\)\.g\b/, /StatusPresenter\.a\.overload\('android\.view\.View'\)/, /typeof previous/]) {
    ok(!forbidden.test(code), 'the plugin does not touch ' + forbidden);
  }
  ok(/\.implementation\s*=/.test(code) && /onMeasure/.test(code), 'page measure hooks are the tile trigger');
}

// Public state is durable and separate from one-shot notification cleanup.
{
  const publicKey = 'owornate_hide_public.' + ID;
  const requestKey = 'owornate_hide_clear_request.' + ID;
  const resultKey = 'owornate_hide_clear_result.' + ID;
  const f = fixture({ config: config({ clearNotificationsOnHide: true }) });
  eq(JSON.parse(f.settings.get(publicKey)), {version:1,publisher:ID,state:'shown'}, 'public shown state on startup');
  f.request('00000001:hide');
  eq(JSON.parse(f.settings.get(publicKey)).state, 'hidden', 'public hidden state');
  const first = f.settings.get(requestKey);
  ok(!!first, 'explicit entry creates cleanup request');
  f.request('00000002:hide');
  f.request('00000003:reload');
  eq(f.settings.get(requestKey), first, 'same state and reload do not repeat cleanup');
  f.settings.set(resultKey, JSON.stringify({version:1,token:JSON.parse(first).token,ok:false,error:'injected'}));
  f.advance(250);
  ok(f.live().notificationError.includes('injected'), 'cleanup failure is visible');
  f.request('00000004:show');
  eq(JSON.parse(f.settings.get(publicKey)).state, 'shown', 'public restoration');
  f.request('00000005:hide');
  ok(f.settings.get(requestKey) !== first, 'new hidden transition creates a new request');
  f.settings.set(resultKey, JSON.stringify({version:1,token:JSON.parse(f.settings.get(requestKey)).token,ok:true}));
  f.advance(250);
  eq(f.live().notificationError, '', 'successful receipt clears pending message');
  const g = fixture({config:config({clearNotificationsOnHide:true}),settings:{owornate_hide_state:'1'}});
  eq(JSON.parse(g.settings.get(publicKey)).state, 'hidden', 'restart republishes hidden');
  eq(g.settings.get(requestKey), undefined, 'restart never repeats cleanup');
  g.request('00000001:show');
  g.request('00000002:hide');
  for (let i = 0; i < 21; i++) g.advance(250);
  ok(g.live().notificationError.includes('未确认'), 'missing SystemUI receipt reports timeout');
  const h = fixture({config:config({})});
  h.request('00000001:hide');
  eq(h.settings.get(requestKey), undefined, 'default option does not clear');
}

// ---- OW3P (OWW211) tile refresh, NetSignalView bounds & non-blind restore -----------------
{
  const events = [], settings = new Map(), files = new Map(), observers = [];
  const view = (label) => ({
    label, parent: null, visibility: 8, children: [], mListenerInfo: null, clickable: false, longClickable: false,
    getContentDescription: () => label, findViewById(id) { return this.children.find(c => c.id === id) || null; }, getParent() { return this.parent; },
    getLayoutParams: () => null, getVisibility() { return this.visibility; }, setVisibility(v) { this.visibility = v; },
    setClickable(c) { this.clickable = c; }, setLongClickable(c) { this.longClickable = c; },
    isClickable() { return this.clickable; }, isLongClickable() { return this.longClickable; },
    getChildCount() { return this.children.length; }, getChildAt(i) { return this.children[i]; },
    indexOfChild(c) { return this.children.indexOf(c); },
    setOnClickListener(l) { this.mListenerInfo = this.mListenerInfo || {}; this.mListenerInfo.mOnClickListener = l; this.clickable = true; },
    setOnLongClickListener(l) { this.mListenerInfo = this.mListenerInfo || {}; this.mListenerInfo.mOnLongClickListener = l; this.longClickable = true; },
    getClass: () => ({ getName: () => 'android.view.View', getSuperclass: () => null, getDeclaredField: () => ({ setAccessible() {}, get: o => o.mListenerInfo }) }),
    equals(o) { return o === this; }
  });
  function wrapObj(name, fields) {
    const o = Object.assign({}, fields);
    o.getClass = () => ({ getName: () => name, getSuperclass: () => null, getDeclaredField: k => ({ setAccessible() {}, get: t => t[k] }) });
    o.equals = x => x === o;
    return o;
  }
  function makeMethod(native) {
    let impl = null;
    const m = function (...a) { return native.apply(this, a); };
    Object.defineProperty(m, 'implementation', { get: () => impl, set: fn => { impl = fn; } });
    return m;
  }
  const classes = new Map();
  function defCls(name, members) {
    const w = { $name: name, class: { isInstance: () => false } };
    Object.keys(members || {}).forEach(k => {
      const t = {};
      Object.keys(members[k]).forEach(sig => { t[sig] = makeMethod(members[k][sig]); });
      w[k] = { overload: (...args) => t[args.join(',')] };
      w['$' + k] = t;
    });
    classes.set(name, w);
    return w;
  }
  const img = view('NFC'); img.id = 7;
  const content = view(); content.children.push(img);
  const nfcTile = wrapObj('k5.s', { a: { intValue: () => 5 }, d: content });
  nfcTile.f0 = () => events.push('f0');
  nfcTile.g0 = () => events.push('g0');
  nfcTile.m = () => 'nfc';
  const p1 = wrapObj('m5.j', { h: new FakeList([nfcTile]), views: [content], removeView() {}, addView() {}, requestLayout() {}, invalidate() {}, getChildCount: () => 1 });
  const p2 = wrapObj('m5.l', { h: new FakeList(), views: [], removeView() {}, addView() {}, requestLayout() {}, invalidate() {}, getChildCount: () => 0 });
  const g = wrapObj('m5.h', { d: new FakeList([p1, p2]), mPresenter: wrapObj('i5.b', { c: new FakeList([nfcTile]) }) });
  const phone = view('phone'), mobile = view('mobile'), wifi = view('wifi');
  mobile.visibility = 8; // e.g., airplane mode or no eSIM before hiding
  const net = wrapObj('com.heytap.wearable.launcher.statusbar.view.NetSignalView', { a: mobile, g: wifi });
  // Only 3 children (indices 0,1,2) so hardcoded index 4 would throw without safe index tracking.
  net.children = [phone, mobile, wifi];
  net.children.forEach(c => { c.parent = net; });
  net.getChildCount = () => net.children.length;
  net.indexOfChild = c => net.children.indexOf(c);
  net.removeView = v => { net.children = net.children.filter(x => x !== v); v.parent = null; };
  net.addView = (v, idx) => {
    if (idx < 0 || idx > net.children.length) throw new RangeError('IndexOutOfBounds: ' + idx);
    net.children.splice(idx, 0, v); v.parent = net;
  };
  const appsView = wrapObj('com.heytap.wearable.launcher.allapps.view.AllAppsContainerView', { mPresenter: wrapObj('y2.a', { b: () => {} }) });
  defCls('android.os.Build', {});
  classes.get('android.os.Build').MODEL = { value: 'OWW211' };
  defCls('m5.h', {});
  defCls('m5.j', { onMeasure: { 'int,int': () => {} } });
  defCls('m5.l', { onMeasure: { 'int,int': () => {} } });
  defCls('i5.b', {
    a: { 'java.util.concurrent.CopyOnWriteArrayList,m5.h,java.lang.String,int,int': () => {} },
    i: { 'android.view.View,java.util.ArrayList': () => {} }
  });
  defCls('com.heytap.wearable.launcher.allapps.view.AllAppsContainerView', { onLoadInstalledApp: { 'java.util.List,boolean,java.lang.String': () => {} } });
  defCls('y2.a', { b: { '': () => {} } });
  defCls('com.heytap.wearable.launcher.statusbar.view.NetSignalView', {
    g: { 'android.view.View,int': (v, vis) => v.setVisibility(vis) },
    f: { '': () => events.push('net-f') },
    c: { '': () => { events.push('net-c'); mobile.setVisibility(8); } },
    onAttachedToWindow: { '': () => {} }
  });
  defCls('com.heytap.wearable.launcher.statusbar.view.StatusPanelView', {});
  defCls('j5.h', {});
  defCls('k5.s', {});
  const View = defCls('android.view.View');
  View.class = { isInstance: () => false, getDeclaredField: () => ({ setAccessible: () => {}, get: v => v.mListenerInfo }) };
  defCls('android.view.ViewGroup'); defCls('android.widget.TextView'); defCls('java.lang.Integer');
  defCls('android.util.Log').i = () => {};
  classes.set('java.util.ArrayList', { $new: () => new FakeList([g, net, appsView]) });
  defCls('java.util.concurrent.CopyOnWriteArrayList');
  defCls('android.view.View$OnClickListener'); defCls('android.view.View$OnLongClickListener');
  defCls('android.database.ContentObserver');
  classes.set('android.os.Handler', { $new: () => ({}) });
  classes.set('android.os.Looper', { getMainLooper: () => ({}) });
  classes.set('android.os.Process', { myPid: () => 1234 });
  classes.set('android.view.WindowManagerGlobal', { getInstance: () => wrapObj('WMG', { mViews: new FakeList([g, net, appsView]) }) });
  classes.set('android.provider.Settings$System', {
    getString: { overload: () => ({ call: (_s, _r, k) => settings.get(k) ?? null }) },
    putString: { overload: () => ({ call: (_s, _r, k, v) => { settings.set(k, v); observers.filter(o => o.uri === 'uri:' + k).forEach(o => o.observer.onChange(false)); return true; } }) },
    getUriFor: k => 'uri:' + k
  });
  const Java = {
    perform: fn => fn(),
    use: n => classes.get(n),
    cast: v => v, retain: v => v,
    choose() { throw new Error('Java.choose must not run on OW3P'); },
    scheduleOnMainThread: fn => fn(),
    registerClass: spec => ({ $new: () => Object.assign(wrapObj(spec.name, {}), Object.fromEntries(Object.entries(spec.methods).filter(([k]) => k !== '$init').map(([k, v]) => [k, typeof v === 'function' ? v : v.implementation]))) })
  };
  let now = 1000;
  let exposed = null;
  const sandbox = vm.createContext({
    Java, Date: { now: () => now },
    setTimeout: (fn) => { fn(); return 1; }, clearTimeout() {},
    __owTestProfile: 'ow3p'
  });
  try {
    vm.runInContext('(function(plugin){\n' + source + '\n})', sandbox)({
      id: ID,
      context: {
        getContentResolver: () => ({ registerContentObserver: { overload: () => ({ call: (_r, uri, _d, o) => observers.push({ uri, observer: o }) }) } }),
        getPackageManager: () => ({ getApplicationInfo() {} }),
        getResources: () => ({ getIdentifier: (n, t) => n === 'tile_image' && t === 'id' ? 7 : 0 })
      },
      expose: v => { exposed = Object.assign(exposed || {}, v); },
      io: { read: p => files.has(p) ? files.get(p) : null, write: (p, t) => files.set(p, t) }
    });
    eq(exposed.detectProfile(), 'ow3p', 'detectProfile honors __owTestProfile=ow3p');
    img.mListenerInfo.mOnClickListener.onClick(img);
    ok(events.includes('f0') && !events.includes('g0'), 'OW3P refreshes tile via f0() instead of g0()');
    ok(mobile.parent === null && wifi.parent === null, 'OW3P detaches mobile and wifi on hide');
    now += 400;
    img.mListenerInfo.mOnClickListener.onClick(img);
    eq(net.children.map(c => c.label), ['phone', 'mobile', 'wifi'], 'OW3P restores mobile/wifi to original indices without IndexOutOfBounds');
    ok(events.includes('net-c') && mobile.visibility === 8, 'OW3P calls Net.c() and does not force mobile visible');
  } finally {
    delete sandbox.__owTestProfile;
  }
}
console.log('hide_launcher_hook_test: OK (' + checks + ' checks)');
