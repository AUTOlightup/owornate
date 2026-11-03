// Settings-process bootstrap commit: every payload above has registered once.
Java.perform(function () {
  Java.scheduleOnMainThread(function () {
    try {
      if (!globalThis.__watchWorkshopSettings) throw new Error('settings coordinator missing');
      globalThis.__watchWorkshopSettings.commit();
    } catch (error) {
      try { Java.use('android.util.Log').e('WatchWorkshopSettings', String(error)); } catch (_) {}
    }
  });
});
