// 一键隐藏：Launcher 组件。app-v1 hooks/launcher.js，内容是 factory 函数体，参数为 plugin。
// 仅适用 OPPO Watch 2 OW20W1_11_A.92 的 Launcher 私有类。只改显示：不调用 NFC、移动网络、
// Wi-Fi 的真实开关。发布通用隐藏状态；可选请求本插件 SystemUI 组件清理通知。
// Frida 同一方法只保留最后一次设置的实现，且 implementation 读出来不是可调用函数，
// 所以不可能“叠加”。共享 Hook 已占用 G.a、G.initView 和 StatusPanelView 的显示回调
// （莫奈主题、截屏录屏格子），本插件一律不碰这些方法；格子在页面测量前处理，
// 只改下面列出的、没有其他组件使用的方法，原方法一律经 method.apply 调用。
// plugin.expose / plugin.io 只由本机测试提供；运行环境给的 plugin 没有这两个字段。
const LAUNCHER = 'com.heytap.wearable.launcher';
const CONFIG_PATH = '/data/local/tmp/owornate-plugins/' + plugin.id + '/config.json';
const OUT_DIR = '/data/user_de/0/' + LAUNCHER + '/files/owornate-hide';
const STATE_KEY = 'owornate_hide_state';
const REQUEST_KEY = 'owornate_hide_request';
const PUBLIC_KEY = 'owornate_hide_public.' + plugin.id;
const CLEAR_REQUEST = 'owornate_hide_clear_request.' + plugin.id;
const CLEAR_RESULT = 'owornate_hide_clear_result.' + plugin.id;
let notificationError = '', clearToken = '', clearSequence = 0;
function detectProfile() {
  if (globalThis.__owTestProfile) return String(globalThis.__owTestProfile);
  try {
    return String(Java.use('android.os.Build').MODEL.value) === 'OWW211' ? 'ow3p' : 'ow2';
  } catch (_) {
    return 'ow2';
  }
}
const SPECS = {
  ow2: {
    classes: {
      panel: 'e.e.c.b.u.h.G',
      page1: 'e.e.c.b.u.h.H',
      page2: 'e.e.c.b.u.h.J',
      statusPresenter: 'e.e.c.b.u.e.b',
      appsPresenter: 'e.e.c.b.a.d.d',
      tileBase: 'e.e.c.b.u.f.l',
      nfcTile: 'e.e.c.b.u.f.a.Q'
    },
    methods: {
      loadAppsParams: ['java.util.List', 'boolean'],
      tileKey: 'm',
      tileRefresh: 'v',
      netSet: 'a',
      netRefresh: 'e',
      statusFilter: 'a'
    },
    discoveryMode: 'javaChoose',
    panelViewControlField: 'b'
  },
  ow3p: {
    classes: {
      panel: 'm5.h',
      page1: 'm5.j',
      page2: 'm5.l',
      statusPresenter: 'i5.b',
      appsPresenter: 'y2.a',
      tileBase: 'j5.h',
      nfcTile: 'k5.s'
    },
    methods: {
      loadAppsParams: ['java.util.List', 'boolean', 'java.lang.String'],
      tileKey: 'S',
      tileRefresh: 'f0',
      netSet: 'g',
      netRefresh: 'c',
      statusFilter: 'i'
    },
    discoveryMode: 'wmgWalk',
    panelViewControlField: 'a'
  }
};
const PROFILE = detectProfile();
const SPEC = SPECS[PROFILE] || SPECS.ow2;
const NFC_TILE = SPEC.classes.nfcTile;
const GESTURES = ['single', 'double', 'triple', 'long'];
// 多击判定：相邻两次点按不超过该间隔；成功切换或单击切换后同样间隔内的点按被吸收。
const TAP_GAP = 300;
const PACKAGE_NAME = /^[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)+$/;

function parseConfig(text) {
  const config = { rev: '', apps: Object.create(null), tiles: Object.create(null),
    triggerTile: 'nfc', gesture: 'single', hideNetworkStatus: true, hideNetworkSettings: true,
    clearNotificationsOnHide: false };
  if (text === null) return config;
  const raw = JSON.parse(text);
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) throw new Error('config must be an object');
  if (raw.schema !== 1) throw new Error('unsupported config schema');
  if (typeof raw.rev !== 'string' || !/^[0-9a-f]{12}$/.test(raw.rev)) throw new Error('invalid config rev');
  config.rev = raw.rev;
  (Array.isArray(raw.apps) ? raw.apps : []).forEach(function (name) {
    if (typeof name !== 'string' || name.length > 255 || !PACKAGE_NAME.test(name)) throw new Error('invalid app ' + name);
    config.apps[name] = true;
  });
  (Array.isArray(raw.tiles) ? raw.tiles : []).forEach(function (id) {
    if (typeof id !== 'number' || id % 1 !== 0 || id < 0 || id > 99999) throw new Error('invalid tile ' + id);
    config.tiles[id] = true;
  });
  if (raw.triggerTile !== 'nfc') {
    if (typeof raw.triggerTile !== 'number' || raw.triggerTile % 1 !== 0 || raw.triggerTile < 0
        || raw.triggerTile > 99999) throw new Error('invalid trigger tile');
  }
  config.triggerTile = raw.triggerTile;
  if (GESTURES.indexOf(raw.gesture) < 0) throw new Error('invalid gesture');
  config.gesture = raw.gesture;
  if (typeof raw.hideNetworkStatus !== 'boolean' || typeof raw.hideNetworkSettings !== 'boolean') {
    throw new Error('invalid network options');
  }
  config.hideNetworkStatus = raw.hideNetworkStatus;
  config.hideNetworkSettings = raw.hideNetworkSettings;
  if (raw.clearNotificationsOnHide !== undefined && typeof raw.clearNotificationsOnHide !== 'boolean') {
    throw new Error('invalid notification option');
  }
  config.clearNotificationsOnHide = raw.clearNotificationsOnHide === true;
  return config;
}

