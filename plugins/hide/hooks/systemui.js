// app-v1 SystemUI factory. One-shot notification presentation cleanup on A.92.
// No application lifecycle changes, message database access or notification interception.
const requestKey = 'owornate_hide_clear_request.' + plugin.id;
const resultKey = 'owornate_hide_clear_result.' + plugin.id;
const publicKey = 'owornate_hide_public.' + plugin.id;
const Settings = Java.use('android.provider.Settings$System');
const resolver = plugin.context.getContentResolver();
const Collector = Java.use('com.heytap.wearable.systemui.notification.service.NotificationCollectorService');
const Manager = Java.use('b.e.a.p.h.o.d');
const Record = Java.use('b.e.a.p.h.t.b');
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
      const manager = Manager.y();
      // Existing OEM bulk path clears history, unread counts, popups and MCU cards.
      manager.r();
      collector.cancelAllNotifications();
      // Ongoing records can remain after bulk cleanup; remove presentation via OEM single-record path.
      const remaining = ArrayList.$new(); remaining.addAll(manager.f());
      const remove = manager.a.overload('b.e.a.p.h.t.b', 'boolean');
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
