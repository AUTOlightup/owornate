(function () {
function detectProfile() {
  if (globalThis.__owTestProfile) return String(globalThis.__owTestProfile);
  try {
    return String(Java.use('android.os.Build').MODEL.value) === 'OWW211' ? 'ow3p' : 'ow2';
  } catch (_) {
    return 'ow2';
  }
}
const CAPTURE_SPECS = {
  ow2: {
    classes: {
      tileBase: 'e.e.c.b.u.f.l',
      tileContract: 'e.e.c.b.u.f.h',
      status: 'e.e.c.b.u.b.c',
      page: 'e.e.c.b.u.h.H',
      page2Class: 'e.e.c.b.u.h.J',
      windowsHelper: 'e.e.c.b.A.a.f',
      panelController: 'e.e.c.b.u.h.G'
    },
    fields: {
      control: 'b'
    },
    panelCloseMode: 'windowsHelper',
    panelHookMode: 'renderList',
    controllerMethods: {
      f: function () { return true; },
      g: function () { this.performCapture(); },
      getContentView: function () { return this.captureButton.value; },
      o: [
        { returnType: 'void', argumentTypes: [], implementation: function () { this.refreshState(); } },
        { returnType: 'void', argumentTypes: ['boolean'], implementation: function (_refresh) {} }
      ],
      a: [
        { returnType: 'boolean', argumentTypes: ['int', 'long'], implementation: function (_status, _data) { return false; } },
        { returnType: 'void', argumentTypes: ['int', 'int'], implementation: function (_status, _data) {} },
        { returnType: 'void', argumentTypes: ['int', 'long', 'int'], implementation: function (_status, _data, _result) {} }
      ],
      k: { returnType: 'int', argumentTypes: [], implementation: function () { return this.captureLayout.value; } },
      m: { returnType: 'java.lang.String', argumentTypes: [], implementation: function () { return this.captureAction.value; } },
      q: { returnType: 'java.lang.String', argumentTypes: [], implementation: function () { return ''; } },
      r: { returnType: 'java.lang.String', argumentTypes: [], implementation: function () { return ''; } },
      t: { returnType: 'e.e.c.b.u.b.c', argumentTypes: [], implementation: function () { return Java.use('e.e.c.b.u.b.c').$new(); } },
      v: { returnType: 'void', argumentTypes: [], implementation: function () { this.refreshState(); } },
      i: { returnType: 'void', argumentTypes: ['int'], implementation: function (_position) {} },
      j: { returnType: 'void', argumentTypes: ['int'], implementation: function (_position) {} }
    },
    indicator: {
      topRowName: 'hint_status_top',
      topRowFallback: 2131296470,
      appIconName: 'hint_app',
      appIconFallback: 2131296463,
      circleViewCtorArgs: 1
    }
  },
  ow3p: {
    classes: {
      tileBase: 'j5.h',
      tileContract: 'j5.d',
      status: 'l4.c',
      page: 'm5.j',
      page2Class: 'm5.l',
      windowsHelper: null,
      panelController: 'm5.h'
    },
    fields: {
      control: 'a'
    },
    panelCloseMode: 'autoCloseDrawer',
    panelHookMode: 'initViewBus',
    controllerMethods: {
      x: { returnType: 'boolean', argumentTypes: [], implementation: function () { return true; } },
      q: { returnType: 'void', argumentTypes: [], implementation: function () { this.performCapture(); } },
      i: { returnType: 'android.view.View', argumentTypes: [], implementation: function () { return this.captureButton.value; } },
      e: { returnType: 'void', argumentTypes: ['boolean'], implementation: function (_refresh) {} },
      O: { returnType: 'int', argumentTypes: [], implementation: function () { return this.captureLayout.value; } },
      S: { returnType: 'java.lang.String', argumentTypes: [], implementation: function () { return this.captureAction.value; } },
      U: { returnType: 'boolean', argumentTypes: ['int', 'long'], implementation: function (_status, _data) { return false; } },
      X: { returnType: 'void', argumentTypes: [], implementation: function () { this.refreshState(); } },
      Z: { returnType: 'java.lang.String', argumentTypes: [], implementation: function () { return ''; } },
      a0: { returnType: 'java.lang.String', argumentTypes: [], implementation: function () { return ''; } },
      c0: { returnType: 'l4.c', argumentTypes: [], implementation: function () { return Java.use('l4.c').$new(); } },
      f0: { returnType: 'void', argumentTypes: [], implementation: function () { this.refreshState(); } }
    },
    indicator: {
      topRowName: 'hint_status_top',
      topRowFallback: 0,
      appIconName: 'hint_app',
      appIconFallback: 0,
      circleViewCtorArgs: 2
    }
  }
};

// v12 append block: native screenshot/record tiles on the second status page.
// Appended after v11. The render wrapper calls v11's existing implementation
// before adding the two fixed controls. No native ordering or MCU entries.
Java.perform(function () {
  if (!globalThis.__watchWorkshop || !globalThis.__watchWorkshop.enabled('capture')) return;
  const TAG = 'OWCaptureTiles';
  const APP = 'dev.codex.watchworkshop';
  const ACTIVITY = 'dev.codex.watchworkshop.CaptureEntryActivity';
  const LAUNCHER = 'com.heytap.wearable.launcher';
  const PHASE_KEY = 'codex_capture_phase';
  const ENABLED_KEY = 'codex_capture_enabled';
  const SCREENSHOT_ID = 10041;
  const RECORD_ID = 10042;

  function log(message) {
    try { Java.use('android.util.Log').i(TAG, String(message)); } catch (_) {}
  }

  try {
    const Context = Java.use('android.content.Context');
    const View = Java.use('android.view.View');
    const Intent = Java.use('android.content.Intent');
    const ComponentName = Java.use('android.content.ComponentName');
    const PackageManager = Java.use('android.content.pm.PackageManager');
    const Settings = Java.use('android.provider.Settings$System');
    const ContentObserver = Java.use('android.database.ContentObserver');
    const Handler = Java.use('android.os.Handler');
    const Looper = Java.use('android.os.Looper');
    const Integer = Java.use('java.lang.Integer');
    const ArrayList = Java.use('java.util.ArrayList');
    const ActivityThread = Java.use('android.app.ActivityThread');
    const SPEC = CAPTURE_SPECS[detectProfile()] || CAPTURE_SPECS.ow2;
    const L = Java.use(SPEC.classes.tileBase);
    const TileContract = Java.use(SPEC.classes.tileContract);
    const Toggle = Java.use('com.heytap.wearable.launcher.statusbar.view.LauncherToggleButton');
    const OnClickListener = Java.use('android.view.View$OnClickListener');
    const Page = Java.use(SPEC.classes.page);
    const PAGE2_CLASS = SPEC.classes.page2Class;
    const CONTROL_FIELD = SPEC.fields.control;
    const Panel = Java.use('com.heytap.wearable.launcher.statusbar.view.StatusPanelView');
    const Windows = SPEC.classes.windowsHelper ? Java.use(SPEC.classes.windowsHelper) : null;

    let cachedTheme = null;
    let currentPanel = null;
    let pendingAction = null;
    let pendingTicket = 0;
    let launchScheduled = false;
    let phaseObserver = null;
    let observedEnabled = false;
    let phaseResolver = null;

    function field(object, name) {
      let cls = object.getClass();
      while (cls) {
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
      while (cls) {
        try {
          const found = cls.getDeclaredField(name);
          found.setAccessible(true);
          found.set(object, value);
          return;
        } catch (error) {
          cls = cls.getSuperclass();
        }
      }
      throw new Error('missing field ' + name);
    }

    function setIntField(object, name, value) {
      let cls = object.getClass();
      while (cls) {
        try {
          const found = cls.getDeclaredField(name);
          found.setAccessible(true);
          found.setInt(object, value);
          return;
        } catch (error) {
          cls = cls.getSuperclass();
        }
      }
      throw new Error('missing int field ' + name);
    }

    function tileId(tile) {
      return Java.cast(field(tile, 'a'), Integer).intValue();
    }

    function readPhaseName(context) {
      try {
        const value = Settings.getString.overload(
          'android.content.ContentResolver', 'java.lang.String'
        ).call(Settings, context.getContentResolver(), PHASE_KEY);
        return value === null ? 'idle' : String(value);
      } catch (error) {
        log('phase read failed: ' + error);
        return 'idle';
      }
    }

    function moduleEnabled(context) {
      return Settings.getInt.overload('android.content.ContentResolver','java.lang.String','int')
        .call(Settings,context.getContentResolver(),ENABLED_KEY,0) === 1;
    }

    function captureApp(context) {
      try {
        const pm = Java.cast(context.getPackageManager(), PackageManager);
        const info = pm.getPackageInfo.overload('java.lang.String', 'int').call(pm, APP, 0);
        const rawVersion = info.versionCode;
        const versionCode = rawVersion === null ? 0 :
          (typeof rawVersion === 'number' ? rawVersion : Number(rawVersion.value));
        if (versionCode < 17) {
          log('capture app version ' + versionCode + ' is below 17');
          return null;
        }
        const intent = Intent.$new();
        intent.setComponent(ComponentName.$new(APP, ACTIVITY));
        const resolved = pm.resolveActivity.overload('android.content.Intent', 'int')
          .call(pm, intent, 0);
        if (resolved === null) {
          log('CaptureEntryActivity does not resolve');
          return null;
        }
        return pm.getResourcesForApplication.overload('java.lang.String').call(pm, APP);
      } catch (error) {
        log('capture app gate: ' + error);
        return null;
      }
    }

    function appIcon(resources, name) {
      const id = resources.getIdentifier(name, 'drawable', APP);
      if (!id) throw new Error('missing drawable ' + name);
      return resources.getDrawable.overload('int').call(resources, id);
    }

    function launchCapture(action, ticket) {
      if (ticket !== pendingTicket || pendingAction !== action) return;
      const wanted = action;
      pendingAction = null;
      launchScheduled = false;
      try {
        const app = ActivityThread.currentApplication();
        const intent = Intent.$new();
        intent.setComponent(ComponentName.$new(APP, ACTIVITY));
        intent.putExtra.overload('java.lang.String','java.lang.String').call(intent,'action',wanted);
        // NEW_TASK | EXCLUDE_FROM_RECENTS | NO_ANIMATION
        intent.addFlags(0x10000000 | 0x00200000 | 0x00010000);
        app.startActivity(intent);
        log('opened CaptureEntryActivity action=' + wanted);
      } catch (error) {
        log('capture launch failed: ' + error);
      }
    }

    function scheduleGoneLaunch() {
      if (pendingAction === null || launchScheduled) return;
      launchScheduled = true;
      const action = pendingAction;
      const ticket = pendingTicket;
      setTimeout(function () {
        if (ticket !== pendingTicket || pendingAction !== action) return;
        Java.scheduleOnMainThread(function () {
          launchCapture(action, ticket);
        });
      }, action === 'screenshot' ? 32 : 160);
    }

    function requestCapture(action) {
      if (pendingAction !== null) {
        log('capture request already pending');
        return;
      }
      pendingAction = action;
      launchScheduled = false;
      const ticket = ++pendingTicket;
      setTimeout(function () {
        if (ticket !== pendingTicket || pendingAction !== action || launchScheduled) return;
        pendingAction = null;
        log('capture panel close timed out; no capture started');
        Java.scheduleOnMainThread(function () {
          try { if (currentPanel !== null) Java.use('android.widget.Toast')
            .makeText(currentPanel.getContext(), '控制中心收起未完成，请重试', 0).show(); } catch (_) {}
        });
      }, 650);
      try {
        if (SPEC.panelCloseMode === 'autoCloseDrawer') {
          if (currentPanel !== null) {
            Java.scheduleOnMainThread(function () {
              try { currentPanel.autoCloseDrawer.overload().call(currentPanel); } catch (err) { log('autoCloseDrawer failed: ' + err); }
            });
          }
          log('hide requested for ' + action);
        } else {
          const windows = Windows.e.overload().call(Windows);
          Windows.a.overload('java.lang.String').call(windows, 'capture');
          log('hide requested for ' + action);
        }
      } catch (error) {
        log('hide request failed: ' + error);
      }
    }

    const LongPress = Java.registerClass({
      name: 'dev.codex.owornate.CaptureLongPress',
      implements: [Java.use('android.view.View$OnLongClickListener')],
      fields: { captureAction: 'java.lang.String' },
      methods: {
        $init: {
          returnType: 'void', argumentTypes: ['java.lang.String'],
          implementation: function (action) { this.$super.$init();this.captureAction.value=action; }
        },
        onLongClick: function (_view) {
          requestCapture(String(this.captureAction.value)+'-settings');
          return true;
        }
      }
    });

    const StopDrawable = Java.registerClass({
      name: 'dev.codex.owornate.CaptureStopDrawable',
      superClass: Java.use('android.graphics.drawable.Drawable'),
      fields: {
        stopPaint: 'android.graphics.Paint',
        stopSize: 'int'
      },
      methods: {
        $init: {
          returnType: 'void',
          argumentTypes: ['int'],
          implementation: function (size) {
            this.$super.$init();
            this.stopSize.value = size;
            const paint = Java.use('android.graphics.Paint').$new(1);
            paint.setColor(0xFFFF4D4F | 0);
            this.stopPaint.value = paint;
          }
        },
        draw: {
          returnType: 'void',
          argumentTypes: ['android.graphics.Canvas'],
          implementation: function (canvas) {
            const bounds = this.getBounds();
            const inset = Math.min(bounds.width(), bounds.height()) * 0.25;
            canvas.drawRect(bounds.left.value + inset, bounds.top.value + inset,
              bounds.right.value - inset, bounds.bottom.value - inset, this.stopPaint.value);
          }
        },
        setAlpha: {
          returnType: 'void',
          argumentTypes: ['int'],
          implementation: function (alpha) {
            this.stopPaint.value.setAlpha(alpha);
            this.invalidateSelf();
          }
        },
        setColorFilter: [
          {
            returnType: 'void',
            argumentTypes: ['android.graphics.ColorFilter'],
            implementation: function (_filter) {}
          },
          {
            returnType: 'void',
            argumentTypes: ['int', 'android.graphics.PorterDuff$Mode'],
            implementation: function (_color, _mode) {}
          }
        ],
        getOpacity: {
          returnType: 'int',
          argumentTypes: [],
          implementation: function () { return -3; }
        },
        getIntrinsicWidth: {
          returnType: 'int',
          argumentTypes: [],
          implementation: function () { return this.stopSize.value; }
        },
        getIntrinsicHeight: {
          returnType: 'int',
          argumentTypes: [],
          implementation: function () { return this.stopSize.value; }
        }
      }
    });

    const PhaseObserver = Java.registerClass({
      name: 'dev.codex.owornate.CapturePhaseObserver',
      superClass: ContentObserver,
      methods: {
        $init: {
          returnType: 'void',
          argumentTypes: ['android.os.Handler'],
          implementation: function (handler) {
            this.$super.$init(handler);
          }
        },
        onChange: {
          returnType: 'void',
          argumentTypes: ['boolean'],
          implementation: function (_selfChange) {
            if (phaseObserver === null) return;
            const enabled = moduleEnabled(currentPanel.getContext());
            if (enabled !== observedEnabled) {
              observedEnabled = enabled;
              appendControls(currentPanel);
            } else refreshVisibleControllers();
          }
        }
      }
    });

    function controllerContext(controller) {
      return Java.cast(field(controller, 'b'), Context);
    }

    const controllerMethods = {
      $init: {
        returnType: 'void',
        argumentTypes: [
          'android.content.Context',
          'int',
          'java.lang.String',
          'android.content.res.Resources'
        ],
        implementation: function (context, id, action, resources) {
          this.$super.$init(context);
          this.captureAction.value = action;
          this.captureResources.value = resources;
          setIntField(this, 'a', id);

          const layout = context.getResources().getIdentifier('tile_toggle_setting', 'layout', LAUNCHER);
          const image = context.getResources().getIdentifier('tile_image', 'id', LAUNCHER);
          if (!layout || !image) throw new Error('native tile resources missing');
          this.captureLayout.value = layout;

          const inflater = Java.use('android.view.LayoutInflater').from(context);
          const content = inflater.inflate(layout, null, false);
          const button = Java.cast(content.findViewById(image), Toggle);
          setField(this, 'd', content);
          this.captureButton.value = button;
          button.setClickable(true);
          button.setOnClickListener(this);
          button.setOnLongClickListener(LongPress.$new(action));
          this.refreshState();
        }
      },
      refreshState: function () {
        const button = this.captureButton.value;
        if (button === null || button === undefined) return;
        const action = String(this.captureAction.value);
        const phase = readPhaseName(controllerContext(this));
        let icon = 'ic_capture_screenshot';
        if (action === 'record') {
          const active = phase === 'starting' || phase === 'recording' || phase === 'stopping';
          icon = active ? 'ic_capture_stop' : 'ic_capture_record';
        }
        const active = action === 'record' && (phase === 'starting' || phase === 'recording' || phase === 'stopping');
        const drawable = active
          ? StopDrawable.$new(Math.round(24 * button.getResources().getDisplayMetrics().density.value))
          : appIcon(this.captureResources.value, icon);
        button.setIconDrawable(drawable);
        button.setContentDescription((action === 'screenshot' ? '截屏' :
          phase === 'stopping' ? '正在保存录屏，点按重试停止' : active ? '停止录屏' : '录屏')+'，长按打开 OWOrnate 设置');
        button.setChecked(false);
        // A stale stopping projection must still allow a stop retry or long press.
        button.setEnableState(true);
        button.setEnabled(true);
      },
      performCapture: function () {
        const action = String(this.captureAction.value);
        requestCapture(action);
      },
      onClick: function (_view) { this.performCapture(); },
      onViewAttachedToWindow: {
        returnType: 'void',
        argumentTypes: ['android.view.View'],
        implementation: function (_view) {}
      },
      onViewDetachedFromWindow: {
        returnType: 'void',
        argumentTypes: ['android.view.View'],
        implementation: function (_view) {}
      }
    };
    Object.assign(controllerMethods, SPEC.controllerMethods);

    const Controller = Java.registerClass({
      name: 'dev.codex.owornate.CaptureTileController',
      superClass: L,
      implements: [TileContract, OnClickListener],
      fields: {
        captureAction: 'java.lang.String',
        captureLayout: 'int',
        captureButton: 'com.heytap.wearable.launcher.statusbar.view.LauncherToggleButton',
        captureResources: 'android.content.res.Resources'
      },
      methods: controllerMethods
    });

    function rebindTheme(panel) {
      try {
        const id = panel.getResources().getIdentifier('status_bar', 'id', LAUNCHER);
        if (!id) return;
        const raw = panel.findViewById.overload('int').call(panel, id);
        if (raw === null) return;
        const root = Java.cast(raw, View);
        if (cachedTheme === null) {
          // v11 loads the helper through this DexClassLoader. Native icons do
          // not expose it until they have already been themed; discover the
          // existing loader so a cold panel can collect its buttons as well.
          const loaders = Java.enumerateClassLoadersSync();
          for (let i = 0; i < loaders.length; i++) {
            if (String(loaders[i]).indexOf('/data/local/tmp/watchworkshop-runtime/theme.jar') < 0) continue;
            cachedTheme = Java.ClassFactory.get(loaders[i]).use('dev.codex.watchtheme.ControlTheme');
            break;
          }
        }
        if (cachedTheme !== null) {
          cachedTheme.bind(root);
          log('theme rebound after append');
          return;
        }
        log('theme rebind unavailable: theme helper loader not found');
      } catch (error) {
        log('theme rebind failed: ' + error);
      }
    }

    function findController(list, id) {
      for (let i = 0; i < list.size(); i++) {
        const tile = list.get(i);
        try { if (tileId(tile) === id) return Java.cast(tile, Controller); } catch (_) {}
      }
      return null;
    }

    function ensureController(page, list, context, id, action, resources) {
      let tile = findController(list, id);
      if (tile === null) {
        tile = Controller.$new(context, id, action, resources);
        list.add(tile);
        page.addView(Java.cast(field(tile, 'd'), View));
      } else {
        const content = Java.cast(field(tile, 'd'), View);
        if (content.getParent() === null) page.addView(content);
      }
      try { tile.refreshState(); } catch (_) {}
    }

    function refreshVisibleControllers() {
      if (phaseObserver === null || currentPanel === null) return;
      try {
        const control = field(currentPanel, CONTROL_FIELD);
        if (control === null) return;
        const pages = Java.cast(field(control, 'd'), ArrayList);
        if (pages === null || pages.size() < 2) return;
        const page = Java.cast(pages.get(1), Page);
        if (String(page.getClass().getName()) !== PAGE2_CLASS) return;
        const list = Java.cast(field(page, 'h'), ArrayList);
        const screenshot = findController(list, SCREENSHOT_ID);
        const record = findController(list, RECORD_ID);
        if (screenshot !== null) screenshot.refreshState();
        if (record !== null) record.refreshState();
      } catch (error) {
        log('phase refresh: ' + error);
      }
    }

    function registerPhaseObserver(panel) {
      if (phaseObserver !== null) return;
      try {
        const handler = Handler.$new(Looper.getMainLooper());
        const observer = PhaseObserver.$new(handler);
        const context = Java.cast(panel.getContext(), Context);
        const resolver = Java.retain(context.getContentResolver());
        const uri = Settings.getUriFor.overload('java.lang.String').call(Settings, PHASE_KEY);
        resolver.registerContentObserver.overload(
          'android.net.Uri', 'boolean', 'android.database.ContentObserver'
        ).call(resolver, uri, false, observer);
        resolver.registerContentObserver.overload('android.net.Uri','boolean','android.database.ContentObserver')
          .call(resolver,Settings.getUriFor(ENABLED_KEY),false,observer);
        observedEnabled = moduleEnabled(context);
        phaseResolver = resolver;
        phaseObserver = observer;
        log('phase observer registered');
      } catch (error) {
        log('phase observer registration failed: ' + error);
      }
    }

    function unregisterPhaseObserver() {
      if (phaseObserver === null) return;
      const observer = phaseObserver;
      const resolver = phaseResolver;
      phaseObserver = null;
      phaseResolver = null;
      try {
        resolver.unregisterContentObserver.overload('android.database.ContentObserver')
          .call(resolver, observer);
        log('phase observer unregistered');
      } catch (error) {
        log('phase observer unregister failed: ' + error);
      }
    }

    function appendControls(panel) {
      try {
        try {
          if (currentPanel === null || !currentPanel.equals(panel)) {
            currentPanel = Java.retain(panel);
          }
        } catch (_) {
          currentPanel = Java.retain(panel);
        }
        const control = field(panel, CONTROL_FIELD);
        if (control === null) return;
        const pages = Java.cast(field(control, 'd'), ArrayList);
        if (pages === null || pages.size() < 2) return;
        const page = Java.cast(pages.get(1), Page);
        if (String(page.getClass().getName()) !== PAGE2_CLASS) return;
        const context = Java.cast(panel.getContext(), Context);
        const resources = captureApp(context);
        if (resources === null) return;
        const list = Java.cast(field(page, 'h'), ArrayList);
        if (!moduleEnabled(context)) {
          for (let i=list.size()-1;i>=0;i--) {
            const tile=list.get(i), id=tileId(tile);
            if (id===SCREENSHOT_ID||id===RECORD_ID) {
              page.removeView(Java.cast(field(tile,'d'),View));
              list.remove(i);
            }
          }
          page.requestLayout();
          rebindTheme(panel);
          return;
        }
        ensureController(page, list, context, SCREENSHOT_ID, 'screenshot', resources);
        ensureController(page, list, context, RECORD_ID, 'record', resources);
        page.requestLayout();
        page.invalidate();
        rebindTheme(panel);
      } catch (error) {
        log('append failed: ' + error);
      }
    }

    if (SPEC.panelHookMode === 'initViewBus') {
      let registry = globalThis.__ow3pControlHooks;
      if (!registry) {
        registry = { initViewInstalled: false, initViewListeners: [] };
        globalThis.__ow3pControlHooks = registry;
      }
      registry.initViewListeners.push(function () {
        try {
          if (currentPanel !== null && this.equals(field(currentPanel, CONTROL_FIELD))) {
            appendControls(currentPanel);
          }
        } catch (error) {
          log('initView append: ' + error);
        }
      });
      if (!registry.initViewInstalled) {
        registry.initViewInstalled = true;
        const initView = Java.use(SPEC.classes.panelController).initView.overload('android.view.View');
        initView.implementation = function (view) {
          const result = initView.call(this, view);
          const listeners = registry.initViewListeners;
          for (let i = 0; i < listeners.length; i++) {
            try { listeners[i].call(this, view); } catch (err) { log('initView listener: ' + err); }
          }
          return result;
        };
      }
    } else {
      const render = Java.use(SPEC.classes.panelController).a.overload('java.util.concurrent.CopyOnWriteArrayList');
      const previousRender = render.implementation;
      render.implementation = function (list) {
        const result = typeof previousRender === 'function'
          ? previousRender.apply(this, arguments)
          : render.call(this, list);
        try {
          if (currentPanel !== null && this.equals(field(currentPanel, CONTROL_FIELD))) {
            appendControls(currentPanel);
          }
        } catch (error) {
          log('render append: ' + error);
        }
        return result;
      };
    }

    function hookPanel(name, callback) {
      const original = Panel[name].overload();
      original.implementation = function () {
        const result = original.call(this);
        try { callback(this); } catch (error) { log(name + ' callback: ' + error); }
        return result;
      };
    }

    hookPanel('onViewStartShowing', function (panel) { appendControls(panel); });
    hookPanel('onViewAllShow', function (panel) {
      appendControls(panel);
      registerPhaseObserver(panel);
    });
    hookPanel('onViewGone', function (_panel) {
      unregisterPhaseObserver();
      scheduleGoneLaunch();
    });
    log('capture controls ready');
  } catch (error) {
    if (globalThis.__watchWorkshop) globalThis.__watchWorkshop.report('capture', error); log('capture controls unavailable: ' + error);
  }
});


// v13: an event-driven recording indicator in the Launcher's native hint row.
// Shares only the row with QQ; never changes native hints, their alpha or visibility.
Java.perform(function () {
  if (!globalThis.__watchWorkshop || !globalThis.__watchWorkshop.enabled('capture')) return;
  const TAG = 'OWCaptureIndicator';
  function log(message) {
    try { Java.use('android.util.Log').i(TAG, String(message)); } catch (_) {}
  }
  try {
    const ActivityThread = Java.use('android.app.ActivityThread');
    const Activity = Java.use('android.app.Activity');
    const LinearLayout = Java.use('android.widget.LinearLayout');
    const LayoutParams = Java.use('android.widget.LinearLayout$LayoutParams');
    const CircleImage = Java.use('com.heytap.wearable.launcher.views.CircleImageView2');
    const Settings = Java.use('android.provider.Settings$System');
    const ContentObserver = Java.use('android.database.ContentObserver');
    const LAUNCHER = 'com.heytap.wearable.launcher';
    const SPEC = CAPTURE_SPECS[detectProfile()] || CAPTURE_SPECS.ow2;
    const PHASE = 'codex_capture_phase', ENABLED = 'codex_capture_enabled';
    let topRowId = 0, appIconId = 0;
    function resolveIds(res) {
      if (!res) return;
      if (!topRowId) {
        const id = res.getIdentifier(SPEC.indicator.topRowName, 'id', LAUNCHER);
        topRowId = id > 0 ? id : SPEC.indicator.topRowFallback;
      }
      if (!appIconId) {
        const id = res.getIdentifier(SPEC.indicator.appIconName, 'id', LAUNCHER);
        appIconId = id > 0 ? id : SPEC.indicator.appIconFallback;
      }
    }
    try { resolveIds(ActivityThread.currentApplication().getResources()); } catch (_) {}
    let decor = null, row = null, icon = null, resolver = null, observer = null;

    // $isSameObject is a Frida wrapper primitive present on every wrapper (concrete or
    // interface); .equals() on an interface-typed wrapper (e.g. View.getParent()) can be
    // unresolved on this launcher's bridge. Identity is also the correct semantics here.
    function same(a, b) { return a !== null && b !== null && a.$isSameObject(b); }
    function field(object, name) {
      let cls = object.getClass();
      while (cls !== null) {
        try {
          const found = cls.getDeclaredField(name);
          found.setAccessible(true);
          return found.get(object);
        } catch (_) { cls = cls.getSuperclass(); }
      }
      throw new Error('missing field ' + name);
    }
    function render() {
      if (icon === null || resolver === null) return;
      try {
        const phase = String(Settings.getString.overload('android.content.ContentResolver', 'java.lang.String')
          .call(Settings, resolver, PHASE));
        const enabled = Settings.getInt.overload('android.content.ContentResolver', 'java.lang.String', 'int')
          .call(Settings, resolver, ENABLED, 0) === 1;
        // Starting has no confirmed native recorder yet. Stopping is still saving this session.
        const visibility = enabled && (phase === 'recording' || phase === 'stopping') ? 0 : 8;
        if (icon.getVisibility() !== visibility) {
          icon.setVisibility(visibility);
          log(visibility === 0 ? 'visible phase=' + phase : 'hidden phase=' + phase);
        }
      } catch (error) {
        icon.setVisibility(8);
        log('state read failed: ' + error);
      }
    }
    const PhaseObserver = Java.registerClass({
      name: 'dev.codex.owornate.CaptureIndicatorObserver',
      superClass: ContentObserver,
      methods: {
        $init: { returnType: 'void', argumentTypes: ['android.os.Handler'],
          implementation: function (handler) { this.$super.$init(handler); } },
        onChange: { returnType: 'void', argumentTypes: ['boolean'],
          implementation: function (_selfChange) { render(); } }
      }
    });
    function detachRow() {
      if (observer !== null && resolver !== null) {
        try { resolver.unregisterContentObserver(observer); } catch (error) { log('unregister: ' + error); }
      }
      observer = null; resolver = null;
      if (icon !== null && row !== null) {
        try { row.removeView(icon); } catch (error) { log('detach: ' + error); }
      }
      icon = null; row = null;
    }
    function attach() {
      if (decor === null) return;
      try { resolveIds(decor.getResources()); } catch (_) {}
      if (!topRowId) { detachRow(); return; }
      const found = decor.findViewById(topRowId);
      // `.class.isInstance(...)` throws TypeError:not a function on this launcher's Java
      // bridge; a guarded Java.cast is the portable instanceof test (and gives us the row).
      let foundRow = null;
      if (found !== null) { try { foundRow = Java.cast(found, LinearLayout); } catch (_) { foundRow = null; } }
      if (foundRow === null) { detachRow(); return; }
      if (same(row, found) && icon !== null && same(icon.getParent(), row)) return;
      detachRow();
      row = Java.retain(foundRow);
      const context = row.getContext();
      const nativeIcon = appIconId ? row.findViewById(appIconId) : null;
      let params;
      let nativeParams = null;
      if (nativeIcon !== null) {
        try { nativeParams = Java.cast(nativeIcon.getLayoutParams(), LayoutParams); } catch (_) { nativeParams = null; }
      }
      if (nativeParams !== null) {
        params = LayoutParams.$new.overload('android.widget.LinearLayout$LayoutParams')
          .call(LayoutParams, nativeParams);
      } else {
        const resources = row.getResources();
        function dimension(name) {
          const id = resources.getIdentifier(name, 'dimen', 'com.heytap.wearable.launcher');
          if (id === 0) throw new Error('missing native dimension ' + name);
          return resources.getDimensionPixelSize(id);
        }
        params = LayoutParams.$new(dimension('hint_status_width'), dimension('hint_status_height'));
        const margin = dimension('hint_margin');
        params.setMarginStart(margin); params.setMarginEnd(margin);
      }
      const image = SPEC.indicator.circleViewCtorArgs === 2
        ? CircleImage.$new.overload('android.content.Context', 'android.util.AttributeSet').call(CircleImage, context, null)
        : CircleImage.$new(context);
      const drawable = Java.use('android.graphics.drawable.GradientDrawable').$new();
      drawable.setShape(1); // OVAL: red recording dot with a white outline at native 16dp size.
      drawable.setColor(0xFFFF4D4F | 0);
      const density = Number(row.getResources().getDisplayMetrics().density.value);
      drawable.setStroke(Math.max(1, Math.round(density)), 0xFFFFFFFF | 0);
      image.setImageDrawable(drawable);
      image.setScaleType(Java.use('android.widget.ImageView$ScaleType').FIT_XY.value);
      // Frida won't coerce a bare JS string to the CharSequence overload on this
      // launcher's View; wrap it explicitly. Decorative only (a11y label).
      image.setContentDescription.overload('java.lang.CharSequence')
        .call(image, Java.use('java.lang.String').$new('正在录屏'));
      image.setFocusable(false); image.setClickable(false); image.setVisibility(8);
      icon = Java.retain(image);
      // Append without changing the positions or touch handling of QQ or native hints.
      row.addView(icon, params);
      resolver = Java.retain(context.getContentResolver());
      observer = Java.retain(PhaseObserver.$new(Java.use('android.os.Handler').$new(
        Java.use('android.os.Looper').getMainLooper())));
      resolver.registerContentObserver.overload('android.net.Uri', 'boolean', 'android.database.ContentObserver')
        .call(resolver, Settings.getUriFor(PHASE), false, observer);
      resolver.registerContentObserver.overload('android.net.Uri', 'boolean', 'android.database.ContentObserver')
        .call(resolver, Settings.getUriFor(ENABLED), false, observer);
      render();
      log('attached native hint row');
    }
    const LayoutListener = Java.registerClass({
      name: 'dev.codex.owornate.CaptureIndicatorLayout',
      implements: [Java.use('android.view.ViewTreeObserver$OnGlobalLayoutListener')],
      methods: { onGlobalLayout: function () {
        try { attach(); } catch (error) { log('layout: ' + error); }
      } }
    });
    const layouts = LayoutListener.$new();
    function unwatch() {
      if (decor !== null) {
        try {
          const tree = decor.getViewTreeObserver();
          if (tree.isAlive()) tree.removeOnGlobalLayoutListener(layouts);
        } catch (error) { log('unwatch: ' + error); }
      }
      detachRow(); decor = null;
    }
    function watch(activity) {
      try {
        const window = activity.getWindow();
        if (window === null) return;
        const next = window.getDecorView();
        if (!same(decor, next)) {
          unwatch();
          decor = Java.retain(next);
          decor.getViewTreeObserver().addOnGlobalLayoutListener(layouts);
        }
        // The watch-face row may be inflated after the Activity resumes.
        attach();
      } catch (error) { log('watch: ' + error); }
    }
    const sdkInt = (function () {
      try { return Number(Java.use('android.os.Build$VERSION').SDK_INT.value); } catch (_) { return 0; }
    })();
    const lifecycleMethods = {
      onActivityCreated: function (_activity, _state) {},
      onActivityStarted: function (activity) { watch(activity); },
      onActivityResumed: function (activity) { watch(activity); },
      onActivityPaused: function (_activity) {},
      onActivityStopped: function (_activity) {},
      onActivitySaveInstanceState: function (_activity, _state) {},
      onActivityDestroyed: function (activity) {
        const window = activity.getWindow();
        if (window !== null && same(decor, window.getDecorView())) unwatch();
      }
    };
    if (sdkInt >= 29) {
      ['onActivityPreCreated', 'onActivityPostCreated', 'onActivityPreSaveInstanceState', 'onActivityPostSaveInstanceState'].forEach(function (name) {
        lifecycleMethods[name] = { returnType: 'void', argumentTypes: ['android.app.Activity', 'android.os.Bundle'], implementation: function (_a, _b) {} };
      });
      ['onActivityPreStarted', 'onActivityPostStarted', 'onActivityPreResumed', 'onActivityPostResumed',
       'onActivityPrePaused', 'onActivityPostPaused', 'onActivityPreStopped', 'onActivityPostStopped',
       'onActivityPreDestroyed', 'onActivityPostDestroyed'].forEach(function (name) {
        lifecycleMethods[name] = { returnType: 'void', argumentTypes: ['android.app.Activity'], implementation: function (_a) {} };
      });
    }
    const Lifecycle = Java.registerClass({
      name: 'dev.codex.owornate.CaptureIndicatorLifecycle',
      implements: [Java.use('android.app.Application$ActivityLifecycleCallbacks')],
      methods: lifecycleMethods
    });
    Java.scheduleOnMainThread(function () {
      try {
        ActivityThread.currentApplication().registerActivityLifecycleCallbacks(Lifecycle.$new());
        const thread = ActivityThread.currentActivityThread();
        const activities = Java.cast(field(thread, 'mActivities'), Java.use('java.util.Map'));
        const records = activities.values().iterator();
        while (records.hasNext()) watch(Java.cast(field(records.next(), 'activity'), Activity));
        log('native indicator ready');
      } catch (error) { if (globalThis.__watchWorkshop) globalThis.__watchWorkshop.report('capture', error); log('startup: ' + error); }
    });
  } catch (error) { if (globalThis.__watchWorkshop) globalThis.__watchWorkshop.report('capture', error); log('indicator unavailable: ' + error); }
});
})();