/** One tile-gesture recognizer. actions: toggle(), click(view), longClick(view) -> boolean. */
function createGesture(mode, clock, timer, actions) {
  const needed = mode === 'double' ? 2 : mode === 'triple' ? 3 : 1;
  let count = 0, last = -Infinity, swallowUntil = -Infinity, pending = null, pendingView = null;
  function cancel() {
    if (pending !== null) timer.clear(pending);
    pending = null; pendingView = null; count = 0;
  }
  return {
    mode: mode,
    cancel: cancel,
    click(view) {
      if (mode === 'long') { actions.click(view); return; }
      const now = clock();
      // Taps right after a recognized gesture belong to it; they neither toggle again
      // nor reach the original tile action.
      if (now < swallowUntil) { swallowUntil = now + TAP_GAP; return; }
      count = now - last <= TAP_GAP ? count + 1 : 1;
      last = now;
      if (pending !== null) { timer.clear(pending); pending = null; }
      if (count >= needed) {
        count = 0; pendingView = null;
        swallowUntil = now + TAP_GAP;
        actions.toggle();
        return;
      }
      pendingView = view;
      pending = timer.set(function () {
        const target = pendingView;
        pending = null; pendingView = null; count = 0;
        // Fewer taps than required: run the original single action once.
        actions.click(target);
      }, TAP_GAP);
    },
    longClick(view) {
      if (mode !== 'long') return actions.longClick(view);
      cancel();
      actions.toggle();
      return true;
    }
  };
}

/** Tile ids to remove while hidden; the trigger tile always stays. */
function hiddenTileIds(config, triggerId) {
  const ids = Object.create(null);
  Object.keys(config.tiles).forEach(function (key) {
    if (Number(key) !== triggerId) ids[key] = true;
  });
  return ids;
}

if (typeof plugin.expose === 'function') {
  plugin.expose({ parseConfig: parseConfig, createGesture: createGesture,
    hiddenTileIds: hiddenTileIds, TAP_GAP: TAP_GAP, SPECS: SPECS, detectProfile: detectProfile });
}

const G = Java.use(SPEC.classes.panel);
const H = Java.use(SPEC.classes.page1);
const J = Java.use(SPEC.classes.page2);
const StatusPresenter = Java.use(SPEC.classes.statusPresenter);
const Net = Java.use('com.heytap.wearable.launcher.statusbar.view.NetSignalView');
const AppsView = Java.use('com.heytap.wearable.launcher.allapps.view.AllAppsContainerView');
const AppsPresenter = Java.use(SPEC.classes.appsPresenter);
const TileBase = Java.use(SPEC.classes.tileBase);
const View = Java.use('android.view.View');
const ViewGroup = Java.use('android.view.ViewGroup');
const TextView = Java.use('android.widget.TextView');
const JInt = Java.use('java.lang.Integer');
const ArrayList = Java.use('java.util.ArrayList');
const CopyOnWriteArrayList = Java.use('java.util.concurrent.CopyOnWriteArrayList');
const Settings = Java.use('android.provider.Settings$System');
const OnClickListener = Java.use('android.view.View$OnClickListener');
const OnLongClickListener = Java.use('android.view.View$OnLongClickListener');
const Log = Java.use('android.util.Log');
const context = plugin.context;
const resolver = context.getContentResolver();

let hidden = false;
let config = parseConfig(null);
let lastError = '';
let control = null;
let net = null;
let apps = null;
let fullApps = null;
let binding = null;
let catalogText = '';
const parked = [];
let signature = '';
let lastRequest = null;

