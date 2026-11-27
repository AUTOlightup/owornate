import android.app.*;
import android.content.*;
import android.content.pm.ApplicationInfo;
import android.os.*;
import android.system.Os;
import android.util.Log;
import dev.owornate.shared.PublicHideState;
import java.io.*;
import java.lang.reflect.*;
import java.nio.channels.*;
import java.util.*;

/** A.92 root event observer. No polling, sensor activation, or permanent wakelock. */
public final class PowerGuard {
    static final String BASE = "/data/local/tmp/wearqq-powerguard";
    static final String UI = "/data/local/tmp/wearqq-blue-ui";
    static final String PKG = "com.tencent.qqlite";
    static final String TAG = "WearQQPowerGuard";
    static final String HIDE_STATE_FILE = "hide-public-state";

    final GuardPolicy policy = new GuardPolicy();
    final SleepState sleepState = new SleepState();
    PublicHideState.State hidePublic = PublicHideState.State.UNKNOWN;
    int initialSleepQuery = -1;
    Context ctx;
    Handler h;
    AlarmManager alarms;
    Object mcu;
    Object wristListener;
    Object sleepListener;
    Class<?> mcuClass;
    FileObserver controlObserver;
    FileObserver uiObserver;
    FileLock lock;
    RandomAccessFile lockFile;
    String lastUiCommand = "";
    boolean uiStatusPending;
    boolean enabled;
    boolean paused;
    String lastState = "";
    int generation;
    final AlarmManager.OnAlarmListener offAlarm = () -> evaluate("off-deadline", false);

    static long now() {
        return SystemClock.elapsedRealtime();
    }

    static synchronized void log(String s) {
        Log.i(TAG, s);
        String line = System.currentTimeMillis() + " " + s;
        System.out.println(line);
        try {
            File f = new File(BASE, "events.log");
            if (f.length() > 262144) f.renameTo(new File(BASE, "events.previous.log"));
            try (FileOutputStream o = new FileOutputStream(f, true)) {
                o.write((line + "\n").getBytes("UTF-8"));
            }
        } catch (Exception ignored) {}
    }

    static void write(String name, String s) throws IOException {
        File temp = new File(BASE, name + ".tmp");
        try (FileOutputStream o = new FileOutputStream(temp)) {
            o.write(s.getBytes("UTF-8"));
        }
        if (!temp.renameTo(new File(BASE, name))) throw new IOException("rename " + name);
    }

    static boolean exists(String n) {
        return new File(BASE, n).isFile();
    }

    static PublicHideState.State storedState(String value) {
        if ("hidden".equals(value)) return PublicHideState.State.HIDDEN;
        if ("shown".equals(value)) return PublicHideState.State.SHOWN;
        if ("unavailable".equals(value)) return PublicHideState.State.UNAVAILABLE;
        return PublicHideState.State.UNKNOWN;
    }

    void restorePersistedHideHold() {
        try (BufferedReader r = new BufferedReader(new FileReader(new File(BASE, HIDE_STATE_FILE)))) {
            PublicHideState.State saved = storedState(r.readLine());
            if (saved != PublicHideState.State.UNKNOWN) {
                policy.applyHideState(saved);
                log("HIDE-HOLD-RESTORED state=" + saved.name().toLowerCase(Locale.US));
            }
        } catch (Exception ignored) {}
    }

    void persistHideState(PublicHideState.State state) {
        if (state == PublicHideState.State.UNKNOWN) return;
        try {
            write(HIDE_STATE_FILE, state.name().toLowerCase(Locale.US) + "\n");
        } catch (Exception e) {
            log("HIDE-STATE-PERSIST-FAILED " + e);
        }
    }

    static Object call(Class<?> type, Object target, String method, Class<?>[] args,
            Object... values) throws Exception {
        Method m = type.getMethod(method, args);
        m.setAccessible(true);
        return m.invoke(target, values);
    }

