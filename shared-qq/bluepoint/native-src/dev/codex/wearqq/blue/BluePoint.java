package dev.codex.wearqq.blue;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.Application;
import android.content.Context;
import android.os.*;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import dev.owornate.shared.PublicHideState;
import java.io.*;
import java.lang.reflect.*;
import java.util.*;
import org.json.JSONObject;

/** Loaded inside the platform Launcher. No extra app/service/polling/wakelock. */
public final class BluePoint {
    private static final String PKG = "com.tencent.qqlite";
    private static final String DIR = "/data/local/tmp/wearqq-blue-ui";
    private static final String TAG = "WearQQBluePoint";
    private static BluePoint instance;

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ActivityManager am;
    private final BluePointView view;
    private final Map<String, String> state = new HashMap<>();
    private FileObserver files;
    private Object observer;
    private Object activityService;
    private Class<?> observerType;
    private Class<?> activityType;
    private int qqUid;
    private int sequence;
    private int commands;
    private int pauses;
    private boolean running;
    private boolean foreground;
    private boolean queued;
    private boolean ready;
    private boolean preview;
    private boolean pausePending;
    private boolean providerHidden;
    private String hidePublic = "unknown";
    private String error;
    private Application app;
    private Application.ActivityLifecycleCallbacks lifecycle;
    private View decor;
    private ViewTreeObserver.OnGlobalLayoutListener layouts;

    private BluePoint(Context context) throws Exception {
        this.context = context.getApplicationContext();
        am = (ActivityManager) this.context.getSystemService(Context.ACTIVITY_SERVICE);
        qqUid = this.context.getPackageManager().getApplicationInfo(PKG, 0).uid;
        view = new BluePointView(this.context, () -> {
            try {
                command("pause");
                pauses++;
                preview = false;
                pausePending = true;
                Log.i(TAG, "double tap: pause requested");
            } catch (Exception e) {
                fail("pause", e);
            }
        });
        files = new FileObserver(DIR, FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO) {
            @Override public void onEvent(int event, String path) {
                if ("status".equals(path)) queueRefresh();
            }
        };
        files.startWatching();
        try {
            // Use the device's own AIDL transaction codes and asInterface contract.
            // A native Binder avoids Frida-generated Java subclasses on this old ART.
            Class<?> stub = Class.forName("android.app.IProcessObserver$Stub");
            observerType = Class.forName("android.app.IProcessObserver");
            int active = transaction(stub, "onForegroundActivitiesChanged");
            int death = transaction(stub, "onProcessDied");
            Binder binder = new Binder() {
                @Override protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                        throws RemoteException {
                    if (code == INTERFACE_TRANSACTION) {
                        if (reply != null) reply.writeString("android.app.IProcessObserver");
                        return true;
                    }
                    if (Binder.getCallingUid() != 1000 && Binder.getCallingUid() != 0) return false;
                    if (code == active || code == death) {
                        data.enforceInterface("android.app.IProcessObserver");
                        int pid = data.readInt();
                        int uid = data.readInt();
                        boolean opened = code == active && data.readInt() != 0;
                        if (uid == qqUid) handler.post(() -> processChanged(opened));
                        return true;
                    }
                    return super.onTransact(code, data, reply, flags);
                }
            };
            binder.attachInterface(null, "android.app.IProcessObserver");
            observer = stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
            activityType = Class.forName("android.app.IActivityManager");
            activityService = ActivityManager.class.getMethod("getService").invoke(null);
            activityType.getMethod("registerProcessObserver", observerType).invoke(activityService, observer);
            ready = true;
            Log.i(TAG, "native event listeners ready uid=" + qqUid);
        } catch (Exception e) {
            files.stopWatching();
            throw e;
        }
        refresh();
    }

    private static int transaction(Class<?> stub, String method) throws Exception {
        Field f = stub.getDeclaredField("TRANSACTION_" + method);
        f.setAccessible(true);
        return f.getInt(null);
    }

    private void fail(String where, Exception e) {
        error = where + ": " + e;
        Log.e(TAG, error, e);
    }

    private void command(String name) throws IOException {
        if (!Arrays.asList("pause", "user-open", "process-sync").contains(name)) {
            throw new IOException("unsupported command");
        }
        String line = name + " " + SystemClock.elapsedRealtime() + "-"
                + android.os.Process.myPid() + "-" + (++sequence) + "\n";
        try (FileOutputStream out = new FileOutputStream(DIR + "/command")) {
            out.write(line.getBytes("UTF-8"));
        }
        commands++;
    }

    private void processChanged(boolean opened) {
        if (opened) pausePending = false;
        try {
            command(opened ? "user-open" : "process-sync");
        } catch (Exception e) {
            fail("process command", e);
        }
        refresh();
    }

    private void queueRefresh() {
        synchronized (this) {
            if (queued) return;
            queued = true;
        }
        handler.post(() -> {
            synchronized (this) {
                queued = false;
            }
            refresh();
        });
    }

    private void refresh() {
        state.clear();
        try (BufferedReader r = new BufferedReader(new FileReader(DIR + "/status"))) {
            for (int n = 0; n < 32; n++) {
                String line = r.readLine();
                if (line == null) break;
                int at = line.indexOf('=');
                if (at > 0) state.put(line.substring(0, at), line.substring(at + 1));
            }
        } catch (Exception e) {
            fail("status", e);
        }
        applyPublicState();
        if ("true".equals(state.get("manualPaused"))) pausePending = false;
        running = false;
        foreground = false;
        try {
            List<ActivityManager.RunningAppProcessInfo> processes = am.getRunningAppProcesses();
            if (processes != null) {
                for (ActivityManager.RunningAppProcessInfo p : processes) {
                    if (PKG.equals(p.processName) || (PKG + ":MSF").equals(p.processName)) {
                        running = true;
                    }
                    if (PKG.equals(p.processName)
                            && p.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) {
                        foreground = true;
                    }
                }
            }
        } catch (Exception e) {
            fail("process state", e);
        }
        render();
    }