function log(message) { try { Log.i('OWOrnateHide', String(message)); } catch (_) {} }
function note(error) {
  lastError = String(error && error.message ? error.message : error).slice(0, 300);
  log(lastError);
}
function field(object, name) {
  let cls = object.getClass();
  while (cls) {
    try {
      const found = cls.getDeclaredField(name);
      found.setAccessible(true);
      return found.get(object);
    } catch (_) { cls = cls.getSuperclass(); }
  }
  throw new Error('missing field ' + name);
}
function tileId(tile) { return Java.cast(field(tile, 'a'), JInt).intValue(); }

const io = plugin.io || (function () {
  const File = Java.use('java.io.File');
  const FileOutputStream = Java.use('java.io.FileOutputStream');
  const Files = Java.use('java.nio.file.Files');
  const JString = Java.use('java.lang.String');
  return {
    read(path) {
      const file = File.$new(path);
      if (!file.isFile()) return null;
      if (file.length() > 65536) throw new Error('config too large');
      return String(JString.$new(Files.readAllBytes(file.toPath()), 'UTF-8'));
    },
    write(path, text) {
      File.$new(OUT_DIR).mkdirs();
      const temp = File.$new(path + '.tmp');
      const out = FileOutputStream.$new(temp);
      try { out.write(JString.$new(text).getBytes('UTF-8')); } finally { out.close(); }
      if (!temp.renameTo(File.$new(path))) throw new Error('rename failed: ' + path);
    }
  };
})();

function readSetting(key) {
  const value = Settings.getString.overload('android.content.ContentResolver', 'java.lang.String')
    .call(Settings, resolver, key);
  return value === null ? null : String(value);
}
function writeState(value) {
  return Settings.putString.overload('android.content.ContentResolver', 'java.lang.String', 'java.lang.String')
    .call(Settings, resolver, STATE_KEY, value ? '1' : '0');
}
function putSetting(key, value) {
  if (!Settings.putString.overload('android.content.ContentResolver', 'java.lang.String', 'java.lang.String')
    .call(Settings, resolver, key, value)) throw new Error('setting write failed: ' + key);
}
function publishState() {
  putSetting(PUBLIC_KEY, JSON.stringify({ version: 1, publisher: plugin.id, state: hidden ? 'hidden' : 'shown' }));
}
function clearNotifications() {
  const token = String(Date.now()) + '-' + Number(Java.use('android.os.Process').myPid()) + '-' + (++clearSequence);
  clearToken = token;
  notificationError = '正在清理通知';
  putSetting(CLEAR_REQUEST, JSON.stringify({ version: 1, publisher: plugin.id, token: token }));
  // Bounded receipt checks, not a resident polling service. Re-entry cancels the previous receipt.
  let remaining = 20;
  function check() {
    if (clearToken !== token) return;
    try {
      const result = JSON.parse(readSetting(CLEAR_RESULT) || 'null');
      if (result && result.version === 1 && result.token === token) {
        notificationError = result.ok === true ? '' : '通知清理失败：' + String(result.error || '未完成');
        writeLive(); return;
      }
    } catch (_) {}
    if (--remaining > 0) setTimeout(function () { Java.perform(check); }, 200);
    else { notificationError = '通知清理未确认，请检查通知组件'; writeLive(); }
  }
  setTimeout(function () { Java.perform(check); }, 200);
}
function loadConfig() { config = parseConfig(io.read(CONFIG_PATH)); }

function writeLive() {
  let pid = 0;
  try { pid = Number(Java.use('android.os.Process').myPid()); } catch (_) {}
  try {
    io.write(OUT_DIR + '/live.json', JSON.stringify({
      pid: pid, state: hidden ? 1 : 0, rev: config.rev, error: lastError, notificationError: notificationError,
      trigger: binding ? { tile: binding.id, gesture: binding.gesture.mode } : null,
      control: !!control, apps: !!apps, net: !!net
    }));
  } catch (error) { log('live write failed: ' + error); }
}
function writeAck(seq, code) {
  try { io.write(OUT_DIR + '/ack', seq + ' ' + (hidden ? 1 : 0) + ' ' + (config.rev || '-') + ' ' + code + '\n'); }
  catch (error) { log('ack write failed: ' + error); }
}

// Replaces the method and returns a caller of the original. Only for methods that no other
// payload of the shared Hook replaces (see the header comment).
function intercept(method, wrap) {
  const next = function (self, args) { return method.apply(self, args); };
  method.implementation = function () {
    const self = this, args = arguments;
    return wrap(self, args, function () { return next(self, args); });
  };
  return next;
}

