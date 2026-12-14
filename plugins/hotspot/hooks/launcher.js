// 便携热点：Launcher 组件（控制中心第 2 页快捷磁贴 + 表盘顶部状态指示）。
// 仅使用标准 Android 多监听器与 WindowManagerGlobal 遍历，不覆盖任何现有 Frida 方法钩子。
(function () {
  'use strict';

  const TAG = 'OWHotspot';
  const LAUNCHER = 'com.heytap.wearable.launcher';
  const APP = 'dev.codex.watchworkshop';
  const STATE_KEY = 'owornate_hotspot_state';
  const IND_KEY = 'owornate_hotspot_indicator';
  const HOTSPOT_TILE_ID = 10045;
  const REQ_DIR = '/data/user_de/0/' + LAUNCHER + '/files/owornate-hotspot';
  const CMD_DIR = REQ_DIR + '/cmd';
  const REQ_FILE = CMD_DIR + '/req';
  const LIVE_FILE = REQ_DIR + '/hook-live.json';

  function log(msg) {
    try { Java.use('android.util.Log').i(TAG, String(msg)); } catch (_) {}
  }

  Java.perform(function () {
    try {
      const ActivityThread = Java.use('android.app.ActivityThread');
      const Activity = Java.use('android.app.Activity');
      const Context = Java.use('android.content.Context');
      const View = Java.use('android.view.View');
      const ViewGroup = Java.use('android.view.ViewGroup');
      const LinearLayout = Java.use('android.widget.LinearLayout');
      const LayoutParams = Java.use('android.widget.LinearLayout$LayoutParams');
      const Settings = Java.use('android.provider.Settings$System');
      const ContentObserver = Java.use('android.database.ContentObserver');
      const Handler = Java.use('android.os.Handler');
      const Looper = Java.use('android.os.Looper');
      const ArrayList = Java.use('java.util.ArrayList');
      const JavaString = Java.use('java.lang.String');
      const File = Java.use('java.io.File');
      const FileOutputStream = Java.use('java.io.FileOutputStream');
      const Paint = Java.use('android.graphics.Paint');
      const PaintStyle = Java.use('android.graphics.Paint$Style');
      const PaintCap = Java.use('android.graphics.Paint$Cap');
      const RectF = Java.use('android.graphics.RectF');
      const Drawable = Java.use('android.graphics.drawable.Drawable');
      const TileBase = Java.use('e.e.c.b.u.f.l');
      const TileContract = Java.use('e.e.c.b.u.f.h');
      const TileStatus = Java.use('e.e.c.b.u.b.c');
      const Toggle = Java.use('com.heytap.wearable.launcher.statusbar.view.LauncherToggleButton');
      const CircleImage = Java.use('com.heytap.wearable.launcher.views.CircleImageView2');
      const Windows = Java.use('e.e.c.b.A.a.f');
      const OnClickListener = Java.use('android.view.View$OnClickListener');
      const OnLongClickListener = Java.use('android.view.View$OnLongClickListener');
      const OnTouchListener = Java.use('android.view.View$OnTouchListener');
      const ViewConfiguration = Java.use('android.view.ViewConfiguration');
      const Intent = Java.use('android.content.Intent');
      const ComponentName = Java.use('android.content.ComponentName');

      const app = ActivityThread.currentApplication();
      if (!app) return;
      const appContext = Java.cast(app, Context);
      const resolver = Java.retain(appContext.getContentResolver());
      let touchSlop = 24;
      try { touchSlop = Number(ViewConfiguration.get(appContext).getScaledTouchSlop()); } catch (_) {}

      let decor = null;
      let row = null;
      let indIcon = null;
      let downX = 0;
      let downY = 0;
      let moved = false;
      let singleTapTimer = null;

      function same(a, b) {
        return a !== null && b !== null && a.$isSameObject(b);
      }

      function field(object, name) {
        let cls = object.getClass();
        while (cls !== null) {
          try {
            const found = cls.getDeclaredField(name);
            found.setAccessible(true);
            return found.get(object);
          } catch (_) {
            cls = cls.getSuperclass();
          }
        }
        throw new Error('missing field ' + name);
      }

      function setField(object, name, value) {
        let cls = object.getClass();
        while (cls !== null) {
          try {
            const found = cls.getDeclaredField(name);
            found.setAccessible(true);
            found.set(object, value);
            return;
          } catch (_) {
            cls = cls.getSuperclass();
          }
        }
        throw new Error('missing field ' + name);
      }

      function setIntField(object, name, value) {
        let cls = object.getClass();
        while (cls !== null) {
          try {
            const found = cls.getDeclaredField(name);
            found.setAccessible(true);
            found.setInt(object, value);
            return;
          } catch (_) {
            cls = cls.getSuperclass();
          }
        }
        throw new Error('missing int field ' + name);
      }

      function readState() {
        try {
          const raw = Settings.getString.overload('android.content.ContentResolver', 'java.lang.String')
            .call(Settings, resolver, STATE_KEY);
          if (raw === null) return 'disabled';
          return String(raw);
        } catch (_) {
          return 'disabled';
        }
      }

      function readIndicatorEnabled() {
        try {
          return Settings.getInt.overload('android.content.ContentResolver', 'java.lang.String', 'int')
            .call(Settings, resolver, IND_KEY, 1) === 1;
        } catch (_) {
          return true;
        }
      }

      function isStateActive(st) {
        return st === 'starting' || st.indexOf('on:') === 0 || st === 'on';
      }

      function writeTextFile(path, text) {
        const target = File.$new(path);
        const dir = target.getParentFile();
        if (dir !== null && !dir.exists()) dir.mkdirs();
        const tmp = File.$new(path + '.tmp');
        const out = FileOutputStream.$new(tmp);
        try {
          out.write(JavaString.$new(text).getBytes('UTF-8'));
        } finally {
          out.close();
        }
        tmp.renameTo(target);
      }

      function writeLive() {
        try {
          const pid = Number(Java.use('android.os.Process').myPid());
          const bus = globalThis.__owControlTiles;
          const snap = bus && typeof bus.snapshot === 'function' ? bus.snapshot() : null;
          const tilePage = snap && snap.placements[HOTSPOT_TILE_ID] !== undefined
            ? snap.placements[HOTSPOT_TILE_ID]
            : -1;
          const payload = JSON.stringify({
            version: 1,
            pid: pid,
            state: readState(),
            tile: tilePage >= 0,
            pageCount: snap ? snap.pageCount : 0,
            tilePage: tilePage,
            indicator: indIcon !== null
          });
          writeTextFile(LIVE_FILE, payload);
        } catch (err) {
          log('writeLive: ' + err);
        }
      }

      function sendRequest(cmd) {
        try {
          const target = File.$new(REQ_FILE);
          const dir = target.getParentFile();
          if (dir !== null && !dir.exists()) dir.mkdirs();
          const out = FileOutputStream.$new(target);
          try {
            out.write(JavaString.$new(String(Date.now()) + ':' + cmd + '\n').getBytes('UTF-8'));
          } finally {
            out.close();
          }
        } catch (err) {
          log('sendRequest: ' + err);
        }
      }

      function launchSettingsNow() {
        try {
          const intent = Intent.$new();
          intent.setComponent(
            ComponentName.$new.overload('java.lang.String', 'java.lang.String')
              .call(ComponentName, APP, APP + '.PluginEntryActivity')
          );
          intent.putExtra.overload('java.lang.String', 'java.lang.String')
            .call(intent, 'pluginId', 'dev.owornate.hotspot');
          intent.addFlags(0x10000000 | 0x08000000 | 0x00800000 | 0x00010000);
          const pm = appContext.getPackageManager();
          if (pm.resolveActivity.overload('android.content.Intent', 'int').call(pm, intent, 0) !== null) {
            appContext.startActivity.overload('android.content.Intent').call(appContext, intent);
            log('opened PluginEntryActivity');
            return;
          }
        } catch (err) {
          log('openSettingsPage: ' + err);
        }
        sendRequest('open_page');
      }

      function openSettingsPage(delayMs) {
        if (delayMs > 0) {
          setTimeout(function () {
            Java.scheduleOnMainThread(launchSettingsNow);
          }, delayMs);
          return;
        }
        Java.scheduleOnMainThread(launchSettingsNow);
      }

      function showToast(text) {
        Java.scheduleOnMainThread(function () {
          try {
            Java.use('android.widget.Toast').makeText(appContext, JavaString.$new(text), 0).show();
          } catch (_) {}
        });
      }

      function drawHotspotArcs(canvas, cx, cy, size, color, alpha, strokeFactor) {
        const p = Paint.$new(1);
        p.setColor(color | 0);
        p.setAlpha(alpha);
        p.setStyle(PaintStyle.FILL.value);
        canvas.drawCircle(cx, cy, size * 0.085, p);

        p.setStyle(PaintStyle.STROKE.value);
        p.setStrokeCap(PaintCap.ROUND.value);
        p.setStrokeWidth(Math.max(1.5, size * strokeFactor));

        const r1 = size * 0.23;
        const oval1 = RectF.$new(cx - r1, cy - r1, cx + r1, cy + r1);
        canvas.drawArc(oval1, 140, 80, false, p);
        canvas.drawArc(oval1, -40, 80, false, p);

        const r2 = size * 0.37;
        const oval2 = RectF.$new(cx - r2, cy - r2, cx + r2, cy + r2);
        canvas.drawArc(oval2, 135, 90, false, p);
        canvas.drawArc(oval2, -45, 90, false, p);
      }

      const TileDrawable = Java.registerClass({
        name: 'dev.owornate.hotspot.HotspotTileDrawable',
        superClass: Drawable,
        fields: {
          tintColor: 'int',
          alphaVal: 'int'
        },
        methods: {
          $init: {
            returnType: 'void',
            argumentTypes: [],
            implementation: function () {
              this.$super.$init();
              this.tintColor.value = 0xFFFFFFFF | 0;
              this.alphaVal.value = 255;
            }
          },
          draw: {
            returnType: 'void',
            argumentTypes: ['android.graphics.Canvas'],
            implementation: function (canvas) {
              const b = this.getBounds();
              const w = Number(b.width());
              const h = Number(b.height());
              if (w <= 0 || h <= 0) return;
              drawHotspotArcs(canvas, Number(b.exactCenterX()), Number(b.exactCenterY()),
                Math.min(w, h), this.tintColor.value, this.alphaVal.value, 0.085);
            }
          },
          setAlpha: {
            returnType: 'void',
            argumentTypes: ['int'],
            implementation: function (a) { this.alphaVal.value = a; this.invalidateSelf(); }
          },
          setColorFilter: [
            {
              returnType: 'void',
              argumentTypes: ['android.graphics.ColorFilter'],
              implementation: function (_f) {}
            },
            {
              returnType: 'void',
              argumentTypes: ['int', 'android.graphics.PorterDuff$Mode'],
              implementation: function (color, _mode) { this.tintColor.value = color | 0; this.invalidateSelf(); }
            }
          ],
          getOpacity: {
            returnType: 'int',
            argumentTypes: [],
            implementation: function () { return -3; }
          }
        }
      });

      const IndicatorDrawable = Java.registerClass({
        name: 'dev.owornate.hotspot.HotspotIndicatorDrawable',
        superClass: Drawable,
        fields: {
          alphaVal: 'int'
        },
        methods: {
          $init: {
            returnType: 'void',
            argumentTypes: [],
            implementation: function () {
              this.$super.$init();
              this.alphaVal.value = 255;
            }
          },
          draw: {
            returnType: 'void',
            argumentTypes: ['android.graphics.Canvas'],
            implementation: function (canvas) {
              const b = this.getBounds();
              const w = Number(b.width());
              const h = Number(b.height());
              if (w <= 0 || h <= 0) return;
              const bg = Paint.$new(1);
              bg.setColor(0xFF10B981 | 0);
              bg.setAlpha(this.alphaVal.value);
              canvas.drawOval(RectF.$new(b), bg);
              drawHotspotArcs(canvas, Number(b.exactCenterX()), Number(b.exactCenterY()),
                Math.min(w, h), 0xFFFFFFFF | 0, this.alphaVal.value, 0.095);
            }
          },
          setAlpha: {
            returnType: 'void',
            argumentTypes: ['int'],
            implementation: function (a) { this.alphaVal.value = a; this.invalidateSelf(); }
          },
          setColorFilter: [
            {
              returnType: 'void',
              argumentTypes: ['android.graphics.ColorFilter'],
              implementation: function (_f) {}
            },
            {
              returnType: 'void',
              argumentTypes: ['int', 'android.graphics.PorterDuff$Mode'],
              implementation: function (_c, _m) {}
            }
          ],
          getOpacity: {
            returnType: 'int',
            argumentTypes: [],
            implementation: function () { return -3; }
          }
        }
      });

      const TileLongClick = Java.registerClass({
        name: 'dev.owornate.hotspot.TileLongClick',
        implements: [OnLongClickListener],
        methods: {
          onLongClick: function (_view) {
            try {
              const windows = Windows.e.overload().call(Windows);
              Windows.a.overload('java.lang.String').call(windows, 'hotspot');
            } catch (_) {}
            openSettingsPage(180);
            return true;
          }
        }
      });

      const HotspotTileController = Java.registerClass({
        name: 'dev.owornate.hotspot.HotspotTileController',
        superClass: TileBase,
        implements: [TileContract, OnClickListener],
        fields: {
          tileLayout: 'int',
          tileButton: 'com.heytap.wearable.launcher.statusbar.view.LauncherToggleButton'
        },
        methods: {
          $init: {
            returnType: 'void',
            argumentTypes: ['android.content.Context', 'int'],
            implementation: function (ctx, id) {
              this.$super.$init(ctx);
              setIntField(this, 'a', id);
              const layout = ctx.getResources().getIdentifier('tile_toggle_setting', 'layout', LAUNCHER);
              const image = ctx.getResources().getIdentifier('tile_image', 'id', LAUNCHER);
              if (!layout || !image) throw new Error('missing tile resources');
              this.tileLayout.value = layout;
              const content = Java.use('android.view.LayoutInflater').from(ctx).inflate(layout, null, false);
              const button = Java.cast(content.findViewById(image), Toggle);
              setField(this, 'd', content);
              this.tileButton.value = button;
              button.setIconDrawable(TileDrawable.$new());
              button.setClickable(true);
              button.setOnClickListener(this);
              button.setOnLongClickListener(TileLongClick.$new());
              this.refreshState();
            }
          },
          refreshState: function () {
            const button = this.tileButton.value;
            if (button === null || button === undefined) return;
            const st = readState();
            const active = isStateActive(st);
            button.setChecked(active);
            button.setEnableState(true);
            button.setEnabled(true);
            button.setContentDescription.overload('java.lang.CharSequence')
              .call(button, JavaString.$new(active ? '关闭便携热点' : '开启便携热点'));
          },
          onClick: function (_view) {
            const st = readState();
            showToast(isStateActive(st) ? '正在关闭便携热点' : '正在开启便携热点');
            sendRequest('toggle');
          },
          f: function () { return true; },
          g: function () { this.onClick(null); },
          getContentView: function () { return this.tileButton.value; },
          o: [
            { returnType: 'void', argumentTypes: [], implementation: function () { this.refreshState(); } },
            { returnType: 'void', argumentTypes: ['boolean'], implementation: function (_r) {} }
          ],
          a: [
            { returnType: 'boolean', argumentTypes: ['int', 'long'], implementation: function (_s, _d) { return false; } },
            { returnType: 'void', argumentTypes: ['int', 'int'], implementation: function (_s, _d) {} },
            { returnType: 'void', argumentTypes: ['int', 'long', 'int'], implementation: function (_s, _d, _r) {} }
          ],
          k: { returnType: 'int', argumentTypes: [], implementation: function () { return this.tileLayout.value; } },
          m: { returnType: 'java.lang.String', argumentTypes: [], implementation: function () { return 'owornate_hotspot'; } },
          q: { returnType: 'java.lang.String', argumentTypes: [], implementation: function () { return ''; } },
          r: { returnType: 'java.lang.String', argumentTypes: [], implementation: function () { return ''; } },
          t: { returnType: 'e.e.c.b.u.b.c', argumentTypes: [], implementation: function () { return TileStatus.$new(); } },
          v: { returnType: 'void', argumentTypes: [], implementation: function () { this.refreshState(); } },
          i: { returnType: 'void', argumentTypes: ['int'], implementation: function (_p) {} },
          j: { returnType: 'void', argumentTypes: ['int'], implementation: function (_p) {} },
          onViewAttachedToWindow: { returnType: 'void', argumentTypes: ['android.view.View'], implementation: function (_v) {} },
          onViewDetachedFromWindow: { returnType: 'void', argumentTypes: ['android.view.View'], implementation: function (_v) {} }
        }
      });

      function effectiveAlpha(view) {
        let a = 1.0;
        let cur = view;
        while (cur !== null) {
          if (Number(cur.getVisibility()) !== 0) return 0;
          a *= Number(cur.getAlpha());
          const p = cur.getParent();
          cur = p !== null ? (function () { try { return Java.cast(p, View); } catch (_) { return null; } })() : null;
        }
        return a;
      }

      const IndicatorTouch = Java.registerClass({
        name: 'dev.owornate.hotspot.IndicatorTouch',
        implements: [OnTouchListener],
        methods: {
          onTouch: function (_v, ev) {
            if (indIcon === null || Number(indIcon.getVisibility()) !== 0 || !indIcon.isShown() || effectiveAlpha(indIcon) <= 0.1) {
              return false;
            }
            const action = Number(ev.getActionMasked());
            if (action === 0) {
              downX = Number(ev.getRawX());
              downY = Number(ev.getRawY());
              moved = false;
              return true;
            }
            if (action === 2) {
              if (Math.abs(Number(ev.getRawX()) - downX) > touchSlop ||
                  Math.abs(Number(ev.getRawY()) - downY) > touchSlop) {
                moved = true;
                return false;
              }
              return true;
            }
            if (action === 3) {
              moved = true;
              return false;
            }
            if (action === 1) {
              if (moved) return false;
              if (singleTapTimer !== null) {
                clearTimeout(singleTapTimer);
                singleTapTimer = null;
                showToast('正在关闭便携热点');
                sendRequest('stop');
                return true;
              }
              singleTapTimer = setTimeout(function () {
                singleTapTimer = null;
                openSettingsPage(0);
              }, 320);
              return true;
            }
            return false;
          }
        }
      });
      const indicatorTouch = IndicatorTouch.$new();

      function renderIndicator() {
        if (indIcon === null) return;
        const st = readState();
        const show = isStateActive(st) && readIndicatorEnabled();
        const vis = show ? 0 : 8;
        if (Number(indIcon.getVisibility()) !== vis) {
          indIcon.setVisibility(vis);
          if (show && row !== null) {
            try {
              indIcon.invalidateOutline();
              indIcon.invalidate();
              row.invalidate();
            } catch (_) {}
          }
        }
      }

      function detachRow() {
        if (indIcon !== null && row !== null) {
          try { row.removeView(indIcon); } catch (_) {}
        }
        indIcon = null;
        row = null;
      }

      function attachRow() {
        if (decor === null) return;
        const res = decor.getResources();
        let topRowId = res.getIdentifier('hint_status_top', 'id', LAUNCHER);
        if (!topRowId) topRowId = 2131296470;
        let appIconId = res.getIdentifier('hint_app', 'id', LAUNCHER);
        if (!appIconId) appIconId = 2131296463;
        const found = decor.findViewById(topRowId);
        let foundRow = null;
        if (found !== null) { try { foundRow = Java.cast(found, LinearLayout); } catch (_) { foundRow = null; } }
        if (foundRow === null) { detachRow(); return; }
        if (same(row, found) && indIcon !== null && same(indIcon.getParent(), row)) {
          renderIndicator();
          return;
        }
        detachRow();
        row = Java.retain(foundRow);
        const ctx = row.getContext();
        const nativeIcon = appIconId ? row.findViewById(appIconId) : null;
        let params;
        let nativeParams = null;
        if (nativeIcon !== null) {
          try { nativeParams = Java.cast(nativeIcon.getLayoutParams(), LayoutParams); } catch (_) { nativeParams = null; }
        }
        if (nativeParams !== null) {
          params = LayoutParams.$new.overload('android.widget.LinearLayout$LayoutParams').call(LayoutParams, nativeParams);
        } else {
          const wId = res.getIdentifier('hint_status_width', 'dimen', LAUNCHER);
          const hId = res.getIdentifier('hint_status_height', 'dimen', LAUNCHER);
          const mId = res.getIdentifier('hint_margin', 'dimen', LAUNCHER);
          params = LayoutParams.$new(res.getDimensionPixelSize(wId), res.getDimensionPixelSize(hId));
          const m = res.getDimensionPixelSize(mId);
          params.setMarginStart(m);
          params.setMarginEnd(m);
        }
        const image = CircleImage.$new(ctx);
        image.setImageDrawable(IndicatorDrawable.$new());
        image.setScaleType(Java.use('android.widget.ImageView$ScaleType').FIT_XY.value);
        image.setContentDescription.overload('java.lang.CharSequence').call(image, JavaString.$new('便携热点运行中，单击进设置，双击关闭'));
        image.setFocusable(false);
        image.setClickable(false);
        image.setVisibility(8);
        image.setOnTouchListener(indicatorTouch);
        indIcon = Java.retain(image);
        row.addView(indIcon, params);
        renderIndicator();
        writeLive();
      }

      const LayoutListener = Java.registerClass({
        name: 'dev.owornate.hotspot.IndicatorLayoutListener',
        implements: [Java.use('android.view.ViewTreeObserver$OnGlobalLayoutListener')],
        methods: {
          onGlobalLayout: function () {
            try { attachRow(); } catch (err) { log('layout: ' + err); }
          }
        }
      });
      const layoutListener = LayoutListener.$new();

      function unwatch() {
        if (decor !== null) {
          try {
            const tree = decor.getViewTreeObserver();
            if (tree.isAlive()) tree.removeOnGlobalLayoutListener(layoutListener);
          } catch (_) {}
        }
        detachRow();
        decor = null;
      }

      function watchActivity(activity) {
        try {
          const win = activity.getWindow();
          if (win === null) return;
          const next = win.getDecorView();
          if (!same(decor, next)) {
            unwatch();
            decor = Java.retain(next);
            decor.getViewTreeObserver().addOnGlobalLayoutListener(layoutListener);
          }
          attachRow();
        } catch (err) {
          log('watchActivity: ' + err);
        }
      }

      const StateObserver = Java.registerClass({
        name: 'dev.owornate.hotspot.StateObserver',
        superClass: ContentObserver,
        methods: {
          $init: {
            returnType: 'void',
            argumentTypes: ['android.os.Handler'],
            implementation: function (h) { this.$super.$init(h); }
          },
          onChange: {
            returnType: 'void',
            argumentTypes: ['boolean'],
            implementation: function (_s) {
              if (globalThis.__owControlTiles) globalThis.__owControlTiles.sync();
              renderIndicator();
              writeLive();
            }
          }
        }
      });

      const Lifecycle = Java.registerClass({
        name: 'dev.owornate.hotspot.LifecycleCallbacks',
        implements: [Java.use('android.app.Application$ActivityLifecycleCallbacks')],
        methods: {
          onActivityCreated: function (_a, _b) {},
          onActivityStarted: function (a) { watchActivity(a); },
          onActivityResumed: function (a) { watchActivity(a); },
          onActivityPaused: function (_a) {},
          onActivityStopped: function (_a) {},
          onActivitySaveInstanceState: function (_a, _b) {},
          onActivityDestroyed: function (a) {
            const w = a.getWindow();
            if (w !== null && same(decor, w.getDecorView())) unwatch();
          }
        }
      });

      Java.scheduleOnMainThread(function () {
        try {
          const handler = Handler.$new(Looper.getMainLooper());
          const obs = StateObserver.$new(handler);
          resolver.registerContentObserver.overload('android.net.Uri', 'boolean', 'android.database.ContentObserver')
            .call(resolver, Settings.getUriFor(STATE_KEY), false, obs);
          resolver.registerContentObserver.overload('android.net.Uri', 'boolean', 'android.database.ContentObserver')
            .call(resolver, Settings.getUriFor(IND_KEY), false, obs);
          app.registerActivityLifecycleCallbacks(Lifecycle.$new());

          const bus = globalThis.__owControlTiles;
          if (bus && typeof bus.register === 'function') {
            bus.register({
              id: HOTSPOT_TILE_ID,
              order: 100,
              create: function (ctx) { return HotspotTileController.$new(ctx, HOTSPOT_TILE_ID); },
              isEnabled: function () { return readState() !== 'disabled'; },
              refresh: function (tile) { Java.cast(tile, HotspotTileController).refreshState(); },
              onSync: function () { writeLive(); }
            });
          } else {
            log('control tiles bus unavailable');
            if (globalThis.__watchWorkshop) globalThis.__watchWorkshop.report('hotspot', 'control tiles bus unavailable');
          }

          const thread = ActivityThread.currentActivityThread();
          const activities = Java.cast(field(thread, 'mActivities'), Java.use('java.util.Map'));
          const it = activities.values().iterator();
          while (it.hasNext()) {
            watchActivity(Java.cast(field(it.next(), 'activity'), Activity));
          }
          writeLive();
          log('hotspot launcher hook ready');
        } catch (err) {
          log('startup: ' + err);
          if (globalThis.__watchWorkshop) globalThis.__watchWorkshop.report('hotspot', err);
        }
      });
    } catch (err) {
      log('unavailable: ' + err);
      if (globalThis.__watchWorkshop) globalThis.__watchWorkshop.report('hotspot', err);
    }
  });
})();