    void writeStatus(String event) {
        String state = "version=5\nenabled=" + enabled
                + "\nhidePublic=" + hidePublic.name().toLowerCase(Locale.US)
                + "\nhideHold=" + policy.hidden
                + "\nhidden=" + policy.hidden
                + "\nwrist=" + policy.wrist
                + "\npowered=" + policy.powered
                + "\nsleepMode=" + policy.sleepMode
                + "\nsleeping=" + policy.sleeping
                + "\nsleepKnown=" + sleepState.known
                + "\nsleepSource=" + sleepState.source
                + "\nsleepUpdatedElapsed=" + sleepState.updatedAt
                + "\nsleepModeKnown=" + sleepState.modeKnown
                + "\nsleepQueryAtStartup=" + initialSleepQuery
                + "\nmanualPaused=" + policy.manualPaused
                + "\npausedByGuard=" + paused
                + "\nqqRunning=" + runningAny()
                + "\nreason=" + policy.reason(now())
                + "\nevent=" + event
                + "\nelapsed=" + now()
                + "\npid=" + android.os.Process.myPid() + "\n";
        try {
            write("status", state);
        } catch (Exception e) {
            log("status-error " + e);
        }
        try {
            File f = new File(UI, "status.tmp");
            try (FileOutputStream o = new FileOutputStream(f)) {
                o.write(state.getBytes("UTF-8"));
            }
            Os.chown(f.getPath(), 0, 1000);
            Os.chmod(f.getPath(), 0640);
            if (!f.renameTo(new File(UI, "status"))) throw new IOException("UI status rename");
        } catch (Exception e) {
            log("UI-STATUS-ERROR " + e);
        }
    }

    void persistManual() throws IOException {
        if (policy.manualPaused) write("manual-paused", "1\n");
        else new File(BASE, "manual-paused").delete();
    }

    boolean hardBlocked() {
        return policy.hidden || policy.powered || policy.sleepMode || policy.sleeping;
    }

    void pauseManually() {
        policy.pauseManually();
        ++generation;
        try {
            persistManual();
        } catch (Exception e) {
            log("MANUAL-PERSIST-ERROR " + e);
        }
        stopQQ("manual-pause");
        writeStatus("manual-pause");
    }

    void explicitResume(String event, boolean alreadyForeground) {
        refreshSleep();
        refreshConstraints();
        if (alreadyForeground && "user-open".equals(event)) markAwake("user-open");
        if (!policy.explicitResume()) {
            log("EXPLICIT-RESUME-BLOCKED event=" + event + " reason=" + policy.reason(now()));
            if (alreadyForeground) stopQQ(policy.reason(now()));
            writeStatus(event + "-blocked");
            return;
        }
        try {
            persistManual();
        } catch (Exception e) {
            log("MANUAL-PERSIST-ERROR " + e);
            return;
        }
        if (alreadyForeground) {
            ++generation;
            paused = false;
            new File(BASE, "paused").delete();
            log("EXPLICIT-OPEN accepted; preserve foreground Activity");
            verifyResume(generation, 1, true);
        } else {
            resumeQQ(true);
        }
        writeStatus(event);
    }

    void setStopped(boolean value) throws Exception {
        Object pm = Class.forName("android.app.AppGlobals").getMethod("getPackageManager").invoke(null);
        call(Class.forName("android.content.pm.IPackageManager"), pm, "setPackageStoppedState",
                new Class[]{String.class, boolean.class, int.class}, PKG, value, 0);
    }

    boolean stopped() throws Exception {
        return (ctx.getPackageManager().getApplicationInfo(PKG, 0).flags & ApplicationInfo.FLAG_STOPPED) != 0;
    }