// ---- Applications --------------------------------------------------------------------------
function appPackage(info) { return String(field(info, 'a')); }
function filteredApps(source) {
  const copy = ArrayList.$new();
  copy.addAll(source);
  if (!hidden) return copy;
  for (let i = copy.size() - 1; i >= 0; i--) {
    if (config.apps[appPackage(copy.get(i))]) copy.remove(i);
  }
  return copy;
}
function rememberApps(list) {
  const copy = ArrayList.$new();
  copy.addAll(list);
  const present = Object.create(null);
  for (let i = 0; i < copy.size(); i++) present[appPackage(copy.get(i))] = true;
  if (copy.size() && fullApps) {
    // Some OEM callbacks echo the displayed (already filtered) list. Keep every entry this
    // plugin removed while its package is still installed, so restoring needs no reload.
    const pm = context.getPackageManager();
    for (let i = 0; i < fullApps.size(); i++) {
      const info = fullApps.get(i);
      const name = appPackage(info);
      if (present[name] || !config.apps[name]) continue;
      try {
        pm.getApplicationInfo(name, 0);
        copy.add(Math.min(i, copy.size()), info);
      } catch (_) { continue; }
      // All launcher entries of the package are kept, not only the first one.
      for (let j = i + 1; j < fullApps.size(); j++) {
        if (appPackage(fullApps.get(j)) === name) copy.add(Math.min(j, copy.size()), fullApps.get(j));
      }
      present[name] = true;
    }
  }
  fullApps = Java.retain(copy);
}
// Java.choose suspends every thread. A thread that is inside one of our hooks waits for the
// script lock and can never be suspended, so every heap scan happens before the first hook.
if (SPEC.discoveryMode === 'javaChoose') {
  Java.choose(SPEC.classes.panel, {
    onMatch: function (value) {
      if (control !== null) return 'stop';
      captureControl(value);
      return 'stop';
    },
    onComplete: function () {}
  });
  Java.choose('com.heytap.wearable.launcher.statusbar.view.NetSignalView', {
    onMatch: function (value) { if (net === null) net = Java.retain(Java.cast(value, Net)); return 'stop'; },
    onComplete: function () {}
  });
  Java.choose('com.heytap.wearable.launcher.allapps.view.AllAppsContainerView', {
    onMatch: function (value) { if (apps === null) apps = Java.retain(Java.cast(value, AppsView)); return 'stop'; },
    onComplete: function () {}
  });
}

let lastAppsReason = 'all_changed';
const hasAppsReason = SPEC.methods.loadAppsParams.length >= 3;
const loadApps = intercept(
  AppsView.onLoadInstalledApp.overload.apply(AppsView.onLoadInstalledApp, SPEC.methods.loadAppsParams),
  function (self, args, next) {
    try {
      if (apps === null || !apps.equals(self)) apps = Java.retain(Java.cast(self, AppsView));
      if (hasAppsReason) lastAppsReason = args[2] === null ? 'all_changed' : String(args[2]);
      rememberApps(args[0]);
      return loadAppsWith(self, filteredApps(fullApps), args[1], lastAppsReason);
    } catch (error) {
      note('app filter: ' + error);
      return next();
    }
  }
);
function loadAppsWith(view, list, fresh, reason) {
  return loadApps(view, hasAppsReason ? [list, fresh, reason || lastAppsReason] : [list, fresh]);
}
function applyApps() {
  if (apps && fullApps) loadAppsWith(apps, filteredApps(fullApps), false, lastAppsReason);
}

