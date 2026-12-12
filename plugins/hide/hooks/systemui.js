// app-v1 SystemUI factory. One-shot notification presentation cleanup on A.92.
// No application lifecycle changes, message database access or notification interception.
const requestKey = 'owornate_hide_clear_request.' + plugin.id;
const resultKey = 'owornate_hide_clear_result.' + plugin.id;
const publicKey = 'owornate_hide_public.' + plugin.id;
const Settings = Java.use('android.provider.Settings$System');
const resolver = plugin.context.getContentResolver();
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
    managerClass: 'b.e.a.p.h.o.d',
    recordClass: 'b.e.a.p.h.t.b',
    instanceMethod: 'y',
    clearBulkMethod: 'r',
    remainingMode: 'method:f',
    removeMethod: 'a'
  },
  ow3p: {
    managerClass: 'c.f.b.e.f.d.e',
    recordClass: 'c.f.b.e.f.i.c',
    instanceMethod: 'g',
    clearBulkMethod: null,
    remainingMode: 'field:a',
    removeMethod: 'b'
  }
};
const PROFILE = detectProfile();
const SPEC = SPECS[PROFILE] || SPECS.ow2;
if (typeof plugin.expose === 'function') {
  plugin.expose({ SPECS: SPECS, detectProfile: detectProfile });
}
const Collector = Java.use('com.heytap.wearable.systemui.notification.service.NotificationCollectorService');
const Manager = Java.use(SPEC.managerClass);
const Record = Java.use(SPEC.recordClass);
const ArrayList = Java.use('java.util.ArrayList');
function read(key) {
  const text = Settings.getString.overload('android.content.ContentResolver', 'java.lang.String')
    .call(Settings, resolver, key);
  return text === null ? null : String(text);
}
function result(token, ok, error) {
  const value = JSON.stringify({ version: 1, token: token, ok: ok, error: error || '' });
  if (!Settings.putString.overload('android.content.ContentResolver', 'java.lang.String', 'java.lang.String')
    .call(Settings, resolver, resultKey, value)) throw new Error('notification receipt write failed');
}
// A stored request is not replayed on injection, process restart or reboot.
let seen = read(requestKey);
function changed() {
  const raw = read(requestKey);
  if (raw === seen) return;
  seen = raw;
  let request;
  try { request = JSON.parse(raw); } catch (_) { return; }
  if (!request || request.version !== 1 || request.publisher !== plugin.id ||
      typeof request.token !== 'string' || !/^[0-9]+-[0-9]+-[0-9]+$/.test(request.token)) return;
  Java.scheduleOnMainThread(function () {
    try {
      if (read(requestKey) !== raw) return;
      const state = JSON.parse(read(publicKey) || 'null');
      if (!state || state.version !== 1 || state.publisher !== plugin.id || state.state !== 'hidden') {
        result(request.token, false, '已退出隐藏，未执行清理'); return;
      }
      const collector = Collector.a();
      if (!collector) throw new Error('notification listener unavailable');
      const manager = Manager[SPEC.instanceMethod]();
      if (SPEC.clearBulkMethod) manager[SPEC.clearBulkMethod]();
      collector.cancelAllNotifications();
      const remaining = ArrayList.$new();
      if (SPEC.remainingMode.indexOf('field:') === 0) {
        const fA = Manager.class.getDeclaredField(SPEC.remainingMode.slice(6));
        fA.setAccessible(true);
        remaining.addAll(Java.cast(fA.get(manager), ArrayList));
      } else {
        remaining.addAll(manager[SPEC.remainingMode.slice(7)]());
      }
      const remove = manager[SPEC.removeMethod].overload(SPEC.recordClass, 'boolean');
      for (let i = 0; i < remaining.size(); i++) remove.call(manager, Java.cast(remaining.get(i), Record), true);
      result(request.token, true, '');
    } catch (error) {
      try { result(request.token, false, String(error).slice(0, 240)); }
      catch (receiptError) { plugin.report(receiptError); }
    }
  });
}
const Observer = Java.registerClass({
  name: 'dev.owornate.hide.NotificationObserver',
  superClass: Java.use('android.database.ContentObserver'),
  methods: {
    $init: { returnType: 'void', argumentTypes: ['android.os.Handler'],
      implementation: function (handler) { this.$super.$init(handler); } },
    onChange: { returnType: 'void', argumentTypes: ['boolean'],
      implementation: function () { try { changed(); } catch (error) { plugin.report(error); } } }
  }
});
const observer = Java.retain(Observer.$new(Java.use('android.os.Handler').$new(Java.use('android.os.Looper').getMainLooper())));
resolver.registerContentObserver.overload('android.net.Uri', 'boolean', 'android.database.ContentObserver')
  .call(resolver, Settings.getUriFor(requestKey), false, observer);
