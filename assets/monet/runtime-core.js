// WatchWorkshop self-owned Launcher runtime coordinator. Feature code is loaded from imported launcher-v1 packages.
// OPPO Watch2 OW20W1_11_A.92 only. No NFC, WatchHide, QQ or global View hooks.
(function (root, factory) {
  'use strict';
  const api = factory();
  if (typeof module === 'object' && module && module.exports) module.exports = api;
  root.WatchWorkshopRuntimeBase = api;
  if (root.Java) api.install(root.Java);
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  const MARKER_PATH = '/data/user_de/0/com.heytap.wearable.launcher/files/watchworkshop-runtime.json';
  const EXTENSIONS_SETTING = 'owornate_launcher_plugins';
  const FLAGS = Object.freeze({
    monet: 'codex_monet_enabled',
    widgets: 'codex_widgets_enabled',
    capture: 'codex_capture_enabled'
  });

  function message(error) {
    if (error && error.message) return String(error.message);
    return String(error);
  }

  function writeMarker(Java, marker) {
    const File = Java.use('java.io.File');
    const FileOutputStream = Java.use('java.io.FileOutputStream');
    const StringClass = Java.use('java.lang.String');
    const out = FileOutputStream.$new(File.$new(MARKER_PATH));
    try {
      out.write(StringClass.$new(JSON.stringify(marker)).getBytes('UTF-8'));
    } finally {
      out.close();
    }
  }

  function writeBootstrapFailure(Java, error) {
    let pid = 0;
    try { pid = Number(Java.use('android.os.Process').myPid()); } catch (_) {}
    const marker = {
      version: 2,
      pid: pid,
      error: 'bootstrap: ' + message(error),
      monet: false,
      widgets: false,
      capture: false,
      extensions: {}
    };
    try { writeMarker(Java, marker); } catch (_) {}
  }

  function create(Java, app) {
    const Log = Java.use('android.util.Log');
    const Settings = Java.use('android.provider.Settings$System');
    const resolver = app.getContentResolver();
    const flags = { monet: false, widgets: false, capture: false };
    const extensions = Object.create(null);
    const registered = Object.create(null);
    const errors = [];
    let committed = false;

    function log(error) {
      try { Log.e('WatchWorkshopRuntime', message(error)); } catch (_) {}
    }

    function record(scope, error) {
      const text = String(scope) + ': ' + message(error);
      if (errors.indexOf(text) < 0) errors.push(text);
      log(error);
    }

    function readFlag(scope) {
      try {
        return Settings.getInt
          .overload('android.content.ContentResolver', 'java.lang.String', 'int')
          .call(Settings, resolver, FLAGS[scope], 0) === 1;
      } catch (error) {
        record('bootstrap', FLAGS[scope] + ': ' + message(error));
        return false;
      }
    }

    flags.monet = readFlag('monet');
    flags.widgets = readFlag('widgets');
    flags.capture = readFlag('capture');
    try {
      const raw = Settings.getString
        .overload('android.content.ContentResolver', 'java.lang.String')
        .call(Settings, resolver, EXTENSIONS_SETTING);
      const declared = raw === null ? {} : JSON.parse(String(raw));
      if (!declared || Array.isArray(declared) || typeof declared !== 'object') {
        throw new Error('invalid Launcher plugin mask');
      }
      Object.keys(declared).forEach(id => {
        if (id.length > 80 || !/^[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9_-]*[a-z0-9])?)+$/.test(id)
            || ['dev.owornate.monet', 'dev.owornate.widgets', 'dev.owornate.capture',
              'monet.disabled', 'widgets.disabled', 'capture.disabled'].indexOf(id) >= 0
            || typeof declared[id] !== 'boolean') throw new Error('invalid Launcher plugin mask entry');
        extensions[id] = declared[id];
      });
    } catch (error) { record('bootstrap', error); }

    function marker() {
      let pid = 0;
      try { pid = Number(Java.use('android.os.Process').myPid()); } catch (error) {
        record('bootstrap', 'pid: ' + message(error));
      }
      return {
        version: 2,
        pid: pid,
        error: errors.join('; '),
        monet: !!flags.monet,
        widgets: !!flags.widgets,
        capture: !!flags.capture,
        extensions: Object.assign({}, extensions)
      };
    }

    function write() {
      try {
        writeMarker(Java, marker());
        return true;
      } catch (error) {
        log(error);
        return false;
      }
    }

    return {
      path: MARKER_PATH,
      flags: flags,
      enabled(scope) { return !!flags[scope]; },
      report(scope, error) {
        record(scope, error);
        if (committed) write();
      },
      register(id, factory) {
        if (!Object.prototype.hasOwnProperty.call(extensions, id) || registered[id]) {
          record(id, 'undeclared or duplicate Launcher plugin');
          return;
        }
        registered[id] = true;
        if (!extensions[id]) return;
        try {
          factory(Object.freeze({
            id: id,
            context: app,
            report(error) {
              record(id, error);
              if (committed) write();
            }
          }));
        } catch (error) { record(id, error); }
      },
      commit() {
        Object.keys(extensions).forEach(id => {
          if (!registered[id]) record(id, 'Launcher plugin did not register');
        });
        committed = true;
        return write();
      },
      marker
    };
  }

  function createControlTiles(Java) {
    const TAG = 'OWControlTiles';
    const LAUNCHER = 'com.heytap.wearable.launcher';
    const PANEL_CLASS = 'com.heytap.wearable.launcher.statusbar.view.StatusPanelView';
    const PAGE2_CLASS = 'e.e.c.b.u.h.J';
    const PAGE2_CAPACITY = 7;
    const EXTRA_PAGE_CAPACITY = 9;

    const entries = Object.create(null);
    const instances = Object.create(null);
    const extraPages = [];
    let placements = Object.create(null);
    let bootstrapped = false;
    let syncing = false;
    let syncQueued = false;
    let currentPanel = null;
    let page2Attached = null;
    let cachedTheme = null;
    let lastPageCount = 2;

    let ActivityThread, Activity, View, ViewGroup, Integer, ArrayList;
    let Page, PagerAdapterImpl, ViewPager, PageIndicator;
    let pageLayoutListener = null;

    function log(msg) {
      try { Java.use('android.util.Log').i(TAG, String(msg)); } catch (_) {}
    }

    function same(a, b) {
      if (a === null || b === null) return false;
      return typeof a.$isSameObject === 'function' ? a.$isSameObject(b) : a === b;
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

    function tileId(tile) {
      return Java.cast(field(tile, 'a'), Integer).intValue();
    }

    function rebindTheme(panel) {
      try {
        const id = panel.getResources().getIdentifier('status_bar', 'id', LAUNCHER);
        if (!id) return;
        const raw = panel.findViewById.overload('int').call(panel, id);
        if (raw === null) return;
        const root = Java.cast(raw, View);
        if (cachedTheme === null) {
          const THEME_JAR = '/data/local/tmp/watchworkshop-runtime' + '/theme.jar';
          const loaders = Java.enumerateClassLoadersSync();
          for (let i = 0; i < loaders.length; i++) {
            if (String(loaders[i]).indexOf(THEME_JAR) < 0) continue;
            cachedTheme = Java.ClassFactory.get(loaders[i]).use('dev.codex.watchtheme.ControlTheme');
            break;
          }
        }
        if (cachedTheme !== null) cachedTheme.bind(root);
      } catch (_) {}
    }

    function refreshPager(control, pages) {
      const pager = Java.cast(field(control, 'h'), ViewPager);
      const indicator = Java.cast(field(control, 'e'), PageIndicator);
      let cur = Number(pager.getCurrentItem());
      if (cur >= pages.size()) cur = pages.size() - 1;
      if (cur < 0) cur = 0;
      pager.setAdapter(null);
      for (let i = 0; i < pages.size(); i++) {
        const p = Java.cast(pages.get(i), View);
        const parent = p.getParent();
        if (parent !== null) {
          try { Java.cast(parent, ViewGroup).removeView(p); } catch (_) {}
        }
      }
      const adapter = PagerAdapterImpl.$new.overload('java.util.ArrayList').call(PagerAdapterImpl, pages);
      setField(control, 'i', adapter);
      pager.setAdapter(adapter);
      pager.setOffscreenPageLimit(Math.max(1, pages.size() - 1));
      pager.setCurrentItem(cur);
      indicator.a.overload('int', 'boolean').call(indicator, pages.size(), false);
      indicator.setCurrentPosition(cur);
    }

    function isExtraPage(page) {
      for (let i = 0; i < extraPages.length; i++) {
        if (same(extraPages[i], page)) return true;
      }
      return false;
    }

    function dropExtraPage(page) {
      for (let i = extraPages.length - 1; i >= 0; i--) {
        if (same(extraPages[i], page)) extraPages.splice(i, 1);
      }
    }

    function syncNow() {
      if (syncing || currentPanel === null) return;
      syncing = true;
      try {
        const control = field(currentPanel, 'b');
        if (control === null) return;
        const pages = Java.cast(field(control, 'd'), ArrayList);
        if (pages === null || pages.size() < 2) return;
        const page2 = Java.cast(pages.get(1), Page);
        if (String(page2.getClass().getName()) !== PAGE2_CLASS) return;

        const managedSet = Object.create(null);
        Object.keys(entries).forEach(k => { managedSet[k] = true; });
        Object.keys(instances).forEach(k => { managedSet[k] = true; });

        const active = [];
        Object.keys(entries).forEach(k => {
          const entry = entries[k];
          let enabled = false;
          try { enabled = !!entry.isEnabled(); } catch (err) { log('isEnabled ' + entry.id + ': ' + err); }
          if (enabled) active.push(entry);
        });
        active.sort((a, b) => (a.order - b.order) || (a.id - b.id));

        function countUnmanaged(page) {
          const list = Java.cast(field(page, 'h'), ArrayList);
          let count = 0;
          for (let i = 0; i < list.size(); i++) {
            try { if (!managedSet[tileId(list.get(i))]) count++; } catch (_) { count++; }
          }
          return count;
        }

        const desiredPage = Object.create(null);
        let idx = 0;
        const slotsOnPage2 = Math.max(0, PAGE2_CAPACITY - countUnmanaged(page2));
        for (let s = 0; s < slotsOnPage2 && idx < active.length; s++, idx++) {
          desiredPage[active[idx].id] = 1;
        }
        let pageCursor = 2;
        while (idx < active.length) {
          const existingUnmanaged = pageCursor < pages.size()
            ? countUnmanaged(Java.cast(pages.get(pageCursor), Page))
            : 0;
          const cap = Math.max(0, EXTRA_PAGE_CAPACITY - existingUnmanaged);
          for (let s = 0; s < cap && idx < active.length; s++, idx++) {
            desiredPage[active[idx].id] = pageCursor;
          }
          pageCursor++;
        }

        let maxAssigned = 1;
        Object.keys(desiredPage).forEach(k => {
          if (desiredPage[k] > maxAssigned) maxAssigned = desiredPage[k];
        });
        const neededPages = Math.max(2, maxAssigned + 1);

        let changed = false;
        let pagerDirty = false;
        const touched = Object.create(null);

        for (let p = 1; p < pages.size(); p++) {
          const page = Java.cast(pages.get(p), Page);
          const list = Java.cast(field(page, 'h'), ArrayList);
          for (let i = list.size() - 1; i >= 0; i--) {
            const tile = list.get(i);
            let id;
            try { id = tileId(tile); } catch (_) { continue; }
            if (!managedSet[id] || desiredPage[id] === p) continue;
            page.removeView(Java.cast(field(tile, 'd'), View));
            list.remove(i);
            changed = true;
            touched[p] = page;
          }
        }

        while (pages.size() < neededPages) {
          const newPage = Java.retain(
            Page.$new.overload('android.content.Context', 'android.util.AttributeSet', 'int')
              .call(Page, currentPanel.getContext(), null, 0)
          );
          pages.add(newPage);
          extraPages.push(newPage);
          pagerDirty = true;
        }

        for (let i = 0; i < active.length; i++) {
          const entry = active[i];
          const targetIdx = desiredPage[entry.id];
          const targetPage = Java.cast(pages.get(targetIdx), Page);
          const targetList = Java.cast(field(targetPage, 'h'), ArrayList);

          let tile = null;
          for (let j = 0; j < targetList.size(); j++) {
            const candidate = targetList.get(j);
            try { if (tileId(candidate) === entry.id) { tile = candidate; break; } } catch (_) {}
          }
          if (tile === null) {
            tile = instances[entry.id] || Java.retain(entry.create(currentPanel.getContext()));
            instances[entry.id] = tile;
            targetList.add(tile);
            const content = Java.cast(field(tile, 'd'), View);
            const oldParent = content.getParent();
            if (oldParent !== null) {
              try { Java.cast(oldParent, ViewGroup).removeView(content); } catch (_) {}
            }
            targetPage.addView(content);
            changed = true;
            touched[targetIdx] = targetPage;
          } else {
            const content = Java.cast(field(tile, 'd'), View);
            if (content.getParent() === null) {
              targetPage.addView(content);
              changed = true;
              touched[targetIdx] = targetPage;
            }
          }
          if (entry.refresh) {
            try { entry.refresh(instances[entry.id] || tile); } catch (err) { log('refresh ' + entry.id + ': ' + err); }
          }
        }

        while (pages.size() > 2) {
          const lastIdx = pages.size() - 1;
          const last = Java.cast(pages.get(lastIdx), Page);
          if (!isExtraPage(last)) break;
          if (Java.cast(field(last, 'h'), ArrayList).size() !== 0) break;
          pages.remove(lastIdx);
          dropExtraPage(last);
          pagerDirty = true;
        }

        Object.keys(instances).forEach(k => {
          if (!entries[k]) delete instances[k];
        });

        try {
          const adapter = field(control, 'i');
          if (adapter !== null && Number(field(adapter, 'a')) !== pages.size()) pagerDirty = true;
        } catch (_) {}

        if (pagerDirty) refreshPager(control, pages);
        if (changed || pagerDirty) {
          page2.requestLayout();
          Object.keys(touched).forEach(k => {
            touched[k].requestLayout();
            touched[k].invalidate();
          });
          rebindTheme(currentPanel);
        }
        lastPageCount = pages.size();
        placements = desiredPage;
        Object.keys(entries).forEach(k => {
          if (entries[k].onSync) {
            try { entries[k].onSync(); } catch (_) {}
          }
        });
      } catch (err) {
        log('syncNow: ' + err);
      } finally {
        syncing = false;
      }
    }

    function scheduleSync() {
      if (syncQueued) return;
      syncQueued = true;
      Java.scheduleOnMainThread(function () {
        syncQueued = false;
        syncNow();
      });
    }

    function bindPanel(panel) {
      if (panel === null || panel === undefined) return;
      if (currentPanel === null || !same(currentPanel, panel)) {
        currentPanel = Java.retain(panel);
      }
      try {
        const control = field(currentPanel, 'b');
        if (control !== null) {
          const pages = Java.cast(field(control, 'd'), ArrayList);
          if (pages !== null && pages.size() >= 2) {
            const page = Java.cast(pages.get(1), View);
            if (page2Attached === null || !same(page2Attached, page)) {
              if (page2Attached !== null && pageLayoutListener !== null) {
                try { page2Attached.removeOnLayoutChangeListener(pageLayoutListener); } catch (_) {}
              }
              page2Attached = Java.retain(page);
              if (pageLayoutListener !== null) page2Attached.addOnLayoutChangeListener(pageLayoutListener);
            }
          }
        }
      } catch (err) {
        log('bindPanel: ' + err);
      }
      syncNow();
    }

    function walkForPanel(rootView) {
      if (rootView === null || rootView === undefined) return;
      const queue = [rootView];
      while (queue.length) {
        const v = queue.shift();
        if (String(v.getClass().getName()) === PANEL_CLASS) {
          bindPanel(v);
          return;
        }
        if (ViewGroup.class.isInstance(v)) {
          const vg = Java.cast(v, ViewGroup);
          for (let j = 0; j < vg.getChildCount(); j++) queue.push(vg.getChildAt(j));
        }
      }
    }

    function ensureBootstrapped() {
      if (bootstrapped) return;
      bootstrapped = true;
      try {
        ActivityThread = Java.use('android.app.ActivityThread');
        Activity = Java.use('android.app.Activity');
        View = Java.use('android.view.View');
        ViewGroup = Java.use('android.view.ViewGroup');
        Integer = Java.use('java.lang.Integer');
        ArrayList = Java.use('java.util.ArrayList');
        Page = Java.use('e.e.c.b.u.h.H');
        PagerAdapterImpl = Java.use('e.e.c.b.u.h.I');
        ViewPager = Java.use('androidx.viewpager.widget.ViewPager');
        PageIndicator = Java.use('com.heytap.wearable.support.widget.pageindicator.HeyPageIndicator');

        const OnLayoutChangeListener = Java.use('android.view.View$OnLayoutChangeListener');
        const LayoutListener = Java.registerClass({
          name: 'dev.owornate.runtime.ControlTilesLayoutListener',
          implements: [OnLayoutChangeListener],
          methods: {
            onLayoutChange: function () { scheduleSync(); }
          }
        });
        pageLayoutListener = LayoutListener.$new();

        const app = ActivityThread.currentApplication();
        if (app !== null) {
          const Lifecycle = Java.registerClass({
            name: 'dev.owornate.runtime.ControlTilesLifecycle',
            implements: [Java.use('android.app.Application$ActivityLifecycleCallbacks')],
            methods: {
              onActivityCreated: function (_a, _b) {},
              onActivityStarted: function (a) {
                try { const w = a.getWindow(); if (w !== null) walkForPanel(w.getDecorView()); } catch (_) {}
              },
              onActivityResumed: function (a) {
                try { const w = a.getWindow(); if (w !== null) walkForPanel(w.getDecorView()); } catch (_) {}
              },
              onActivityPaused: function (_a) {},
              onActivityStopped: function (_a) {},
              onActivitySaveInstanceState: function (_a, _b) {},
              onActivityDestroyed: function (_a) {}
            }
          });
          app.registerActivityLifecycleCallbacks(Lifecycle.$new());
        }

        const wmg = Java.use('android.view.WindowManagerGlobal').getInstance();
        const views = Java.cast(field(wmg, 'mViews'), ArrayList);
        for (let i = 0; i < views.size(); i++) walkForPanel(views.get(i));

        try {
          const Windows = Java.use('e.e.c.b.A.a.f');
          const winMgr = Windows.e.overload().call(Windows);
          if (winMgr !== null) walkForPanel(field(winMgr, 'c'));
        } catch (_) {}

        try {
          const Panel = Java.use(PANEL_CLASS);
          const origAttach = Panel.onAttachedToWindow.overload();
          origAttach.implementation = function () {
            const res = origAttach.call(this);
            try { bindPanel(this); } catch (err) { log('attach bind: ' + err); }
            return res;
          };
        } catch (err) {
          log('attach hook: ' + err);
        }

        const thread = ActivityThread.currentActivityThread();
        const activities = Java.cast(field(thread, 'mActivities'), Java.use('java.util.Map'));
        const it = activities.values().iterator();
        while (it.hasNext()) {
          const act = Java.cast(field(it.next(), 'activity'), Activity);
          const win = act.getWindow();
          if (win !== null) walkForPanel(win.getDecorView());
        }
      } catch (err) {
        log('bootstrap: ' + err);
      }
    }

    return Object.freeze({
      version: 1,
      register(spec) {
        if (!spec || typeof spec.id !== 'number' || typeof spec.create !== 'function') {
          throw new Error('invalid control tile spec');
        }
        const id = spec.id | 0;
        entries[id] = {
          id: id,
          order: typeof spec.order === 'number' ? spec.order : 1000,
          create: spec.create,
          isEnabled: typeof spec.isEnabled === 'function' ? spec.isEnabled : function () { return true; },
          refresh: typeof spec.refresh === 'function' ? spec.refresh : null,
          onSync: typeof spec.onSync === 'function' ? spec.onSync : null
        };
        ensureBootstrapped();
        scheduleSync();
      },
      unregister(id) {
        delete entries[id | 0];
        scheduleSync();
      },
      sync() {
        scheduleSync();
      },
      bindPanel(panel) {
        ensureBootstrapped();
        bindPanel(panel);
      },
      snapshot() {
        return {
          ready: currentPanel !== null,
          pageCount: lastPageCount,
          placements: Object.assign({}, placements)
        };
      }
    });
  }

  function install(Java) {
    const root = typeof globalThis !== 'undefined' ? globalThis : this;
    Java.perform(function () {
      let runtime;
      try {
        const Thread = Java.use('android.app.ActivityThread');
        runtime = create(Java, Thread.currentApplication());
        root.__watchWorkshop = runtime;
        root.__owControlTiles = createControlTiles(Java);
      } catch (error) {
        writeBootstrapFailure(Java, error);
        return;
      }
    });
  }

  return {
    MARKER_PATH: MARKER_PATH,
    EXTENSIONS_SETTING: EXTENSIONS_SETTING,
    FLAGS: FLAGS,
    create: create,
    createControlTiles: createControlTiles,
    install: install,
    writeBootstrapFailure: writeBootstrapFailure,
    writeMarker: writeMarker
  };
});
