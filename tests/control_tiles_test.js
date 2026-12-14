'use strict';
// Tests for the shared Control Center tile bus (globalThis.__owControlTiles) in standalone/runtime-core.js.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const root = path.join(__dirname, '..');
const coreSource = fs.readFileSync(path.join(root, 'standalone', 'runtime-core.js'), 'utf8');

function createHarness() {
  const events = [];
  const classes = new Map();
  const themes = [];

  function makeList(initial = []) {
    return {
      items: initial.slice(),
      size() { return this.items.length; },
      get(i) { return this.items[i]; },
      add(v) { this.items.push(v); },
      remove(idxOrObj) {
        if (typeof idxOrObj === 'number') this.items.splice(idxOrObj, 1);
        else this.items = this.items.filter(x => x !== idxOrObj);
      },
      contains(v) { return this.items.includes(v); }
    };
  }

  function makePage(clsName, initialTiles = []) {
    const page = {
      __cls: clsName,
      parent: null,
      children: initialTiles.map(t => t.d),
      h: makeList(initialTiles),
      getClass() { return { getName: () => clsName }; },
      getParent() { return this.parent; },
      addView(v) {
        if (v.parent && v.parent !== this) v.parent.removeView(v);
        if (!this.children.includes(v)) this.children.push(v);
        v.parent = this;
      },
      removeView(v) {
        this.children = this.children.filter(c => c !== v);
        if (v.parent === this) v.parent = null;
      },
      addOnLayoutChangeListener() {},
      removeOnLayoutChangeListener() {},
      requestLayout() { events.push(['requestLayout', clsName]); },
      invalidate() { events.push(['invalidate', clsName]); }
    };
    initialTiles.forEach(t => { t.d.parent = page; });
    return page;
  }

  function makeUnmanagedTile(id) {
    return {
      a: id,
      d: { parent: null, getParent() { return this.parent; } }
    };
  }

  const page1 = makePage('e.e.c.b.u.h.H', []);
  const page2 = makePage('e.e.c.b.u.h.J', [
    makeUnmanagedTile(10),
    makeUnmanagedTile(1),
    makeUnmanagedTile(0),
    makeUnmanagedTile(7),
    makeUnmanagedTile(13)
  ]);
  const pages = makeList([page1, page2]);

  const pager = {
    current: 0,
    adapter: null,
    limit: 1,
    getCurrentItem() { return this.current; },
    setAdapter(a) { this.adapter = a; events.push(['setAdapter', a ? a.a : null]); },
    setOffscreenPageLimit(n) { this.limit = n; },
    setCurrentItem(i) { this.current = i; }
  };

  const indicator = {
    count: 2,
    pos: 0,
    a: Object.assign(function (n, isInit) {
      this.count = n;
      events.push(['indicator.a', n, isInit]);
    }, { overload: () => indicator.a }),
    setCurrentPosition(p) { this.pos = p; }
  };

  const control = {
    d: pages,
    h: pager,
    e: indicator,
    i: { a: 2 }
  };

  const statusBarRoot = { __cls: 'android.view.View' };
  const panel = {
    __cls: 'com.heytap.wearable.launcher.statusbar.view.StatusPanelView',
    b: control,
    getContext() { return { __ctx: true }; },
    getResources() {
      return { getIdentifier: (n) => (n === 'status_bar' ? 42 : 0) };
    },
    findViewById: Object.assign((id) => (id === 42 ? statusBarRoot : null), {
      overload: () => panel.findViewById
    })
  };

  const PageClass = {
    $new: Object.assign((_ctx, _attrs, _def) => makePage('e.e.c.b.u.h.H', []), {
      overload: () => PageClass.$new
    })
  };
  const AdapterClass = {
    $new: Object.assign((list) => ({ a: list.size(), list }), {
      overload: () => AdapterClass.$new
    })
  };

  classes.set('android.app.ActivityThread', {
    currentApplication: () => ({ registerActivityLifecycleCallbacks() {} }),
    currentActivityThread: () => ({ mActivities: { values: () => ({ iterator: () => ({ hasNext: () => false }) }) } })
  });
  classes.set('android.app.Activity', {});
  classes.set('android.view.View', {});
  classes.set('android.view.ViewGroup', { class: { isInstance: () => false } });
  classes.set('java.lang.Integer', {});
  classes.set('java.util.ArrayList', {});
  classes.set('java.util.Map', {});
  classes.set('e.e.c.b.u.h.H', PageClass);
  classes.set('e.e.c.b.u.h.I', AdapterClass);
  classes.set('androidx.viewpager.widget.ViewPager', {});
  classes.set('com.heytap.wearable.support.widget.pageindicator.HeyPageIndicator', {});
  classes.set('android.view.View$OnLayoutChangeListener', {});
  classes.set('android.app.Application$ActivityLifecycleCallbacks', {});
  classes.set('android.view.WindowManagerGlobal', { getInstance: () => addReflection({ mViews: makeList([panel]) }) });
  classes.set('android.util.Log', { i(_t, m) { events.push(['log', m]); }, e(_t, m) { events.push(['err', m]); } });

  const themeLoader = '/data/local/tmp/watchworkshop-runtime/theme.jar';
  const Java = {
    perform(fn) { fn(); },
    scheduleOnMainThread(fn) { fn(); },
    retain(v) { return v; },
    use(name) { return classes.get(name) || {}; },
    cast(v, type) {
      if (type === classes.get('java.lang.Integer') && typeof v === 'number') return { intValue: () => v };
      return v;
    },
    enumerateClassLoadersSync: () => [themeLoader],
    ClassFactory: {
      get: () => ({
        use: () => ({ bind: (r) => themes.push(r) })
      })
    },
    registerClass(spec) {
      return { $new: () => ({}) };
    }
  };

  // Patch reflection helpers in createControlTiles by exposing fields directly on mock objects.
  const origGetDeclaredField = Object.prototype;
  [panel, control, page1, page2, pager, indicator].forEach(() => {});
  function addReflection(obj) {
    if (!obj || typeof obj !== 'object') return obj;
    obj.getClass = () => ({
      getName: () => obj.__cls || 'Mock',
      getSuperclass: () => null,
      getDeclaredField: (name) => ({
        setAccessible() {},
        get: (target) => {
          if (!(name in target)) throw new Error('missing ' + name);
          return target[name];
        },
        set: (target, val) => { target[name] = val; }
      })
    });
    return obj;
  }
  addReflection(panel);
  addReflection(control);
  addReflection(page1);
  addReflection(page2);
  addReflection(control.i);
  page2.h.items.forEach(addReflection);
  const origPageNew = PageClass.$new;
  PageClass.$new = Object.assign((ctx, a, d) => addReflection(origPageNew(ctx, a, d)), {
    overload: () => PageClass.$new
  });
  const origAdapterNew = AdapterClass.$new;
  AdapterClass.$new = Object.assign((list) => addReflection(origAdapterNew(list)), {
    overload: () => AdapterClass.$new
  });

  const sandbox = { globalThis: {} };
  sandbox.globalThis = sandbox;
  vm.runInNewContext(coreSource, sandbox);
  const bus = sandbox.WatchWorkshopRuntimeBase.createControlTiles(Java);

  function makeManagedTile(id) {
    return addReflection({
      a: id,
      d: addReflection({ parent: null, getParent() { return this.parent; } }),
      refreshed: 0
    });
  }

  return { bus, page2, pages, pager, indicator, events, themes, makeManagedTile, makeUnmanagedTile, addReflection };
}

