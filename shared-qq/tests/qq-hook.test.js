"use strict";
const fs = require("fs");
const vm = require("vm");
const path = require("path");

let passed = 0;
let failed = 0;
function check(value, name) {
  if (value) { passed++; console.log("PASS " + name); }
  else { failed++; console.log("FAIL " + name); }
}
function method(fn) { fn.overload = function () { return fn; }; return fn; }
class FakeList {
  constructor(items) { this.items = items ? items.slice() : []; }
  size() { return this.items.length; }
  get(i) { return this.items[i]; }
  add(v) { this.items.push(v); }
  addAll(v) { for (let i = 0; i < v.size(); i++) this.items.push(v.get(i)); }
}
function settle() { return new Promise(resolve => setImmediate(() => setImmediate(resolve))); }

function createHarness(options) {
  const o = options || {};
  const h = {
    policy: o.policy === undefined ? "bad" : o.policy,
    powered: !!o.powered,
    disturb: !!o.disturb,
    guardStatus: o.guardStatus || null,
    history: o.history ? o.history.slice() : [],
    active: o.active ? o.active.slice() : [],
    stopped: [], removedCards: [], canceledLists: [], canceledKeys: [], commands: [], posts: [], logs: [],
    observer: null, postHandler: null, rpc: null, error: null
  };
  const Settings = {};
  Settings.getString = method(() => h.policy);
  Settings.getInt = method(() => h.disturb ? 1 : 0);
  Settings.getUriFor = key => "content://settings/system/" + key;
  const service = { forceStopPackage: pkg => h.stopped.push(pkg) };
  const collector = {
    getActiveNotifications: () => h.active.slice(),
    cancelNotification: key => h.canceledKeys.push(key)
  };
  const manager = {};
  manager.f = () => new FakeList(h.history);
  manager.d = method(record => { h.removedCards.push(record); });
  manager.a = method(list => {
    const values = []; for (let i = 0; i < list.size(); i++) values.push(list.get(i)); h.canceledLists.push(values);
  });
  const Collector = {};
  Collector.onNotificationPosted = method(function (sbn) { h.posts.push(sbn.packageName); return "delivered"; });
  Collector.a = () => collector;
  Collector.cancelNotification = method(key => collector.cancelNotification(key));
  const Manager = {};
  Manager.y = () => manager;
  const Record = function () {};
  const ArrayList = function () {};
  ArrayList.$new = () => new FakeList();
  const resolver = {
    registerContentObserver: (_uri, _notify, observer) => { h.observer = observer; }
  };
  const context = {
    getContentResolver: () => resolver,
    getApplicationContext: () => context,
    registerReceiver: (receiver, filter) => receiver ? null : {
      hasExtra: () => true, getIntExtra: () => h.powered ? 1 : 0
    },
    sendBroadcast: () => {}
  };
  const Thread = { currentApplication: () => context };
  const ActivityManager = { getService: () => service };
  const Intent = function () {};
  Intent.$new = () => ({ setComponent() {}, addFlags() {} });
  const Component = function () {};
  Component.$new = () => ({});
  const IntentFilter = function () {};
  IntentFilter.$new = () => ({ addAction() {} });
  const Handler = function () {};
  Handler.$new = () => ({});
  const FileInputStream = function () {};
  FileInputStream.$new = () => ({
    read(bytes) {
      if (h.guardStatus === null) throw new Error("missing");
      const data = Buffer.from(h.guardStatus, "utf8");
      for (let i = 0; i < Math.min(data.length, bytes.length); i++) bytes[i] = data[i];
      return Math.min(data.length, bytes.length);
    },
    close() {}
  });
  const FileOutputStream = function () {};
  FileOutputStream.$new = () => ({
    write(value) { h.commands.push(String(value)); },
    flush() {}, close() {}
  });
  const JavaString = function () {};
  JavaString.$new = (...args) => args.length === 1
    ? { getBytes: () => Buffer.from(String(args[0]), "utf8") }
    : Buffer.from(args[0].slice(args[1], args[1] + args[2])).toString(args[3]);
  const Java = {
    use(name) {
      const map = {
        "com.heytap.wearable.systemui.notification.service.NotificationCollectorService": Collector,
        "b.e.a.p.h.o.d": Manager, "b.e.a.p.h.t.b": Record, "java.util.ArrayList": ArrayList,
        "android.app.ActivityThread": Thread, "android.provider.Settings$System": Settings,
        "android.app.ActivityManager": ActivityManager, "android.app.IActivityManager": {},
        "android.content.Intent": Intent, "android.content.ComponentName": Component,
        "android.content.IntentFilter": IntentFilter, "android.os.Handler": Handler,
        "android.os.Looper": { getMainLooper: () => ({}) }, "android.os.SystemClock": { elapsedRealtime: () => 123456 },
        "android.util.Log": { i: (_tag, value) => h.logs.push(String(value)) },
        "java.io.FileInputStream": FileInputStream, "java.io.FileOutputStream": FileOutputStream,
        "java.lang.String": JavaString, "android.os.Process": { myPid: () => 4242 },
        "android.content.BroadcastReceiver": function () {}, "android.database.ContentObserver": function () {}
      };
      if (!map[name]) throw new Error("unexpected Java.use " + name);
      return map[name];
    },
    perform(fn) { fn(); }, retain(v) { return v; }, cast(value, _type) { return value; },
    array(_type, value) { return value; },
    registerClass(spec) {
      function Registered() {}
      Registered.$new = () => {
        const instance = {};
        for (const key of Object.keys(spec.methods || {})) {
          const overloads = spec.methods[key];
          instance[key] = function (...args) {
            const selected = overloads.find(item => item.argumentTypes.length === args.length) || overloads[0];
            return selected.implementation.apply(instance, args);
          };
        }
        return instance;
      };
      return Registered;
    }
  };
  const sandbox = { Java, rpc: { exports: {} }, JSON, String, Array, Error, Promise, setImmediate, setTimeout, clearTimeout };
  vm.createContext(sandbox);
  h.postHandler = Collector.onNotificationPosted;
  const source = fs.readFileSync(path.join(__dirname, "..", "systemui", "qq-hook.js"), "utf8");
  try { vm.runInContext(source, sandbox, { filename: "qq-hook.js" }); }
  catch (e) { h.error = e; }
  h.rpc = sandbox.rpc;
  h.setPolicy = raw => { h.policy = raw; if (h.observer) h.observer.onChange(true); return settle(); };
  h.notify = sbn => h.postHandler.implementation.call({}, sbn);
  return h;
}