// ---- Control-center tiles -------------------------------------------------------------------
function pages(g) { return Java.cast(field(g, 'd'), ArrayList); }
function eachTile(g, visit) {
  const list = pages(g);
  if (!list) return;
  for (let p = 0; p < list.size(); p++) {
    const page = Java.cast(list.get(p), H);
    const tiles = Java.cast(field(page, 'h'), ArrayList);
    for (let i = tiles.size() - 1; i >= 0; i--) {
      if (visit(page, tiles, i, tiles.get(i), p) === false) return;
    }
  }
}
function isTrigger(tile) {
  if (config.triggerTile === 'nfc') return String(tile.getClass().getName()) === NFC_TILE;
  return tileId(tile) === config.triggerTile;
}
function findTrigger(g) {
  let found = null;
  eachTile(g, function (_page, _tiles, _i, tile) {
    if (!isTrigger(tile)) return true;
    found = tile;
    return false;
  });
  return found;
}
// Hidden tiles are detached from their page and parked here, so showing them again needs no
// re-render (G.a belongs to the shared Hook). Entries: { page, pageIndex, index, id, tile }.
function park(page, pageIndex, index, id, tile) {
  // The capture tiles are re-created by their owner whenever the panel shows; keep one per id.
  for (let k = parked.length - 1; k >= 0; k--) if (parked[k].id === id) parked.splice(k, 1);
  parked.push({ page: Java.retain(page), pageIndex: pageIndex, index: index, id: id, tile: Java.retain(tile) });
}
if (typeof plugin.expose === 'function') plugin.expose({ parkedCount: function () { return parked.length; } });
function removeHiddenTiles(g) {
  const trigger = findTrigger(g);
  const ids = hiddenTileIds(config, trigger ? tileId(trigger) : -1);
  // Tiles are visited from the end, so the recorded indexes are those of the full page.
  eachTile(g, function (page, tiles, i, tile, p) {
    const id = tileId(tile);
    if (!ids[id]) return true;
    page.removeView(Java.cast(field(tile, 'd'), View));
    tiles.remove(i);
    park(page, p, i, id, tile);
    return true;
  });
}
function restoreHiddenTiles() {
  parked.sort(function (a, b) { return a.pageIndex - b.pageIndex || a.index - b.index; });
  const touched = [];
  while (parked.length) {
    const entry = parked.shift();
    try {
      const tiles = Java.cast(field(entry.page, 'h'), ArrayList);
      if (tiles.contains(entry.tile)) continue;
      tiles.add(Math.min(entry.index, tiles.size()), entry.tile);
      entry.page.addView(Java.cast(field(entry.tile, 'd'), View));
      touched.push(entry.page);
    } catch (error) { note('restore tile: ' + error); }
  }
  touched.forEach(function (page) { page.requestLayout(); page.invalidate(); });
}
// Cheap fingerprint of the pages; a changed one means a render or a capture-tile append.
function pagesSignature(g) {
  const list = pages(g);
  let text = '';
  for (let p = 0; list && p < list.size(); p++) {
    const page = Java.cast(list.get(p), H);
    text += page.getChildCount() + '/' + Java.cast(field(page, 'h'), ArrayList).size() + ';';
  }
  return text;
}
function scan(g, force) {
  pageFingerprint[0] = pageFingerprint[1] = '';
  const before = pagesSignature(g);
  if (!force && before === signature) return;
  if (hidden) removeHiddenTiles(g);
  bindTrigger(g);
  writeCatalog(g);
  signature = pagesSignature(g);
}
function captureControl(value) {
  const g = Java.cast(value, G);
  if (control === null || !control.equals(g)) {
    control = Java.retain(g);
    parked.length = 0;
    signature = '';
  }
  return control;
}
// G is not a View ancestor of its pages (the pager sits in an inflated layout it holds), so the
// page that is about to measure is pruned on its own. The trigger tile is recognised per tile.
const pageFingerprint = ['', ''];
function prunePage(page, pageIndex) {
  const tiles = Java.cast(field(page, 'h'), ArrayList);
  const fingerprint = page.getChildCount() + '/' + tiles.size();
  if (fingerprint === pageFingerprint[pageIndex]) return;
  if (hidden) {
    for (let i = tiles.size() - 1; i >= 0; i--) {
      const tile = tiles.get(i);
      const id = tileId(tile);
      if (!config.tiles[id] || isTrigger(tile)) continue;
      page.removeView(Java.cast(field(tile, 'd'), View));
      tiles.remove(i);
      park(page, pageIndex, i, id, tile);
    }
  }
  pageFingerprint[pageIndex] = page.getChildCount() + '/' + tiles.size();
  // New tiles may have appeared (render, capture tiles): rebind and refresh the catalog.
  if (control !== null) {
    const sig = pagesSignature(control);
    if (sig !== signature) { bindTrigger(control); writeCatalog(control); signature = pagesSignature(control); }
  }
}
// Any change to a page's tiles requests a layout, which measures the page first. Page 2 (J)
// overrides onMeasure, so both classes are covered; neither method is used by another payload.
[[H, 0], [J, 1]].forEach(function (entry) {
  const measure = entry[0].onMeasure.overload('int', 'int');
  measure.implementation = function (widthSpec, heightSpec) {
    try { prunePage(this, entry[1]); } catch (error) { note('page: ' + error); }
    return measure.call(this, widthSpec, heightSpec);
  };
});

function labelOf(tile) {
  try {
    const content = Java.cast(field(tile, 'd'), View);
    const own = content.getContentDescription();
    if (own !== null && String(own)) return String(own);
    const queue = [content];
    while (queue.length) {
      const view = queue.shift();
      const described = view.getContentDescription();
      if (described !== null && String(described)) return String(described);
      if (TextView.class.isInstance(view)) {
        const text = Java.cast(view, TextView).getText();
        if (text !== null && String(text)) return String(text);
      }
      if (ViewGroup.class.isInstance(view)) {
        const group = Java.cast(view, ViewGroup);
        for (let i = 0; i < group.getChildCount(); i++) queue.push(group.getChildAt(i));
      }
    }
  } catch (_) {}
  return '';
}
function keyOf(tile) {
  try {
    const t = Java.cast(tile, TileBase);
    return String(t[SPEC.methods.tileKey]());
  } catch (_) { return ''; }
}
function writeCatalog(g) {
  const items = [];
  const seen = Object.create(null);
  function add(tile, page) {
    const id = tileId(tile);
    if (seen[id]) return;
    seen[id] = true;
    items.push({ id: id, page: page, key: keyOf(tile), label: labelOf(tile),
      nfc: String(tile.getClass().getName()) === NFC_TILE });
  }
  try {
    const presenter = Java.cast(field(g, 'mPresenter'), StatusPresenter);
    const full = Java.cast(field(presenter, 'c'), CopyOnWriteArrayList);
    for (let i = 0; i < full.size(); i++) add(full.get(i), -1);
  } catch (error) { note('catalog: ' + error); }
  // Tiles appended outside the presenter list (screenshot/record) are taken from the pages.
  eachTile(g, function (_page, _tiles, _i, tile, p) { add(tile, p); return true; });
  const text = JSON.stringify(items);
  if (text === catalogText) return;
  catalogText = text;
  try { io.write(OUT_DIR + '/tiles.json', text); } catch (error) { log('catalog write failed: ' + error); }
}

