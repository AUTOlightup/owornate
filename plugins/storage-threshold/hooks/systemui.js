// app-v1 SystemUI factory. Overrides HeySystemUI's 500->0 MiB stepped storage threshold
// and optionally suppresses its low-storage popup on OW20W1_11_A.92.
const POLICY_KEY = 'owornate_storage_threshold_policy';
const MAX_BYTES_KEY = 'sys_storage_threshold_max_bytes';
const RECEIPT = '/data/user_de/0/com.heytap.wearable.systemui/files/owornate-storage-threshold.json';
const TAG = 'OWStorageThreshold';
const MIB = 1048576;

const SettingsSystem = Java.use('android.provider.Settings$System');
const SettingsGlobal = Java.use('android.provider.Settings$Global');
const Log = Java.use('android.util.Log');
const Process = Java.use('android.os.Process');
const File = Java.use('java.io.File');
const FileOutputStream = Java.use('java.io.FileOutputStream');
const JavaString = Java.use('java.lang.String');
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
  ow2: { thresholdClass: 'b.e.a.p.k.j.b', serviceClass: 'b.e.a.p.k.h', showMethod: 'h' },
  ow3p: { thresholdClass: 'c.f.b.e.i.b.c', serviceClass: 'c.f.b.e.i.m', showMethod: 'i' }
};
const PROFILE = detectProfile();
const SPEC = SPECS[PROFILE] || SPECS.ow2;
if (typeof plugin.expose === 'function') {
  plugin.expose({ SPECS: SPECS, detectProfile: detectProfile });
}
const B = Java.use(SPEC.thresholdClass);
const origInitial = B.b.overload();
const origGetUsable = B.b.overload('android.content.Context');
const origFindNext = B.a.overload('android.content.Context');

const StorageService = Java.use(SPEC.serviceClass);
const origShowIfNeeded = StorageService[SPEC.showMethod].overload();

let state = { enabled: false, thresholdMb: 20, suppressPopup: false };

function toLongNumber(raw) {
  return (raw && typeof raw.toNumber === 'function') ? raw.toNumber() : Number(raw);
}

function readPolicy() {
  try {
    const raw = SettingsSystem.getString.overload('android.content.ContentResolver', 'java.lang.String')
      .call(SettingsSystem, resolver, POLICY_KEY);
    if (raw === null) return { enabled: false, thresholdMb: 20, suppressPopup: false };
    const obj = JSON.parse(String(raw));
    if (!obj || typeof obj !== 'object' || Array.isArray(obj)) {
      return { enabled: false, thresholdMb: 20, suppressPopup: false };
    }
    if (obj.version !== 1 || typeof obj.enabled !== 'boolean' ||
        !Number.isInteger(obj.thresholdMb) || obj.thresholdMb < 0 || obj.thresholdMb > 500 ||
        typeof obj.suppressPopup !== 'boolean') {
      return { enabled: false, thresholdMb: 20, suppressPopup: false };
    }
    return { enabled: obj.enabled, thresholdMb: obj.thresholdMb, suppressPopup: obj.suppressPopup };
  } catch (_) {
    return { enabled: false, thresholdMb: 20, suppressPopup: false };
  }
}

function writeReceipt(appliedMaxBytes, errText) {
  let pid = 0;
  try { pid = Number(Process.myPid()); } catch (_) {}
  try {
    const file = File.$new(RECEIPT);
    const parent = file.getParentFile();
    if (parent) parent.mkdirs();
    const out = FileOutputStream.$new(file);
    try {
      const payload = JSON.stringify({
        version: 1,
        pid: pid,
        enabled: state.enabled,
        thresholdMb: state.thresholdMb,
        thresholdBytes: state.thresholdMb * MIB,
        suppressPopup: state.suppressPopup,
        appliedMaxBytes: appliedMaxBytes,
        error: errText || ''
      });
      out.write(JavaString.$new(payload).getBytes('UTF-8'));
    } finally {
      out.close();
    }
  } catch (error) {
    try { Log.e(TAG, String(error)); } catch (_) {}
  }
}

function computeTargetMaxBytes(policy, ctx, fallbackTarget) {
  if (!policy.enabled) return null;
  if (policy.thresholdMb <= 0) return 0;
  const target = policy.thresholdMb * MIB;
  const usable = toLongNumber(origGetUsable.call(B, ctx));
  if (isNaN(usable) || usable === -1) return fallbackTarget;
  return usable > target ? target : 0;
}

function syncPolicy() {
  let appliedMaxBytes = null;
  let errText = '';
  try {
    state = readPolicy();
    if (state.enabled) {
      appliedMaxBytes = computeTargetMaxBytes(state, plugin.context, state.thresholdMb * MIB);
      SettingsGlobal.putLong.overload('android.content.ContentResolver', 'java.lang.String', 'long')
        .call(SettingsGlobal, resolver, MAX_BYTES_KEY, appliedMaxBytes);
    }
  } catch (error) {
    errText = error && error.message ? String(error.message) : String(error);
    try { plugin.report(error); } catch (_) {}
  }
  writeReceipt(appliedMaxBytes, errText);
}

B.b.overload().implementation = function () {
  if (state.enabled) {
    return state.thresholdMb * MIB;
  }
  return origInitial.call(B);
};

B.a.overload('android.content.Context').implementation = function (ctx) {
  if (!state.enabled) {
    return origFindNext.call(B, ctx);
  }
  return computeTargetMaxBytes(state, ctx, -1);
};

StorageService[SPEC.showMethod].overload().implementation = function () {
  if (state.enabled && state.suppressPopup) {
    try { Log.i(TAG, 'suppressed low-storage popup'); } catch (_) {}
    return;
  }
  return origShowIfNeeded.call(this);
};

const PolicyObserver = Java.registerClass({
  name: 'dev.owornate.storage_threshold.PolicyObserver',
  superClass: Java.use('android.database.ContentObserver'),
  methods: {
    $init: {
      returnType: 'void',
      argumentTypes: ['android.os.Handler'],
      implementation: function (handler) { this.$super.$init(handler); }
    },
    onChange: {
      returnType: 'void',
      argumentTypes: ['boolean'],
      implementation: function () {
        try { syncPolicy(); } catch (error) { plugin.report(error); }
      }
    }
  }
});

const observer = Java.retain(
  PolicyObserver.$new(Java.use('android.os.Handler').$new(Java.use('android.os.Looper').getMainLooper()))
);
resolver.registerContentObserver.overload('android.net.Uri', 'boolean', 'android.database.ContentObserver')
  .call(resolver, SettingsSystem.getUriFor(POLICY_KEY), false, observer);

syncPolicy();
