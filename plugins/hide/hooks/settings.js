// 一键隐藏：设置组件。app-v1 hooks/settings.js，内容是 factory 函数体，参数为 plugin。
// 仅适用 OW20W1_11_A.92 的 com.android.settings。隐藏时从设置首页的适配器数据移除
// “网络与连接”“eSIM管理”两行，不改变真实网络、eSIM 服务或任何系统开关。
// plugin.io 只由本机测试提供。
const CONFIG_PATH = '/data/local/tmp/owornate-plugins/' + plugin.id + '/config.json';
const STATE_KEY = 'owornate_hide_state';
const TITLES = ['网络与连接', 'eSIM管理', '连接与共享', 'WLAN'];
const RESOURCE_NAMES = ['network_connected', 'hey_esim_manager', 'heytap_connect', 'heytap_wlan'];
function detectProfile() {
  if (globalThis.__owTestProfile) return String(globalThis.__owTestProfile);
  try {
    return String(Java.use('android.os.Build').MODEL.value) === 'OWW211' ? 'ow3p' : 'ow2';
  } catch (_) {
    return 'ow2';
  }
}
const SPECS = {
  ow2: { discoveryMode: 'javaChoose' },
  ow3p: { discoveryMode: 'onResumeOnly' }
};
const PROFILE = detectProfile();
const SPEC = SPECS[PROFILE] || SPECS.ow2;
if (typeof plugin.expose === 'function') {
  plugin.expose({ SPECS: SPECS, detectProfile: detectProfile });
}

const Main = Java.use('com.android.settings.heytap.SettingsMainActivity');
const Adapter = Java.use('com.android.settings.heytap.dashboard.DashboardWatchAdapter');
const List = Java.use('java.util.List');
const Settings = Java.use('android.provider.Settings$System');
const Log = Java.use('android.util.Log');
const context = plugin.context;
const resolver = context.getContentResolver();
let current = null;
let removed = 0;
let lastError = '';

const io = plugin.io || (function () {
  const File = Java.use('java.io.File');
  const FileOutputStream = Java.use('java.io.FileOutputStream');
  const Files = Java.use('java.nio.file.Files');
  const JString = Java.use('java.lang.String');
  const dir = String(context.createDeviceProtectedStorageContext().getFilesDir().getAbsolutePath()) + '/owornate-hide';
  return {
    read(path) {
      const file = File.$new(path);
      if (!file.isFile()) return null;
      if (file.length() > 65536) throw new Error('config too large');
      return String(JString.$new(Files.readAllBytes(file.toPath()), 'UTF-8'));
    },
    writeLive(text) {
      File.$new(dir).mkdirs();
      const temp = File.$new(dir + '/live.json.tmp');
      const out = FileOutputStream.$new(temp);
      try { out.write(JString.$new(text).getBytes('UTF-8')); } finally { out.close(); }
      if (!temp.renameTo(File.$new(dir + '/live.json'))) throw new Error('rename failed');
    }
  };
})();

function log(message) { try { Log.i('OWOrnateHideSettings', String(message)); } catch (_) {} }
function note(error) { lastError = String(error && error.message ? error.message : error).slice(0, 300); log(lastError); }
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

/** Rows are hidden only while the plugin state is hidden and the network option is on. */
function active() {
  const state = Settings.getString.overload('android.content.ContentResolver', 'java.lang.String')
    .call(Settings, resolver, STATE_KEY);
  if (state === null || String(state) !== '1') return false;
  const text = io.read(CONFIG_PATH);
  if (text === null) return true; // defaults: both network options on
  const config = JSON.parse(text);
  return config.hideNetworkSettings !== false;
}
function titles(activity) {
  const values = TITLES.slice();
  const resources = activity.getResources();
  RESOURCE_NAMES.forEach(function (name) {
    try {
      const id = resources.getIdentifier(name, 'string', activity.getPackageName());
      if (id) values.push(String(resources.getString(id)));
    } catch (_) {}
  });
  return values;
}
function apply(activity) {
  // The OEM onResume rebuilds the complete original list before this runs.
  if (!active()) return 0;
  const raw = field(activity, 'mDashBeanList');
  if (raw === null) return 0;
  const list = Java.cast(raw, List);
  const names = titles(activity);
  let count = 0;
  for (let i = list.size() - 1; i >= 0; i--) {
    if (names.indexOf(String(field(list.get(i), 'title'))) < 0) continue;
    list.remove(i);
    count++;
  }
  if (count) Java.cast(field(activity, 'mDashboardAdapter'), Adapter).setmList(list);
  return count;
}
function writeLive() {
  let pid = 0;
  try { pid = Number(Java.use('android.os.Process').myPid()); } catch (_) {}
  try { io.writeLive(JSON.stringify({ pid: pid, removed: removed, error: lastError })); }
  catch (error) { log('live write failed: ' + error); }
}
function refresh(activity) {
  lastError = '';
  try { removed = apply(activity); } catch (error) { note(error); }
  writeLive();
}

if (SPEC.discoveryMode === 'javaChoose') {
  Java.choose('com.android.settings.heytap.SettingsMainActivity', {
    onMatch: function (activity) {
      if (current !== null) return 'stop';
      current = Java.retain(activity);
      return 'stop';
    },
    onComplete: function () {}
  });
}

const onResume = Main.onResume.overload();
onResume.implementation = function () {
  const result = onResume.apply(this, arguments);
  if (current === null || !current.equals(this)) current = Java.retain(this);
  refresh(this);
  return result;
};

// Hiding applies at once to the last resumed page (a page in the background is rebuilt by its
// next onResume anyway). Restoring re-adds the rows on the next onResume: a page left open
// shows them again after it is reopened.
const StateObserver = Java.registerClass({
  name: 'dev.owornate.hide.SettingsStateObserver',
  superClass: Java.use('android.database.ContentObserver'),
  methods: {
    $init: {
      returnType: 'void', argumentTypes: ['android.os.Handler'],
      implementation: function (handler) { this.$super.$init(handler); }
    },
    onChange: {
      returnType: 'void', argumentTypes: ['boolean'],
      implementation: function (_self) { if (current !== null) refresh(current); }
    }
  }
});
resolver.registerContentObserver.overload('android.net.Uri', 'boolean', 'android.database.ContentObserver')
  .call(resolver, Settings.getUriFor(STATE_KEY), false,
    StateObserver.$new(Java.use('android.os.Handler').$new(Java.use('android.os.Looper').getMainLooper())));

Java.scheduleOnMainThread(function () {
  // Injection into an already-open page: remove its live rows now.
  if (current !== null) refresh(current);
  else writeLive();
  log('ready');
});