    void stopQQ(String reason) {
        try {
            Object am = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null);
            call(Class.forName("android.app.IActivityManager"), am, "forceStopPackage",
                    new Class[]{String.class, int.class}, PKG, 0);
            paused = true;
            write("paused", "1\n");
            ++generation;
            log("STOP reason=" + reason + " stopped=" + stopped());
        } catch (Exception e) {
            log("STOP-FAILED " + e);
        }
    }

    boolean sendResume() throws Exception {
        refreshConstraints();
        if (hardBlocked() || policy.manualPaused) {
            log("RESUME-BLOCKED reason=" + policy.reason(now()));
            return false;
        }
        setStopped(false);
        Intent i = new Intent("com.tencent.mobileqq.broadcast.qq");
        i.setComponent(new ComponentName(PKG, "com.tencent.qqnt.watch.app.WatchQQBroadcastReceiver"));
        i.addFlags(0x20);
        ctx.sendBroadcast(i);
        return true;
    }

    boolean runningBoth() {
        List<ActivityManager.RunningAppProcessInfo> list =
                ((ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE)).getRunningAppProcesses();
        boolean main = false;
        boolean msf = false;
        if (list != null) {
            for (ActivityManager.RunningAppProcessInfo p : list) {
                main |= PKG.equals(p.processName);
                msf |= (PKG + ":MSF").equals(p.processName);
            }
        }
        return main && msf;
    }

    boolean runningAny() {
        try {
            List<ActivityManager.RunningAppProcessInfo> list =
                    ((ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE)).getRunningAppProcesses();
            if (list != null) {
                for (ActivityManager.RunningAppProcessInfo p : list) {
                    if (PKG.equals(p.processName) || (PKG + ":MSF").equals(p.processName)) return true;
                }
            }
        } catch (Exception e) {
            log("PROCESS-READ-ERROR " + e);
        }
        return false;
    }

    void resumeQQ(boolean userOverride) {
        final int token = ++generation;
        try {
            if (!sendResume()) return;
            paused = false;
            new File(BASE, "paused").delete();
            log("RESUME broadcast-sent override=" + userOverride);
        } catch (Exception e) {
            log("RESUME-FAILED " + e);
            return;
        }
        verifyResume(token, 1, userOverride);
    }

    void verifyResume(int token, int attempt, boolean userOverride) {
        h.postDelayed(() -> {
            if (token != generation) return;
            refreshConstraints();
            if (hardBlocked() || policy.manualPaused || (!userOverride && (!enabled || !policy.mayResume(now())))) {
                return;
            }
            if (runningBoth()) {
                log("RESUME-PROCESSES-OK (message delivery not verified)");
                writeStatus("resume-processes-ok");
                return;
            }
            if (attempt >= 3) {
                log("RESUME-PROCESSES-MISSING attempts=3");
                writeStatus("resume-processes-missing");
                return;
            }
            try {
                if (!sendResume()) return;
                log("RESUME-RETRY " + attempt);
            } catch (Exception e) {
                log("RESUME-RETRY-FAILED " + e);
            }
            verifyResume(token, attempt + 1, userOverride);
        }, 5000);
    }

    void evaluate(String event,boolean reassert) {
        refreshConstraints();
        String reason = policy.reason(now());
        String state = enabled + ":" + policy.hidden + ":" + policy.wrist + ":"
                + policy.powered + ":" + policy.sleepMode + ":" + policy.sleeping + ":" + reason;
        boolean changed = !state.equals(lastState);
        lastState = state;
        if (changed) log("STATE " + state + " event=" + event);
        if (enabled || policy.hidden || policy.powered || policy.manualPaused) {
            if (!reason.isEmpty()) {
                if (!paused) {
                    stopQQ(reason);
                } else if (reassert) {
                    try {
                        if (!stopped()) stopQQ(reason);
                    } catch (Exception e) {
                        log("reassert-error " + e);
                    }
                }
            } else if ((!enabled || policy.mayResume(now()))
                    && (paused || event.equals("enabled") || event.equals("startup") || event.equals("wrist"))) {
                if (paused || !runningBoth()) resumeQQ(false);
            }
        }
        else if(paused && policy.mayResume(now()))resumeQQ(false);
        if (changed || reassert) writeStatus(event);
    }

    void refreshConstraints() {
        // Query the current sticky value: A.92 may not deliver power broadcasts to
        // standalone root app_process receivers. SystemUI supplies event triggers.
        try {
            Intent b = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (b == null || !b.hasExtra("plugged")) throw new IOException("missing battery sticky intent");
            policy.powered = b.getIntExtra("plugged", -1) != 0;
        } catch (Exception e) {
            policy.powered = true;
            log("POWER-READ-FAILED " + e);
        }
        PublicHideState.State next = PublicHideState.State.UNKNOWN;
        try {
            java.lang.Process p = new ProcessBuilder("/system/bin/settings", "get", "system", PublicHideState.KEY)
                    .start();
            String v;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                v = r.readLine();
            }
            int rc = p.waitFor();
            if (rc != 0) throw new IOException("settings rc=" + rc);
            next = PublicHideState.parse(v);
        } catch (Exception e) {
            log("HIDE-PUBLIC-READ-UNKNOWN " + e);
        }
        hidePublic = next;
        policy.applyHideState(next);
        persistHideState(next);
        if (next == PublicHideState.State.UNKNOWN) log("HIDE-PUBLIC-UNKNOWN hold=" + policy.hidden);
    }

    void wristChanged(int value) {
        refreshSleep();
        int before = policy.wrist;
        boolean wasManual = policy.manualPaused;
        policy.wrist(value, now());
        if (before == 0 && policy.wrist == 1) markAwake("rewear");
        if (wasManual && !policy.manualPaused) {
            try {
                persistManual();
                log("MANUAL-PAUSE-CLEARED event=rewear");
            } catch (Exception e) {
                policy.manualPaused = true;
                log("MANUAL-PERSIST-ERROR " + e);
            }
        }
        if (before != policy.wrist) {
            alarms.cancel(offAlarm);
            if (policy.wrist == 0) {
                alarms.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, now() + GuardPolicy.OFF_DELAY,
                        "WearQQOffWrist", offAlarm, h);
            }
        }
        evaluate("wrist", false);
    }

    void markAwake(String event) {
        if (sleepState.awake(event, now())) log("SLEEP-CACHE-CLEARED event=" + event);
        policy.sleeping = sleepState.asleep;
    }

    void refreshSleep() {
        // Standalone root processes are not AMS applications: use the shell provider
        // client only on a setting event, never periodic polling.
        try {
            java.lang.Process p = new ProcessBuilder("/system/bin/settings", "get", "system", "disturb_mode")
                    .start();
            String v;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                v = r.readLine();
            }
            int rc = p.waitFor();
            if (rc != 0 || !("0".equals(v) || "1".equals(v))) {
                sleepState.modeUnknown();
                log("UNKNOWN-SLEEP-MODE value=" + v + " rc=" + rc);
                return;
            }
            policy.sleepMode = "1".equals(v);
            if (sleepState.observeMode(policy.sleepMode, now())) {
                log("SLEEP-CACHE-CLEARED event=sleep-mode-exit");
            }
            policy.sleeping = sleepState.asleep;
        } catch (Exception e) {
            sleepState.modeUnknown();
            log("sleep-mode-read-error " + e);
        }
    }

    Object proxy(Class<?> type, InvocationHandler callback) {
        return Proxy.newProxyInstance(type.getClassLoader(), new Class[]{type}, (p, m, args) -> {
            if (m.getDeclaringClass() == Object.class) {
                if (m.getName().equals("hashCode")) return System.identityHashCode(p);
                if (m.getName().equals("equals")) return p == args[0];
                return "WearQQPowerGuardCallback";
            }
            return callback.invoke(p, m, args);
        });
    }

    void registerMcu() throws Exception {
        mcuClass = Class.forName("android.app.wear.McuManager");
        call(mcuClass, null, "GlobalInit", new Class[]{Context.class, int.class}, ctx, 0);
        mcu = call(mcuClass, null, "getInstance", new Class[]{});
        Class<?> wrist = Class.forName("android.app.wear.callbacks.WristDetectionCallback");
        wristListener = proxy(wrist, (p, m, a) -> {
            int v = (Integer) a[0];
            if (m.getName().equals("onWristDetectionResultResponse")) h.post(() -> wristChanged(v));
            else log("WRIST-ENABLE " + v);
            return null;
        });
        Object ok = call(mcuClass, mcu, "registerWristDetectionCallback", new Class[]{wrist}, wristListener);
        log("WRIST-REGISTER " + ok);
        call(mcuClass, mcu, "requestWristDetectionEnableStatus", new Class[]{});
        call(mcuClass, mcu, "requestWristDetectionResult", new Class[]{});
        Class<?> listener = Class.forName("android.app.wear.DataEventListener");
        sleepListener = proxy(listener, (p, m, a) -> {
            Object event = a[0];
            byte[] data = (byte[]) event.getClass().getField("values").get(event);
            int s = (Integer) Class.forName("android.app.wear.PBGenerator")
                    .getMethod("parseSleepStatus", byte[].class).invoke(null, data);
            h.post(() -> {
                boolean accepted = sleepState.observeMcu(s, now());
                log("SLEEP-EVENT msgType=485 value=" + s + " accepted=" + accepted);
                if (accepted) {
                    policy.sleeping = sleepState.asleep;
                    evaluate("mcu-sleep", false);
                    writeStatus("mcu-sleep");
                } else {
                    log("UNKNOWN-SLEEP " + s);
                }
            });
            return null;
        });
        log("SLEEP-REGISTER " + call(mcuClass, mcu, "registerListener",
                new Class[]{listener, int.class}, sleepListener, 485));
        // getSleepState has a separate WAKE/LIGHT/DEEP query enum and can
        // return -1. Preserve it as diagnostics, not evidence of user sleep/wake.
        try {
            initialSleepQuery = (Integer) call(mcuClass, mcu, "getSleepState", new Class[]{});
            log("SLEEP-QUERY diagnostic-only=" + initialSleepQuery);
        } catch (Exception e) {
            log("SLEEP-QUERY-FAILED " + e);
        }
    }

    void control() {
        try {
            String command;
            try (BufferedReader r = new BufferedReader(new FileReader(new File(BASE, "control")))) {
                command = r.readLine();
            }
            if ("enable".equals(command)) {
                write("enabled", "1\n");
                enabled = true;
                evaluate("enabled", true);
            } else if ("disable".equals(command)) {
                new File(BASE, "enabled").delete();
                enabled = false;
                ++generation;
                alarms.cancel(offAlarm);
                if (paused) resumeQQ(true);
                writeStatus("disabled");
                h.postDelayed(() -> {
                    if (!enabled) System.exit(0);
                }, 16000);
            } else if ("status".equals(command)) {
                writeStatus("status");
            } else if ("pause".equals(command)) {
                pauseManually();
            } else if ("resume".equals(command)) {
                explicitResume("manual-resume", false);
            } else if ("context-sync".equals(command)) {
                boolean wasHidden = policy.hidden;
                boolean wasPowered = policy.powered;
                boolean wasSleepMode = policy.sleepMode;
                refreshSleep();
                refreshConstraints();
                // Accessibility and ARM can produce duplicate ensure calls. A duplicate
                // must not immediately undo the explicit unhide restoration.
                if (wasHidden == policy.hidden && wasPowered == policy.powered
                        && wasSleepMode == policy.sleepMode) {
                    writeStatus("context-sync-unchanged");
                    return;
                }
                ++generation;
                if (wasHidden && !policy.hidden) evaluate("unhide",true);
                else evaluate("context-sync", true);
                writeStatus("context-sync");
            } else if ("exit".equals(command)) {
                alarms.cancel(offAlarm);
                System.exit(0);
            }
        } catch (Exception e) {
            log("control-error " + e);
        }
    }

    void setupUiBridge() throws Exception {
        File dir = new File(UI);
        if (!dir.exists() && !dir.mkdir()) throw new IOException("UI bridge mkdir");
        if (!UI.equals(dir.getCanonicalPath())) throw new IOException("UI bridge symlink refused");
        Os.chown(UI, 0, 1000);
        Os.chmod(UI, 0750);
        File cmd = new File(dir, "command");
        if (!cmd.getCanonicalPath().equals(UI + "/command")) throw new IOException("UI command symlink refused");
        if (!cmd.exists()) cmd.createNewFile();
        Os.chown(cmd.getPath(), 0, 1000);
        Os.chmod(cmd.getPath(), 0660);
        if (exists("ui-last-command")) {
            try (BufferedReader r = new BufferedReader(new FileReader(new File(BASE, "ui-last-command")))) {
                lastUiCommand = r.readLine();
            }
        }
        uiObserver = new FileObserver(UI, FileObserver.CLOSE_WRITE) {
            @Override public void onEvent(int e, String p) {
                if ("command".equals(p)) h.post(() -> uiCommand());
            }
        };
        uiObserver.startWatching();
    }

    void uiCommand() {
        try {
            byte[] bytes = new byte[129];
            int length;
            try (FileInputStream in = new FileInputStream(new File(UI, "command"))) {
                length = in.read(bytes);
            }
            if (length <= 0 || length > 128) return;
            String line = new String(bytes, 0, length, "UTF-8").trim();
            if (line.equals(lastUiCommand)) return;
            if (!line.matches("(pause|user-open|unhide|process-sync) [0-9:-]+")) {
                log("UI-COMMAND-REJECTED");
                return;
            }
            String token = line.substring(line.indexOf(' ') + 1);
            int dash = token.indexOf('-');
            long sent = Long.parseLong(dash < 0 ? token : token.substring(0, dash));
            if (sent > now() || now() - sent > 30000) {
                log("UI-COMMAND-STALE");
                return;
            }
            write("ui-last-command", line + "\n");
            lastUiCommand = line;
            String cmd = line.substring(0, line.indexOf(' '));
            if ("pause".equals(cmd)) {
                pauseManually();
            } else if("unhide".equals(cmd))evaluate("unhide",true);
            else if ("user-open".equals(cmd)) {
                // This protected command comes from Launcher's AMS foreground callback.
                // getRunningAppProcesses.importance can lag that callback during JumpActivity.
                if (runningAny()) explicitResume("user-open",true);
                else writeStatus("user-open-no-process");
            } else if (!uiStatusPending) {
                uiStatusPending = true;
                h.postDelayed(() -> {
                    uiStatusPending = false;
                    // An Activity launch may clear STOPPED after forceStopPackage returns.
                    // Reassert only on a real QQ process/lifecycle event, never a polling loop.
                    String reason = policy.reason(now());
                    if ((enabled || policy.manualPaused || hardBlocked())
                            && !reason.isEmpty() && runningAny()) {
                        stopQQ(reason);
                    }
                    writeStatus("process-sync");
                }, 150);
            }
        } catch (Exception e) {
            log("UI-COMMAND-ERROR " + e);
        }
    }

    void start(boolean restoreOnly) throws Exception {
        lockFile = new RandomAccessFile(new File(BASE, "guard.lock"), "rw");
        lock = lockFile.getChannel().tryLock();
        if (lock == null) {
            System.out.println("already running");
            System.exit(0);
        }
        write("pid", String.valueOf(android.os.Process.myPid()));
        Looper.prepareMainLooper();
        h = new Handler(Looper.getMainLooper());
        Class<?> at = Class.forName("android.app.ActivityThread");
        Object thread = at.getMethod("systemMain").invoke(null);
        ctx = (Context) at.getMethod("getSystemContext").invoke(thread);
        Field appThread = at.getDeclaredField("mAppThread");
        appThread.setAccessible(true);
        appThread.set(thread, null);
        setupUiBridge();
        policy.manualPaused = exists("manual-paused");
        restorePersistedHideHold();
        if(restoreOnly) {
            enabled = false;
            paused = exists("paused");
            if (paused && !policy.manualPaused) resumeQQ(true);
            writeStatus("restore-only");
            h.postDelayed(() -> System.exit(0), 16000);
            Looper.loop();
            return;
        }
        alarms = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        enabled = exists("enabled");
        paused = exists("paused");
        refreshSleep();
        // A.92 ContentService refuses observers from standalone root PIDs.
        // MCU sleep is event driven; the UI sleep-mode flag is rechecked on wrist,
        // power and display events instead of adding a periodic polling loop.
        IntentFilter filter = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        Intent battery = ctx.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                refreshSleep();
                if (Intent.ACTION_BATTERY_CHANGED.equals(i.getAction())) {
                    policy.powered = i.getIntExtra("plugged", 0) != 0;
                    evaluate("battery", false);
                } else {
                    evaluate("screen-change", true);
                }
            }
        }, filter);
        if (battery != null) policy.powered = battery.getIntExtra("plugged", 0) != 0;
        controlObserver = new FileObserver(BASE, FileObserver.CLOSE_WRITE) {
            @Override public void onEvent(int e, String p) {
                if ("control".equals(p)) h.post(() -> control());
            }
        };
        controlObserver.startWatching();
        write("ready", String.valueOf(android.os.Process.myPid()));
        registerMcu();
        evaluate("startup", true);
        writeStatus("startup");
        uiCommand();
        Looper.loop();
    }

    public static void main(String[] args) {
        try {
            new PowerGuard().start(args.length > 0 && "restore".equals(args[0]));
        } catch (Throwable e) {
            log("START-FAILED " + e);
            e.printStackTrace(System.out);
            System.exit(1);
        }
    }
}