// ---- Trigger tile and gestures --------------------------------------------------------------
const ListenerInfoField = (function () {
  const found = View.class.getDeclaredField('mListenerInfo');
  found.setAccessible(true);
  return found;
})();
function listeners(view) {
  const info = ListenerInfoField.get(view);
  if (info === null) return { click: null, long: null };
  return { click: field(info, 'mOnClickListener'), long: field(info, 'mOnLongClickListener') };
}
function sameObject(a, b) { return a !== null && b !== null && a.equals(b); }

const TriggerClick = Java.registerClass({
  name: 'dev.owornate.hide.TriggerClick',
  implements: [OnClickListener],
  methods: { onClick: function (view) { if (binding) binding.gesture.click(Java.retain(view)); } }
});
const TriggerLongClick = Java.registerClass({
  name: 'dev.owornate.hide.TriggerLongClick',
  implements: [OnLongClickListener],
  methods: { onLongClick: function (view) { return binding ? binding.gesture.longClick(view) : false; } }
});
const clickWrapper = TriggerClick.$new();
const longWrapper = TriggerLongClick.$new();

function clickTarget(tile) {
  const content = Java.cast(field(tile, 'd'), View);
  const image = context.getResources().getIdentifier('tile_image', 'id', LAUNCHER);
  const candidates = [];
  if (image) {
    const found = content.findViewById(image);
    if (found !== null) candidates.push(Java.cast(found, View));
  }
  candidates.push(content);
  for (let i = 0; i < candidates.length; i++) {
    const current = listeners(candidates[i]);
    if (current.click !== null || current.long !== null) return candidates[i];
  }
  return candidates[0];
}
function unbindTrigger() {
  if (!binding) return;
  const old = binding;
  binding = null;
  old.gesture.cancel();
  try {
    const current = listeners(old.view);
    if (sameObject(current.click, clickWrapper)) {
      old.view.setOnClickListener(old.click === null ? null : Java.cast(old.click, OnClickListener));
      old.view.setClickable(old.clickable);
    }
    if (sameObject(current.long, longWrapper)) {
      old.view.setOnLongClickListener(old.long === null ? null : Java.cast(old.long, OnLongClickListener));
      old.view.setLongClickable(old.longClickable);
    }
  } catch (error) { note('unbind: ' + error); }
}
function bindTrigger(g) {
  const tile = findTrigger(g);
  if (tile === null) { unbindTrigger(); return; }
  const view = clickTarget(tile);
  const mode = config.gesture;
  if (binding && binding.view.equals(view) && binding.gesture.mode === mode) {
    const current = listeners(view);
    const intact = mode === 'long' ? sameObject(current.long, longWrapper) : sameObject(current.click, clickWrapper);
    if (intact) return;
  }
  unbindTrigger();
  const original = listeners(view);
  const next = {
    id: tileId(tile), tile: Java.retain(tile), view: Java.retain(view),
    click: original.click, long: original.long,
    clickable: view.isClickable(), longClickable: view.isLongClickable(), gesture: null
  };
  next.gesture = createGesture(mode, function () { return Date.now(); }, {
    set: function (fn, ms) { return setTimeout(function () { Java.scheduleOnMainThread(fn); }, ms); },
    clear: function (handle) { clearTimeout(handle); }
  }, {
    toggle: function () { toggleFromTile(next); },
    click: function (target) {
      if (next.click !== null) Java.cast(next.click, OnClickListener).onClick(target);
    },
    longClick: function (target) {
      return next.long !== null && !!Java.cast(next.long, OnLongClickListener).onLongClick(target);
    }
  });
  if (mode === 'long') view.setOnLongClickListener(longWrapper);
  else view.setOnClickListener(clickWrapper);
  binding = next;
}
function toggleFromTile(source) {
  lastError = '';
  try {
    setHidden(!hidden);
    log('tile ' + source.id + ' ' + source.gesture.mode + ' hidden=' + hidden);
  } catch (error) { note('toggle: ' + error); }
  writeLive();
  // A toggle button may flip its own checked look before the listener runs; resync it.
  try {
    const t = Java.cast(source.tile, TileBase);
    t[SPEC.methods.tileRefresh]();
  } catch (error) { note('tile refresh: ' + error); }
}

