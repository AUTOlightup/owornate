Java.perform(function () {
  // v14 base block. Replaces v13's first Java.perform block: the one-key-hide
  // responsibilities (NFC tile toggle, app/tile/network filtering, the old hide state key
  // and its RPC) are gone and now live in the optional dev.owornate.hide plugin. What remains is the control-center theme
  // binding, the detail-window theme, the WristAI header redirect and the theme RPC.
  const G = Java.use('e.e.c.b.u.h.G');
  const StatusPresenter = Java.use('e.e.c.b.u.e.b');
  const Context = Java.use('android.content.Context');
  const View = Java.use('android.view.View');
  const Log = Java.use('android.util.Log');
  let context = null;
  let control = null;

  function log(message) {
    try { Log.i('WatchHideNative', String(message)); } catch (_) {}
    try { send({ phase: String(message) }); } catch (_) {}
  }
  function errorText(error) { return String(error) + (error && error.stack ? '\n' + error.stack : ''); }
  function field(object, name) {
    let cls = object.getClass();
    while (cls) {
      try {
        const f = cls.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(object);
      } catch (_) { cls = cls.getSuperclass(); }
    }
    throw new Error('missing field ' + name);
  }
  function setContext(value) {
    if (!context) context = Java.retain(Java.cast(value, Context));
  }
  let theme = null;
  function ensureTheme() {
    if (theme) return theme;
    const Thread = Java.use('android.app.ActivityThread');
    const Loader = Java.use('dalvik.system.DexClassLoader');
    const File = Java.use('java.io.File');
    const app = Thread.currentApplication();
    const cache = File.$new(app.getCodeCacheDir(), 'watchface-theme-v2');
    if (!cache.exists() && !cache.mkdir()) throw new Error('Theme code cache unavailable');
    const loader = Loader.$new('/data/local/tmp/watchface-theme/theme.jar', cache.getAbsolutePath(), null, app.getClassLoader());
    theme = Java.ClassFactory.get(loader).use('dev.codex.watchtheme.ControlTheme');
    theme.start(app);
    return theme;
  }
  function bindTheme(g) {
    const retained = Java.retain(g);
    Java.scheduleOnMainThread(function () {
      try {
        const bridge = ensureTheme();
        const id = context.getResources().getIdentifier('status_bar', 'id', 'com.heytap.wearable.launcher');
        const root = retained.findViewById.overload('int').call(retained, id);
        if (root) bridge.bind(Java.cast(root, View));
      } catch (e) { log('theme bind error: ' + errorText(e)); }
      finally { retained.$dispose(); }
    });
  }
  function themeMain(fn) {
    return new Promise(function (resolve) {
      Java.scheduleOnMainThread(function () {
        try { const bridge=ensureTheme(); fn(bridge); resolve(JSON.parse(String(bridge.status()))); }
        catch(e) { resolve({ ready:false, error:String(e) }); }
      });
    });
  }
  function captureControl(value) {
    control = Java.retain(Java.cast(value, G));
    setContext(field(control, 'mContext'));
    bindTheme(control);
  }

  const render = G.a.overload('java.util.concurrent.CopyOnWriteArrayList');
  render.implementation = function (list) {
    const result = render.call(this, list);
    try { captureControl(this); }
    catch (e) { log('render error: ' + errorText(e)); }
    return result;
  };
  const initView = G.initView.overload('android.view.View');
  initView.implementation = function (view) {
    const result = initView.call(this, view);
    try { captureControl(this); } catch (e) { log('init error: ' + e); }
    return result;
  };

  // v8: native detail window, built from original-color status snapshots.
  const showDetails = StatusPresenter.a.overload('android.view.View');
  showDetails.implementation = function (view) {
    let bridge = null;
    try { bridge = ensureTheme(); bridge.beginDetails(); }
    catch (e) { log('detail theme prepare error: ' + errorText(e)); }
    try {
      const result = showDetails.call(this, view);
      try {
        if (bridge) {
          const dialog = field(this, 'f');
          if (dialog) { const root = field(dialog, 'a'); if (root) bridge.bindDetails(Java.cast(root, View)); }
        }
      } catch (e) { log('detail theme bind error: ' + errorText(e)); }
      return result;
    } finally { if (bridge) bridge.endDetails(); }
  };

  // v9: redirect only the QuickCenter Breeno header's launch callback.
  // Keep the OEM click/gesture/animation guards and resolve the installed app.
  try {
    const BreenoHeader = Java.use('e.e.c.b.n.f.la');
    const headerLaunch = BreenoHeader.a.overload('android.os.Bundle');
    headerLaunch.implementation = function (_bundle) {
      try {
        const app = Java.use('android.app.ActivityThread').currentApplication();
        const intent = app.getPackageManager().getLaunchIntentForPackage('com.example.wristai');
        if (!intent) throw new Error('WristAI launcher activity unavailable');
        intent.addFlags(0x10000000);
        app.startActivity(intent);
        log('QuickCenter header opened com.example.wristai');
      } catch (e) {
        log('QuickCenter WristAI launch error: ' + errorText(e));
      }
    };
    log('QuickCenter WristAI header hook ready');
  } catch (e) { log('QuickCenter WristAI hook error: ' + errorText(e)); }

  let matched = 0;
  Java.choose('e.e.c.b.u.h.G', {
    onMatch: function (g) {
      if (matched++) return;
      try { captureControl(g); }
      catch (e) { log('initial control error: ' + e); }
    },
    onComplete: function () { log('control instances=' + matched); }
  });
  log('hooks ready');
  rpc.exports = {
    themestatus: function () { return themeMain(function () {}); },
    themecorners: function (enabled) { return themeMain(function (bridge) { bridge.setCorners(!!enabled); }); },
    thememode: function (value) { return themeMain(function (bridge) { bridge.setMode(String(value)); }); },
    themeseed: function (seed) { return themeMain(function (bridge) { bridge.setSeed(seed | 0); }); },
    themerefresh: function () { return themeMain(function (bridge) { bridge.refresh(); }); }
  };
});
