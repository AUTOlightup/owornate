// A.92 SystemUI: observe WatchHide and charger events in an AMS application.
// Clear OEM history/MCU cards on hide; coalesce routine screen recovery work.
// Unhide recovery is handled by the wearqq-powerguard protected root bridge:
// this hook only writes an 'unhide' request into a fixed command file and never
// performs the direct setPackageStoppedState/broadcast restore itself.
Java.perform(function () {
  const Collector = Java.use('com.heytap.wearable.systemui.notification.service.NotificationCollectorService');
  const Manager = Java.use('b.e.a.p.h.o.d');
  const Record = Java.use('b.e.a.p.h.t.b');
  const ArrayList = Java.use('java.util.ArrayList');
  const Thread = Java.use('android.app.ActivityThread');
  const Settings = Java.use('android.provider.Settings$System');
  const ActivityManager = Java.use('android.app.ActivityManager');
  const IActivityManager = Java.use('android.app.IActivityManager');
  const Intent = Java.use('android.content.Intent');
  const Component = Java.use('android.content.ComponentName');
  const IntentFilter = Java.use('android.content.IntentFilter');
  const Handler = Java.use('android.os.Handler');
  const Looper = Java.use('android.os.Looper');
  const Clock = Java.use('android.os.SystemClock');
  const Log = Java.use('android.util.Log');
  const FileInputStream = Java.use('java.io.FileInputStream');
  const FileOutputStream = Java.use('java.io.FileOutputStream');
  const JavaString = Java.use('java.lang.String');
  const Process = Java.use('android.os.Process');
  const HIDE_KEY = 'owornate_hide_public.dev.owornate.hide';
  const HIDE_PUBLISHER = 'dev.owornate.hide', QQ = 'com.tencent.qqlite';
  const ARM_PACKAGE = 'dev.codex.watchhide.bootstrap';
  const UI_CMD_DIR = '/data/local/tmp/wearqq-blue-ui';
  const UI_CMD_FILE = UI_CMD_DIR + '/command';
  const GUARD_STATUS_FILE = '/data/local/tmp/wearqq-blue-ui/status';
  const getInt = Settings.getInt.overload('android.content.ContentResolver', 'java.lang.String', 'int');
  const getString = Settings.getString.overload('android.content.ContentResolver', 'java.lang.String');
  const post = Collector.onNotificationPosted.overload('android.service.notification.StatusBarNotification');
  let context, observer, receiver;
  const ROUTINE_SYNC_MS = 60000;
  let lastHidden = null, lastPowered = null, lastSleepMode = null, generation = 0;
  let hidePublic = 'unknown', providerHidden = false;
  let lastArmAt = null;
  let syncPending = false;
  let lastResult = 'initializing';
  function log(value) { try { Log.i('WatchHideQQ', String(value)); } catch (_) {} }
  // JSON.parse silently keeps the last duplicate key. Check the wire syntax first,
  // using the same rules as the Java consumers (including the literal version 1).
  function validPublicWire(text) {
    let at = 0, version;
    function fail() { throw new Error('invalid public-state JSON'); }
    function whitespace() { while (at < text.length && /[ \t\r\n]/.test(text[at])) at++; }
    function take(c) { if (text[at] === c) { at++; return true; } return false; }
    function require(c) { if (!take(c)) fail(); }
    function string() {
      const start = at; require('"');
      while (at < text.length) {
        let c = text[at++];
        if (c === '"') return JSON.parse(text.slice(start, at));
        if (c.charCodeAt(0) < 0x20) fail();
        if (c === '\\') {
          if (at === text.length) fail();
          c = text[at++];
          if (c === 'u') {
            if (!/^[0-9a-fA-F]{4}$/.test(text.slice(at, at + 4))) fail();
            at += 4;
          } else if ('"\\/bfnrt'.indexOf(c) < 0) fail();
        }
      }
      fail();
    }
    function object(depth) {
      if (depth > 64) fail();
      require('{'); whitespace();
      const names = Object.create(null);
      if (take('}')) return;
      do {
        whitespace(); const name = string(); whitespace(); require(':'); whitespace();
        if (names[name]) fail(); names[name] = true;
        const start = at; value(depth + 1);
        if (depth === 0 && name === 'version') version = text.slice(start, at);
        whitespace(); if (take('}')) return; require(',');
      } while (true);
    }
    function array(depth) {
      if (depth > 64) fail();
      require('['); whitespace(); if (take(']')) return;
      do { whitespace(); value(depth + 1); whitespace(); if (take(']')) return; require(','); }
      while (true);
    }
    function value(depth) {
      const c = text[at];
      if (c === '{') { object(depth); return; }
      if (c === '[') { array(depth); return; }
      if (c === '"') { string(); return; }
      const token = /^(?:true|false|null|-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?)/.exec(text.slice(at));
      if (!token) fail(); at += token[0].length;
    }
    try {
      whitespace(); object(0); whitespace();
      return at === text.length && version === '1';
    } catch (_) { return false; }
  }
  function parsePublicHide(raw) {
    if (raw === null || raw === undefined) return 'unknown';
    const text = String(raw);
    if (!validPublicWire(text)) return 'unknown';
    try {
      const value = JSON.parse(text);
      if (!value || typeof value !== 'object' || Array.isArray(value)) return 'unknown';
      if (value.version !== 1 || value.publisher !== HIDE_PUBLISHER) return 'unknown';
      if (value.state === 'hidden' || value.state === 'shown' || value.state === 'unavailable') return value.state;
    } catch (_) {}
    return 'unknown';
  }
  function guardHold() {
    let input = null;
    try {
      input = FileInputStream.$new(GUARD_STATUS_FILE);
      const bytes = Java.array('byte', new Array(2048).fill(0));
      const count = input.read(bytes);
      if (count <= 0) return null;
      const text = String(JavaString.$new(bytes, 0, count, 'UTF-8'));
      const match = text.match(/(?:^|\n)hideHold=(true|false)(?:\n|$)/);
      return match ? match[1] === 'true' : null;
    } catch (_) { return null; }
    finally { if (input !== null) { try { input.close(); } catch (_) {} } }
  }
  function refreshProviderHold() {
    let next = 'unknown';
    try { next = parsePublicHide(getString.call(Settings, context.getContentResolver(), HIDE_KEY)); }
    catch (e) { log('public hide read unknown: ' + e); }
    hidePublic = next;
    if (next === 'hidden') providerHidden = true;
    else if (next === 'shown' || next === 'unavailable') providerHidden = false;
    else {
      const persisted = guardHold();
      if (persisted === true) providerHidden = true;
    }
    return next;
  }
  function hidden() { refreshProviderHold(); return providerHidden; }
  function sleepMode() { return getInt.call(Settings, context.getContentResolver(), 'disturb_mode', 0) === 1; }
  function powered() {
    const b = context.registerReceiver(null, IntentFilter.$new('android.intent.action.BATTERY_CHANGED'));
    if (!b || !b.hasExtra('plugged')) throw new Error('battery state unavailable');
    return b.getIntExtra('plugged', -1) !== 0;
  }
  function stopQQ(reason) {
    Java.cast(ActivityManager.getService(), IActivityManager).forceStopPackage(QQ, 0);
    log('QQ stopped reason=' + reason);
  }
  function restoreQQ() {
    if (hidePublic === 'unknown' || hidden() || powered()) return false;
    // The root daemon (wearqq-powerguard) evaluates hide/charge/sleep/off-wrist
    // constraints and preserves manual pause. SystemUI only drops the
    // request here; on any failure the restore is logged and dropped, never
    // retried through a direct setPackageStoppedState or broadcast.
    const text = 'unhide ' + Number(Clock.elapsedRealtime()) + '-' + Process.myPid() + '\n';
    let out = null;
    try {
      out = FileOutputStream.$new(UI_CMD_FILE, false);
      out.write(JavaString.$new(text).getBytes('UTF-8'));
      out.flush();
      log('QQ restore command written file=' + UI_CMD_FILE);
      return true;
    } catch (e) {
      log('QQ restore command FAILED file=' + UI_CMD_FILE + ' error=' + e);
      return false;
    } finally {
      if (out !== null) { try { out.close(); } catch (_) {} }
    }
  }
  function syncGuard() {
    try {
      const i = Intent.$new('dev.codex.watchhide.bootstrap.action.ARM');
      i.setComponent(Component.$new(ARM_PACKAGE, ARM_PACKAGE + '.ArmReceiver'));
      i.addFlags(0x20); context.sendBroadcast(i);
      lastArmAt = Number(Clock.elapsedRealtime());
      syncPending = false;
    } catch (e) { syncPending = true; throw e; }
  }
  function clearQQNotifications() {
    const m = Manager.y(), source = m.f(), records = ArrayList.$new();
    for (let i = 0; i < source.size(); i++) {
      const record = source.get(i);
      if (String(record.f()) === QQ) records.add(record);
    }
    const hideCard = m.d.overload('b.e.a.p.h.t.b', 'boolean');
    for (let i = 0; i < records.size(); i++) hideCard.call(m, Java.cast(records.get(i), Record), false);
    if (records.size() > 0) m.a.overload('java.util.List').call(m, records);

    let activeQQ = 0;
    const collector = Collector.a();
    if (collector) {
      const active = collector.getActiveNotifications();
      const cancelOne = Collector.cancelNotification.overload('java.lang.String');
      if (active) for (let i = 0; i < active.length; i++) {
        const sbn = active[i];
        if (sbn && String(sbn.getPackageName()) === QQ) {
          cancelOne.call(collector, String(sbn.getKey())); activeQQ++;
        }
      }
    }
    log('clear QQ oemRecords=' + records.size() + ' active=' + activeQQ);
  }
  function changed(reason) {
    const ticket = ++generation;
    setImmediate(function () { Java.perform(function () {
      if (ticket !== generation) return;
      try {
        const h = hidden(), p = powered(), s = sleepMode();
        const entered = h && lastHidden !== true, left = !h && lastHidden === true;
        const constraintChanged = h !== lastHidden || p !== lastPowered || s !== lastSleepMode;
        if (!constraintChanged) {
          // Resident hooks still enforce the mandatory QQ gate immediately.
          // Keep screen recovery for a missing guard, but avoid a full local
          // ADB/shell/settings chain for every ordinary screen transition.
          if (reason === 'screen' || reason === 'qq-posted') {
            if (h || p) stopQQ(h ? 'watchhide' : 'power-connected');
            if (reason === 'screen' && (syncPending || lastArmAt === null || Number(Clock.elapsedRealtime()) - lastArmAt >= ROUTINE_SYNC_MS)) syncGuard();
          }
          return;
        }
        if (h || p) stopQQ(h ? 'watchhide' : 'power-connected');
        if (entered) {
          clearQQNotifications();
          // OEM deleteIntent may launch its source application.
          if (hidden()) stopQQ('watchhide-after-clear');
        }
        if (left && !p) restoreQQ();
        lastHidden = h; lastPowered = p; lastSleepMode = s;
        syncGuard();
        lastResult = 'hidePublic=' + hidePublic + ' hidden=' + h + ' powered=' + p + ' sleepMode=' + s + ' reason=' + reason;
        log('sync ' + lastResult);
      } catch (e) { lastResult = 'error=' + String(e); log(lastResult); }
    }); });
  }
  post.implementation = function (sbn) {
    if (sbn && String(sbn.getPackageName()) === QQ) {
      try {
        if (hidden() || powered()) {
          log('suppressed QQ notification id=' + sbn.getId()); changed('qq-posted'); return;
        }
      } catch (e) { log('notification state read failed: ' + e); }
    }
    return post.call(this, sbn);
  };
  const app = Thread.currentApplication();
  if (!app) throw new Error('SystemUI application unavailable');
  context = Java.retain(app.getApplicationContext());
  const ModeObserver = Java.registerClass({
    name: 'dev.codex.watchhide.ModeObserverV3',
    superClass: Java.use('android.database.ContentObserver'),
    methods: {
      $init: [{ returnType: 'void', argumentTypes: ['android.os.Handler'],
        implementation: function (h) { this.$super.$init(h); } }],
      onChange: [{ returnType: 'void', argumentTypes: ['boolean'],
        implementation: function () { changed('settings'); } },
        { returnType: 'void', argumentTypes: ['boolean', 'android.net.Uri'],
          implementation: function () { changed('settings'); } }]
    }
  });
  const PowerReceiver = Java.registerClass({
    name: 'dev.codex.watchhide.PowerReceiverV3',
    superClass: Java.use('android.content.BroadcastReceiver'),
    methods: {
      onReceive: [{ returnType: 'void',
        argumentTypes: ['android.content.Context', 'android.content.Intent'],
        implementation: function (_, i) {
          const a = String(i.getAction());
          changed(a === 'android.intent.action.SCREEN_ON' || a === 'android.intent.action.SCREEN_OFF' ? 'screen' : 'power');
        } }]
    }
  });
  observer = Java.retain(ModeObserver.$new(Handler.$new(Looper.getMainLooper())));
  context.getContentResolver().registerContentObserver(Settings.getUriFor(HIDE_KEY), false, observer);
  context.getContentResolver().registerContentObserver(Settings.getUriFor('disturb_mode'), false, observer);
  receiver = Java.retain(PowerReceiver.$new());
  const filter = IntentFilter.$new('android.intent.action.BATTERY_CHANGED');
  filter.addAction('android.intent.action.ACTION_POWER_CONNECTED');
  filter.addAction('android.intent.action.ACTION_POWER_DISCONNECTED');
  filter.addAction('android.intent.action.SCREEN_ON');
  filter.addAction('android.intent.action.SCREEN_OFF');
  context.registerReceiver(receiver, filter);
  changed('startup');
  log('v4 ready: public hide/sleep observers, charger gate, QQ-only cleanup');
  rpc.exports = { status: function () {
    return { version: 4, hidePublic: hidePublic, hideHold: providerHidden, hidden: lastHidden, powered: lastPowered, sleepMode: lastSleepMode, lastArmAt: lastArmAt, syncPending: syncPending,
      observer: !!observer, receiver: !!receiver, result: lastResult };
  } };
});
