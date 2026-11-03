// SystemUI-process bootstrap commit: every payload above has registered once.
Java.perform(function () {
  try {
    Java.scheduleOnMainThread(function () {
      if (!globalThis.__watchWorkshopSystemUI) throw new Error('SystemUI coordinator missing');
      globalThis.__watchWorkshopSystemUI.commit();
    });
  } catch (error) {
    try { Java.use('android.util.Log').e('WatchWorkshopSystemUI', String(error)); } catch (_) {}
  }
});