// ---- Network status icons -------------------------------------------------------------------
function hideNetwork() { return hidden && config.hideNetworkStatus; }
const MOBILE_ICON_FIELD = 'a';
let savedMobileIndex = -1, savedWifiIndex = -1;
let savedMobileVis = -1, savedWifiVis = -1;
const netSetMethod = Net[SPEC.methods.netSet].overload('android.view.View', 'int');
const netSet = intercept(netSetMethod, function (self, args, next) {
  try {
    if (hideNetwork() && args[0] !== null && args[0].equals(field(self, MOBILE_ICON_FIELD))) {
      return netSetWith(self, args[0], 8);
    }
  } catch (error) { note('net set: ' + error); }
  return next();
});
function netSetWith(view, child, visibility) { return netSet(view, [child, visibility]); }
const netWifi = intercept(Net.f.overload(), function (self, _args, next) {
  const result = next();
  if (hideNetwork()) {
    try { Java.cast(field(self, 'g'), View).setVisibility(8); } catch (error) { note('wifi icon: ' + error); }
  }
  return result;
});
function viewIndex(group, child) {
  try { return typeof group.indexOfChild === 'function' ? Number(group.indexOfChild(child)) : -1; } catch (_) { return -1; }
}
function viewVis(view) {
  try { return typeof view.getVisibility === 'function' ? Number(view.getVisibility()) : -1; } catch (_) { return -1; }
}
function refreshMobile(n) {
  const mName = SPEC.methods.netRefresh;
  try {
    if (Net[mName] && typeof Net[mName].overload === 'function') { Net[mName].overload().call(n); return true; }
    const underscored = '_' + mName;
    if (Net[underscored] && typeof Net[underscored].overload === 'function') { Net[underscored].overload().call(n); return true; }
    const m = Net.class.getDeclaredMethod.overload('java.lang.String', '[Ljava.lang.Class;')
      .call(Net.class, mName, Java.array('java.lang.Class', []));
    m.setAccessible(true);
    m.invoke(n, null);
    return true;
  } catch (err) {
    if (SPEC.discoveryMode === 'javaChoose') throw err;
    note('net refresh: ' + err);
    return false;
  }
}
function applyTop(n) {
  const parent = Java.cast(n, ViewGroup);
  const mobile = Java.cast(field(n, MOBILE_ICON_FIELD), View);
  const wifi = Java.cast(field(n, 'g'), View);
  if (hideNetwork()) {
    if (mobile.getParent() !== null) {
      if (savedMobileIndex < 0) savedMobileIndex = viewIndex(parent, mobile);
      if (savedMobileVis < 0) savedMobileVis = viewVis(mobile);
    }
    if (wifi.getParent() !== null) {
      if (savedWifiIndex < 0) savedWifiIndex = viewIndex(parent, wifi);
      if (savedWifiVis < 0) savedWifiVis = viewVis(wifi);
    }
    netSetWith(n, mobile, 8);
    wifi.setVisibility(8);
    // OEM callbacks may set visibility back to VISIBLE; detached children are never drawn.
    if (mobile.getParent() !== null) parent.removeView(mobile);
    if (wifi.getParent() !== null) parent.removeView(wifi);
  } else {
    const hasCount = typeof parent.getChildCount === 'function';
    if (mobile.getParent() === null) {
      const idx = savedMobileIndex >= 0 ? savedMobileIndex : 2;
      parent.addView(mobile, hasCount ? Math.min(idx, parent.getChildCount()) : idx, mobile.getLayoutParams());
    }
    if (wifi.getParent() === null) {
      const idx = savedWifiIndex >= 0 ? savedWifiIndex : 4;
      parent.addView(wifi, hasCount ? Math.min(idx, parent.getChildCount()) : idx, wifi.getLayoutParams());
    }
    savedMobileIndex = -1;
    savedWifiIndex = -1;
    if (!refreshMobile(n)) {
      netSetWith(n, mobile, savedMobileVis >= 0 ? savedMobileVis : 8);
    }
    savedMobileVis = -1;
    savedWifiVis = -1;
    netWifi(n, []);
  }
}
intercept(Net.onAttachedToWindow.overload(), function (self, _args, next) {
  const result = next();
  try {
    if (net === null || !net.equals(self)) net = Java.retain(Java.cast(self, Net));
    if (hideNetwork()) applyTop(net);
  } catch (error) { note('net attach: ' + error); }
  return result;
});
const statusFilterMethod = StatusPresenter[SPEC.methods.statusFilter].overload('android.view.View', 'java.util.ArrayList');
intercept(statusFilterMethod, function (_self, args, next) {
  if (hideNetwork() && args[0] !== null) {
    try {
      const tag = args[0].getTag();
      if (tag !== null && (String(tag) === 'mobile' || String(tag) === 'wifi')) return undefined;
    } catch (error) { note('status filter: ' + error); }
  }
  return next();
});