// Test 1: Page 2 has 5 unmanaged tiles -> 1 registered tile goes to Page 2.
{
  const h = createHarness();
  let enabled = true;
  h.bus.register({
    id: 10045,
    order: 100,
    create: () => h.makeManagedTile(10045),
    isEnabled: () => enabled,
    refresh: (t) => { t.refreshed++; }
  });
  let snap = h.bus.snapshot();
  assert.equal(snap.ready, true);
  assert.equal(snap.pageCount, 2);
  assert.equal(snap.placements[10045], 1);
  assert.equal(h.page2.h.size(), 6);
  assert.ok(h.themes.length >= 1, 'theme rebound');

  // Test 2: Capture adds 2 unmanaged tiles to Page 2 (total 7 unmanaged) -> Hotspot migrates to Page 3.
  h.page2.h.add(h.addReflection(h.makeUnmanagedTile(10041)));
  h.page2.h.add(h.addReflection(h.makeUnmanagedTile(10042)));
  h.bus.sync();
  snap = h.bus.snapshot();
  assert.equal(snap.pageCount, 3);
  assert.equal(snap.placements[10045], 2);
  assert.equal(h.page2.h.size(), 7);
  assert.equal(h.pages.get(2).h.size(), 1);
  assert.equal(h.indicator.count, 3);
  assert.ok(h.events.some(e => e[0] === 'indicator.a' && e[1] === 3 && e[2] === false));

  // Test 4: Disable tile -> Page 3 trimmed back to 2 pages.
  enabled = false;
  h.bus.sync();
  snap = h.bus.snapshot();
  assert.equal(snap.pageCount, 2);
  assert.equal(snap.placements[10045], undefined);
  assert.equal(h.indicator.count, 2);
}

// Test 3: 11 managed tiles when Page 2 is full -> 9 on Page 3, 2 on Page 4.
{
  const h = createHarness();
  h.page2.h.add(h.addReflection(h.makeUnmanagedTile(10041)));
  h.page2.h.add(h.addReflection(h.makeUnmanagedTile(10042)));
  for (let i = 0; i < 11; i++) {
    const id = 10100 + i;
    h.bus.register({
      id,
      order: i,
      create: () => h.makeManagedTile(id),
      isEnabled: () => true
    });
  }
  const snap = h.bus.snapshot();
  assert.equal(snap.pageCount, 4);
  assert.equal(h.pages.get(2).h.size(), 9);
  assert.equal(h.pages.get(3).h.size(), 2);
  assert.equal(snap.placements[10100], 2);
  assert.equal(snap.placements[10110], 3);
}

console.log('control_tiles_test: OK (4 cases)');