    private void render() {
        view.render(preview || (ready && running && !foreground && !pausePending
                && !"true".equals(state.get("manualPaused")) && !providerHidden));
    }

    private void applyPublicState() {
        PublicHideState.State next = PublicHideState.State.UNKNOWN;
        try {
            next = PublicHideState.parse(Settings.System.getString(context.getContentResolver(), PublicHideState.KEY));
        } catch (Exception e) {
            fail("hide public", e);
        }
        hidePublic = next.name().toLowerCase(Locale.US);
        if (next == PublicHideState.State.HIDDEN) {
            providerHidden = true;
        } else if (next == PublicHideState.State.SHOWN || next == PublicHideState.State.UNAVAILABLE) {
            providerHidden = false;
        } else if ("true".equals(state.get("hideHold"))) {
            providerHidden = true;
        }
    }

    public static void attach(ViewGroup root) {
        try {
            if (instance == null) instance = new BluePoint(root.getContext());
            instance.view.attach(root);
            instance.refresh();
        } catch (Exception e) {
            Log.e(TAG, "attach failed", e);
        }
    }

    public static void start(Application app) {
        try {
            if (instance == null) instance = new BluePoint(app);
            if (instance.lifecycle != null) return;
            instance.app = app;
            instance.lifecycle = new Application.ActivityLifecycleCallbacks() {
                @Override public void onActivityResumed(Activity a) { watchActivity(a); }
                @Override public void onActivityCreated(Activity a, Bundle b) {}
                @Override public void onActivityStarted(Activity a) {}
                @Override public void onActivityPaused(Activity a) {}
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}

                @Override public void onActivityDestroyed(Activity a) {
                    if (instance != null && a.getWindow() != null
                            && instance.decor == a.getWindow().getDecorView()) {
                        instance.unwatchDecor();
                    }
                }
            };
            app.registerActivityLifecycleCallbacks(instance.lifecycle);
            Object thread = Class.forName("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null);
            Field activities = thread.getClass().getDeclaredField("mActivities");
            activities.setAccessible(true);
            Object records = activities.get(thread);
            if (records instanceof Map) {
                for (Object record : ((Map<?, ?>) records).values()) {
                    Field activity = record.getClass().getDeclaredField("activity");
                    activity.setAccessible(true);
                    Object a = activity.get(record);
                    if (a instanceof Activity) watchActivity((Activity) a);
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "start failed", e);
        }
    }

    public static void watchActivity(Activity activity) {
        if (instance == null) return;
        View next = activity.getWindow().getDecorView();
        if (instance.decor != next) {
            instance.unwatchDecor();
            instance.decor = next;
            instance.layouts = () -> attachFromDecor(next);
            next.getViewTreeObserver().addOnGlobalLayoutListener(instance.layouts);
        }
        attachFromDecor(next);
    }

    private static void attachFromDecor(View decor) {
        if (instance == null) return;
        View top = decor.findViewById(0x7f0900d6);
        if (top instanceof android.widget.LinearLayout) {
            // Native event callbacks rebind after watchface recreation without ART hooks.
            try {
                instance.view.attach((ViewGroup) top);
            } catch (Exception e) {
                instance.view.detach(null);
                instance.fail("native row attach", e);
            }
        }
    }

    private void unwatchDecor() {
        if (decor != null && layouts != null && decor.getViewTreeObserver().isAlive()) {
            decor.getViewTreeObserver().removeOnGlobalLayoutListener(layouts);
        }
        view.detach(null);
        decor = null;
        layouts = null;
    }

    public static void detach(ViewGroup root) {
        if (instance != null) instance.view.detach(root);
    }

    public static void layoutChanged() {
        if (instance != null) instance.render();
    }

    public static String status() {
        if (instance == null) return "{\"ready\":false,\"error\":\"not initialized\"}";
        try {
            JSONObject result = instance.view.status();
            result.put("ready", instance.ready)
                    .put("qqUid", instance.qqUid)
                    .put("running", instance.running)
                    .put("foreground", instance.foreground)
                    .put("commands", instance.commands)
                    .put("pauses", instance.pauses)
                    .put("preview", instance.preview)
                    .put("pausePending", instance.pausePending)
                    .put("hidePublic", instance.hidePublic)
                    .put("hideHold", instance.providerHidden)
                    .put("guard", new JSONObject(instance.state))
                    .put("error", instance.error);
            return result.toString();
        } catch (Exception e) {
            return "{\"error\":\"status failed\"}";
        }
    }

    public static void preview(boolean value) {
        if (instance != null) {
            instance.preview = value;
            instance.render();
        }
    }

    public static void testTaps(int gap) {
        if (gap < 50 || gap > 1000) throw new IllegalArgumentException("test gap out of bounds");
        if (instance != null) instance.view.testTaps(gap, () -> {});
    }

    public static void cleanup() {
        if (instance == null) return;
        instance.ready = false;
        instance.preview = false;
        instance.files.stopWatching();
        instance.view.cleanup();
        instance.unwatchDecor();
        if (instance.app != null && instance.lifecycle != null) {
            instance.app.unregisterActivityLifecycleCallbacks(instance.lifecycle);
        }
        try {
            instance.activityType.getMethod("unregisterProcessObserver", instance.observerType)
                    .invoke(instance.activityService, instance.observer);
        } catch (Exception e) {
            instance.fail("unregister", e);
        }
        instance = null;
    }
}