function qqRecord(key) { return { f: () => "com.tencent.qqlite", d: () => key }; }
function otherRecord(pkg, key) { return { f: () => pkg, d: () => key }; }
function sbn(pkg, key) { return { packageName: pkg, getPackageName: () => pkg, getKey: () => key, getId: () => 1 }; }
const valid = state => JSON.stringify({ version: 1, publisher: "dev.owornate.hide", state });

async function main() {
  const malformed = createHarness({ policy: "malformed" }); await settle();
  check(!malformed.error, "malformed fixture loads");
  check(malformed.stopped.length === 0, "initial malformed adds no force-stop");
  check(malformed.canceledLists.length === 0 && malformed.canceledKeys.length === 0, "initial malformed clears no notifications");
  check(malformed.commands.length === 0, "initial malformed writes no recovery command");

  const restored = createHarness({
    policy: "malformed", guardStatus: "hidePublic=unknown\nhideHold=true\n", history: [qqRecord("qq-restored")]
  }); await settle();
  check(restored.rpc.exports.status().hideHold === true, "restart unknown restores persisted hidden hold");
  check(restored.removedCards.length === 1, "restored hidden hold clears its QQ history at startup");
  check(restored.stopped.length >= 1, "restored hidden hold reconciles QQ process at startup");

  const hidden = createHarness({
    policy: valid("hidden"),
    guardStatus: "hidePublic=hidden\nhideHold=true\n",
    history: [otherRecord("com.example.mail", "mail"), qqRecord("qq-1"), qqRecord("qq-2")],
    active: [sbn("com.tencent.qqlite", "qq-a"), sbn("com.example.mail", "mail-a"), sbn("com.tencent.qqlite", "qq-b")]
  }); await settle();
  check(hidden.removedCards.length === 2, "hidden startup hides only two QQ OEM cards");
  check(hidden.canceledLists.length === 1 && hidden.canceledLists[0].length === 2, "hidden startup cancels one two-record QQ batch");
  check(hidden.canceledKeys.length === 2 && hidden.canceledKeys[0] === "qq-a" && hidden.canceledKeys[1] === "qq-b", "active cleanup uses QQ package and key");
  check(hidden.stopped.length >= 1 && hidden.stopped.every(v => v === "com.tencent.qqlite"), "hidden startup reconciles QQ process");
  const beforeRepeat = hidden.removedCards.length;
  await hidden.setPolicy(valid("hidden"));
  check(hidden.removedCards.length === beforeRepeat, "repeated hidden does not clear again");

  const transient = createHarness({ policy: valid("hidden"), history: [qqRecord("qq-1")] }); await settle();
  const beforeTransient = transient.removedCards.length;
  await transient.setPolicy("{\"version\":1,\"publisher\":\"dev.owornate.hide\"}");
  check(transient.rpc.exports.status().hideHold === true, "malformed after hidden retains provider hold");
  check(transient.rpc.exports.status().hidePublic === "unknown", "malformed is reported unknown");
  check(transient.removedCards.length === beforeTransient, "transient unknown does not re-run cleanup");
  check(transient.commands.length === 0, "transient unknown does not request recovery");

  const wire = createHarness({ policy: valid("hidden") }); await settle();
  const prefix = '{"version":1,"publisher":"dev.owornate.hide",';
  const invalidWire = [
    prefix + '"state":"hidden","state":"shown"}',
    prefix + '"state":"hidden","sta\\u0074e":"shown"}',
    prefix + '"state":"shown","extra":{"x":1,"x":2}}',
    "{version:1,publisher:'dev.owornate.hide',state:'shown'}",
    '{"version":0x1,"publisher":"dev.owornate.hide","state":"shown"}',
    '{"version":01,"publisher":"dev.owornate.hide","state":"shown"}',
    '{"version":1e0,"publisher":"dev.owornate.hide","state":"shown"}',
    '{"version":1.0,"publisher":"dev.owornate.hide","state":"shown"}',
    '{"version"=1;"publisher"="dev.owornate.hide";"state"="shown"}',
    prefix + '/*comment*/"state":"shown"}',
    prefix + '"state":"shown",}',
    prefix + '"state":"shown","extra":[1,]}',
    prefix + '"state":"shown","extra":[,1]}',
    prefix + '"state":"shown","extra":"bad\\x20escape"}',
    prefix + '"state":"shown","extra":NaN}',
    '\u0000' + prefix + '"state":"shown"}',
    '\u000b' + prefix + '"state":"shown"}',
    '\u00a0' + prefix + '"state":"shown"}'
  ];
  for (let i = 0; i < invalidWire.length; i++) {
    await wire.setPolicy(invalidWire[i]);
    const status = wire.rpc.exports.status();
    check(status.hidePublic === 'unknown' && status.hideHold === true && wire.commands.length === 0,
      'strict wire rejection ' + i + ' retains hold without recovery');
  }
  await wire.setPolicy('{"vers\\u0069on":1,"publisher":"dev.owornate.hide","state":"shown",' +
    '"extra":{"items":[null,true,false,-1.2e+3,"ok"]}}');
  check(wire.rpc.exports.status().hidePublic === 'shown' && !wire.rpc.exports.status().hideHold,
    'escaped unique key and nested unknown values remain compatible');

  for (const state of ["shown", "unavailable"]) {
    const release = createHarness({ policy: valid("hidden"), history: [qqRecord("qq-1")] }); await settle();
    await release.setPolicy(valid(state));
    check(release.rpc.exports.status().hideHold === false, state + " releases provider hold");
    check(release.commands.some(v => v.startsWith("unhide ")), state + " requests protected QQ recovery when safe");
  }

  const powered = createHarness({ policy: valid("hidden"), powered: true, history: [qqRecord("qq-1")] }); await settle();
  await powered.setPolicy(valid("shown"));
  check(powered.commands.length === 0, "charging still blocks recovery after shown");

  const postHidden = createHarness({ policy: valid("hidden") }); await settle();
  check(postHidden.notify(sbn("com.tencent.qqlite", "qq-live")) === undefined, "hidden drops QQ post");
  check(postHidden.notify(sbn("com.example.mail", "mail-live")) === "delivered", "hidden delivers non-QQ post");
  const postShown = createHarness({ policy: valid("shown") }); await settle();
  check(postShown.notify(sbn("com.tencent.qqlite", "qq-live")) === "delivered", "shown delivers QQ post");

  console.log("\npassed=" + passed + " failed=" + failed);
  if (failed) process.exit(1);
}
main().catch(e => { console.error(e); process.exit(1); });
