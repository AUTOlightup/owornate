// OPPO Watch 2 A.92 Settings: remove dashboard rows from the adapter data.
// The physical radios and eSIM services are not changed.
Java.perform(function () {
  const Main = Java.use('com.android.settings.heytap.SettingsMainActivity');
  const Adapter = Java.use('com.android.settings.heytap.dashboard.DashboardWatchAdapter');
  const List = Java.use('java.util.List');
  const Settings = Java.use('android.provider.Settings$System');
  const Log = Java.use('android.util.Log');
  const key = 'codex_watchhide_native';
  function log(value) { try { Log.i('WatchHideSettings', String(value)); } catch (_) {} }
  function field(object, name) {
    const f = object.getClass().getDeclaredField(name);
    f.setAccessible(true);
    return f.get(object);
  }
  function isHidden(activity) {
    return Settings.getInt.overload('android.content.ContentResolver', 'java.lang.String', 'int')
      .call(Settings, activity.getContentResolver(), key, 0) === 1;
  }
  function apply(activity) {
    // OEM onResume calls loadData, rebuilding the complete original list.
    // On injection into an already-open page, remove its two live rows now.
    if (!isHidden(activity)) return;
    const rawList = field(activity, 'mDashBeanList');
    if (!rawList) return;
    const list = Java.cast(rawList, List);
    const resources = activity.getResources();
    const network = String(resources.getString(0x7f0c0f3d)); // R.string.network_connected
    const esim = String(resources.getString(0x7f0c1158));    // R.string.hey_esim_manager
    let removed = 0;
    for (let i = list.size() - 1; i >= 0; i--) {
      const title = String(field(list.get(i), 'title'));
      if (title !== network && title !== esim && title !== '网络与连接' && title !== 'eSIM管理') continue;
      list.remove(i);
      removed++;
    }
    if (removed) {
      const adapter = Java.cast(field(activity, 'mDashboardAdapter'), Adapter);
      adapter.setmList(list);
      log('removed settings rows=' + removed);
    }
  }
  const resume = Main.onResume.overload();
  resume.implementation = function () {
    const result = resume.call(this);
    try { apply(this); } catch (e) { log('onResume error: ' + e + '\n' + e.stack); }
    return result;
  };
  let matched = 0;
  Java.choose('com.android.settings.heytap.SettingsMainActivity', {
    onMatch: function (activity) {
      if (matched++) return;
      const retained = Java.retain(activity);
      Java.scheduleOnMainThread(function () {
        try { apply(retained); } catch (e) { log('initial apply error: ' + e + '\n' + e.stack); }
      });
    },
    onComplete: function () { log('ready activity=' + matched); }
  });
});