// ---- State, requests and initial attachment -------------------------------------------------
function applyAll() {
  // Restoring needs no control-center reference; pages re-prune themselves at their next measure.
  try { restoreHiddenTiles(); if (control !== null) scan(control, true); } catch (error) { note('tiles: ' + error); }
  if (net !== null) {
    try { applyTop(net); } catch (error) { note('network: ' + error); }
  }
  try { applyApps(); } catch (error) { note('apps: ' + error); }
}
function setHidden(next) {
  const before = hidden;
  hidden = next;
  if (!writeState(next)) {
    hidden = before;
    throw new Error('state write failed');
  }
  try { publishState(); }
  catch (error) { hidden = before; writeState(before); throw error; }
  applyAll();
  if (!before && next && config.clearNotificationsOnHide) {
    try { clearNotifications(); }
    catch (error) { notificationError = '通知清理请求失败：' + String(error); }
  }
  if (!next) { clearToken = ''; notificationError = ''; }
  writeLive();
}
function handleRequest() {
  const raw = readSetting(REQUEST_KEY);
  if (raw === null || raw === lastRequest) return;
  lastRequest = raw;
  const match = /^([0-9a-f]{8,36}):(hide|show|reload)$/.exec(raw);
  if (!match) { log('ignored request ' + raw); return; }
  lastError = '';
  try {
    let configError = '';
    try { loadConfig(); }
    catch (error) {
      // Restoring never depends on a readable configuration; hiding and reloading do.
      if (match[2] !== 'show') throw error;
      configError = 'config: ' + String(error && error.message ? error.message : error).slice(0, 280);
    }
    if (match[2] === 'reload') applyAll();
    else setHidden(match[2] === 'hide');
    // An apply step that failed is reported; the written state is still the real state.
    if (!lastError) lastError = configError;
    writeLive();
    writeAck(match[1], lastError ? 'partial' : 'ok');
  } catch (error) {
    note(match[2] + ': ' + error);
    writeLive();
    writeAck(match[1], match[2] === 'reload' ? 'config' : 'state');
  }
}

const RequestObserver = Java.registerClass({
  name: 'dev.owornate.hide.RequestObserver',
  superClass: Java.use('android.database.ContentObserver'),
  methods: {
    $init: {
      returnType: 'void', argumentTypes: ['android.os.Handler'],
      implementation: function (handler) { this.$super.$init(handler); }
    },
    onChange: {
      returnType: 'void', argumentTypes: ['boolean'],
      implementation: function (_self) {
        try { handleRequest(); } catch (error) { note('request: ' + error); }
      }
    }
  }
});

// A request written before this process started was answered by the previous one or has
// expired. Remember it so it is never executed again.
lastRequest = readSetting(REQUEST_KEY);
hidden = readSetting(STATE_KEY) === '1';
try { publishState(); } catch (error) { note('public state: ' + error); }
try { loadConfig(); } catch (error) { note('config: ' + error); }
resolver.registerContentObserver.overload('android.net.Uri', 'boolean', 'android.database.ContentObserver')
  .call(resolver, Settings.getUriFor(REQUEST_KEY), false,
    RequestObserver.$new(Java.use('android.os.Handler').$new(Java.use('android.os.Looper').getMainLooper())));

Java.scheduleOnMainThread(function () {
  try {
    if (SPEC.discoveryMode === 'wmgWalk') {
      try {
        const wmg = Java.use('android.view.WindowManagerGlobal').getInstance();
        const views = Java.cast(field(wmg, 'mViews'), ArrayList);
        const queue = [];
        for (let i = 0; i < views.size(); i++) queue.push(views.get(i));
        while (queue.length) {
          const v = queue.shift();
          const name = String(v.getClass().getName());
          if (name === 'com.heytap.wearable.launcher.statusbar.view.StatusPanelView' && control === null) {
            const ctrl = field(v, SPEC.panelViewControlField);
            if (ctrl !== null) captureControl(ctrl);
          } else if (name === SPEC.classes.panel && control === null) captureControl(v);
          else if (name === 'com.heytap.wearable.launcher.statusbar.view.NetSignalView' && net === null) net = Java.retain(Java.cast(v, Net));
          else if (name === 'com.heytap.wearable.launcher.allapps.view.AllAppsContainerView' && apps === null) apps = Java.retain(Java.cast(v, AppsView));
          if (ViewGroup.class.isInstance(v)) {
            const vg = Java.cast(v, ViewGroup);
            for (let j = 0; j < vg.getChildCount(); j++) queue.push(vg.getChildAt(j));
          }
        }
      } catch (walkErr) { note('wmg walk: ' + walkErr); }
    }
    if (control !== null) scan(control, true);
    if (net !== null && hideNetwork()) applyTop(net);
    // The app model may have loaded before injection; reload it once from the presenter.
    if (apps !== null) {
      const presenter = Java.cast(field(apps, 'mPresenter'), AppsPresenter);
      presenter.b.overload().call(presenter);
    }
  } catch (error) { note('initial: ' + error); }
  writeLive();
  log('ready hidden=' + hidden);
});
