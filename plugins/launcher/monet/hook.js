// launcher-v1: Monet entry. Public host API is globalThis.__watchWorkshop.
(function () {
  const THEME_JAR = '/data/local/tmp/watchworkshop-runtime/theme.jar';
  function detectProfile() {
    if (globalThis.__owTestProfile) return String(globalThis.__owTestProfile);
    try {
      return String(Java.use('android.os.Build').MODEL.value) === 'OWW211' ? 'ow3p' : 'ow2';
    } catch (_) {
      return 'ow2';
    }
  }
  const SPECS = {
    ow2: {
      classes: { panel: 'e.e.c.b.u.h.G', presenter: 'e.e.c.b.u.e.b' },
      features: {
        useJavaChoose: true,
        hookRenderList: true,
        useInitViewBus: false,
        hookRefreshPages: false,
        hookDetails: true,
        walkWindowManager: false
      }
    },
    ow3p: {
      classes: { panel: 'm5.h', presenter: 'i5.b' },
      features: {
        useJavaChoose: false,
        hookRenderList: false,
        useInitViewBus: true,
        hookRefreshPages: true,
        hookDetails: false,
        walkWindowManager: true
      }
    }
  };
  function installThemeNow(Java, runtime) {
      if (!runtime.enabled('monet')) return;
      const Log = Java.use('android.util.Log');
      const SPEC = SPECS[detectProfile()] || SPECS.ow2;
      const G = Java.use(SPEC.classes.panel);
      const Presenter = Java.use(SPEC.classes.presenter);
      const View = Java.use('android.view.View');
      const Thread = Java.use('android.app.ActivityThread');
      const File = Java.use('java.io.File');
      const app = Thread.currentApplication();
      let theme = null;

      function report(error) {
        runtime.report('theme', error);
      }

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
        throw new Error('Missing field ' + name);
      }

      function deleteTree(file) {
        if (!file || !file.exists()) return;
        if (file.isDirectory()) {
          const children = file.listFiles();
          if (children) {
            for (let i = 0; i < children.length; i++) deleteTree(children[i]);
          }
        }
        file.delete();
      }

      function ensure() {
        if (!runtime.enabled('monet')) throw new Error('Monet is disabled');
        if (theme) return theme;
        const jar = File.$new(THEME_JAR);
        const tag = 'watchworkshop-monet-v6-' + jar.length() + '-' + jar.lastModified();
        const codeCache = app.getCodeCacheDir();
        const cache = File.$new(codeCache, tag);
        if (!cache.exists()) {
          const entries = typeof codeCache.listFiles === 'function' ? codeCache.listFiles() : null;
          if (entries) {
            for (let i = 0; i < entries.length; i++) {
              const name = String(entries[i].getName());
              if (name === 'watchworkshop-monet-v6' || name.indexOf('watchworkshop-monet-v6-') === 0) {
                deleteTree(entries[i]);
              }
            }
          }
          if (!cache.mkdir()) throw new Error('Cannot create code cache');
        }
        const loader = Java.use('dalvik.system.DexClassLoader').$new(
          THEME_JAR, cache.getAbsolutePath(), null, app.getClassLoader()
        );
        const candidate = Java.ClassFactory.get(loader).use('dev.codex.watchtheme.ControlTheme');
        candidate.start(app);
        // ControlTheme restores persisted mode/seed/corners itself, including fixed mode.
        theme = candidate;
        return theme;
      }

      function bind(g) {
        const kept = Java.retain(g);
        Java.scheduleOnMainThread(function () {
          try {
            const bridge = ensure();
            const id = app.getResources().getIdentifier('status_bar', 'id', app.getPackageName());
            const rootView = kept.findViewById.overload('int').call(kept, id);
            if (rootView) bridge.bind(Java.cast(rootView, View));
          } catch (error) {
            report(error);
          } finally {
            kept.$dispose();
          }
        });
      }

      let found = 0;
      if (SPEC.features.useJavaChoose) {
        Java.choose(SPEC.classes.panel, {
          onMatch: function (g) { if (found++ === 0) bind(g); },
          onComplete: function () {}
        });
      }

      if (SPEC.features.hookRenderList) {
        const render = G.a.overload('java.util.concurrent.CopyOnWriteArrayList');
        render.implementation = function (list) {
          const result = render.call(this, list);
          try { bind(this); } catch (error) { report(error); }
          return result;
        };
      }
      if (!SPEC.features.useInitViewBus) {
        const init = G.initView.overload('android.view.View');
        init.implementation = function (view) {
          const result = init.call(this, view);
          try { bind(this); } catch (error) { report(error); }
          return result;
        };
      } else {
        let registry = globalThis.__ow3pControlHooks;
        if (!registry) {
          registry = { initViewInstalled: false, initViewListeners: [] };
          globalThis.__ow3pControlHooks = registry;
        }
        registry.initViewListeners.push(function () {
          try { bind(this); } catch (error) { report(error); }
        });
        if (!registry.initViewInstalled) {
          registry.initViewInstalled = true;
          const init = G.initView.overload('android.view.View');
          init.implementation = function (view) {
            const result = init.call(this, view);
            const listeners = registry.initViewListeners;
            for (let i = 0; i < listeners.length; i++) {
              try { listeners[i].call(this, view); } catch (error) { report(error); }
            }
            return result;
          };
        }
      }
      if (SPEC.features.hookRefreshPages) {
        const refreshPages = G.k.overload();
        refreshPages.implementation = function () {
          const result = refreshPages.call(this);
          try { bind(this); } catch (error) { report(error); }
          return result;
        };
      }
      if (SPEC.features.hookDetails) {
        const details = Presenter.a.overload('android.view.View');
        details.implementation = function (view) {
          let bridge = null;
          try {
            bridge = ensure();
            bridge.beginDetails();
          } catch (error) {
            report(error);
          }
          try {
            const result = details.call(this, view);
            try {
              if (bridge) {
                const data = field(this, 'f');
                if (data) {
                  const rootView = field(data, 'a');
                  if (rootView) bridge.bindDetails(Java.cast(rootView, View));
                }
              }
            } catch (error) {
              report(error);
            }
            return result;
          } finally {
            if (bridge) bridge.endDetails();
          }
        };
      }

      Java.scheduleOnMainThread(function () {
        try {
          ensure();
          if (SPEC.features.walkWindowManager) {
            const ViewGroup = Java.use('android.view.ViewGroup');
            const wmg = Java.use('android.view.WindowManagerGlobal').getInstance();
            const views = Java.cast(field(wmg, 'mViews'), Java.use('java.util.ArrayList'));
            const queue = [];
            for (let i = 0; i < views.size(); i++) queue.push(views.get(i));
            while (queue.length) {
              const v = queue.shift();
              if (String(v.getClass().getName()) === SPEC.classes.panel) {
                bind(Java.cast(v, G));
                break;
              }
              if (ViewGroup.class.isInstance(v)) {
                const vg = Java.cast(v, ViewGroup);
                for (let j = 0; j < vg.getChildCount(); j++) queue.push(vg.getChildAt(j));
              }
            }
          }
        } catch (error) { report(error); }
      });
      if (typeof rpc !== 'undefined') {
        rpc.exports = Object.assign(rpc.exports || {}, {
          status: function () {
            return new Promise(function (resolve) {
              if (!runtime.enabled('monet')) {
                resolve({ enabled: false });
                return;
              }
              Java.scheduleOnMainThread(function () {
                try { resolve(JSON.parse(String(ensure().status()))); }
                catch (error) { resolve({ error: String(error) }); }
              });
            });
          }
        });
      }
      try { Log.i('WatchWorkshopRuntime', 'Monet initialized'); } catch (_) {}
  }


  Java.perform(function () {
    const runtime = globalThis.__watchWorkshop;
    if (!runtime) return;
    try { installThemeNow(Java, runtime); } catch (error) { runtime.report('theme', error); }
  });
})();
