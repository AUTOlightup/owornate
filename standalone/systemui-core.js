// WatchWorkshop self-owned SystemUI-process coordinator. Loaded only into
// com.heytap.wearable.systemui; feature code comes from imported app-v1 hooks/systemui.js payloads.
// OPPO Watch2 OW20W1_11_A.92 only. This coordinator has no QQ, WatchHide or notification policy.
Java.perform(function () {
  'use strict';
  const MARKER = '/data/user_de/0/com.heytap.wearable.systemui/files/watchworkshop-systemui.json';
  const MASK = 'owornate_systemui_plugins';
  const ID = /^[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?)+$/;
  const app = Java.use('android.app.ActivityThread').currentApplication();
  const Settings = Java.use('android.provider.Settings$System');
  const Log = Java.use('android.util.Log');
  const extensions = Object.create(null);
  const registered = Object.create(null);
  const errors = [];
  let committed = false;

  function message(error) { return error && error.message ? String(error.message) : String(error); }
  function record(scope, error) {
    const text = String(scope) + ': ' + message(error);
    if (errors.indexOf(text) < 0) errors.push(text);
    try { Log.e('WatchWorkshopSystemUI', text); } catch (_) {}
  }
  function write() {
    let pid = 0;
    try { pid = Number(Java.use('android.os.Process').myPid()); } catch (_) {}
    try {
      const File = Java.use('java.io.File');
      const file = File.$new(MARKER);
      file.getParentFile().mkdirs();
      const out = Java.use('java.io.FileOutputStream').$new(file);
      try {
        out.write(Java.use('java.lang.String').$new(JSON.stringify({
          version: 1, pid: pid, error: errors.join('; '), extensions: Object.assign({}, extensions)
        })).getBytes('UTF-8'));
      } finally { out.close(); }
    } catch (error) {
      try { Log.e('WatchWorkshopSystemUI', message(error)); } catch (_) {}
    }
  }

  try {
    const raw = Settings.getString.overload('android.content.ContentResolver', 'java.lang.String')
      .call(Settings, app.getContentResolver(), MASK);
    const declared = raw === null ? {} : JSON.parse(String(raw));
    if (!declared || Array.isArray(declared) || typeof declared !== 'object') throw new Error('invalid SystemUI plugin mask');
    Object.keys(declared).forEach(function (id) {
      if (id.length > 80 || !ID.test(id) || typeof declared[id] !== 'boolean') {
        throw new Error('invalid SystemUI plugin mask entry');
      }
      extensions[id] = declared[id];
    });
  } catch (error) { record('bootstrap', error); }

  globalThis.__watchWorkshopSystemUI = Object.freeze({
    register(id, factory) {
      if (!Object.prototype.hasOwnProperty.call(extensions, id) || registered[id]) {
        record(id, 'undeclared or duplicate SystemUI plugin');
        return;
      }
      registered[id] = true;
      if (!extensions[id]) return;
      try {
        factory(Object.freeze({
          id: id,
          context: app,
          report(error) { record(id, error); if (committed) write(); }
        }));
      } catch (error) { record(id, error); }
    },
    commit() {
      Object.keys(extensions).forEach(function (id) {
        if (extensions[id] && !registered[id]) record(id, 'enabled SystemUI plugin payload missing');
      });
      committed = true;
      write();
    }
  });
});
