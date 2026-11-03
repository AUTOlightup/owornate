'use strict';
// 一键隐藏设置页。外部数据（应用名、包名、格子名）一律经 textContent 渲染。
(function () {
  const DEFAULTS = {
    schema: 1, apps: [], tiles: [], triggerTile: 'nfc', gesture: 'single',
    hideNetworkStatus: true, hideNetworkSettings: true, clearNotificationsOnHide: false
  };
  const GESTURES = [
    ['single', '单击', '替代格子原来的单击'],
    ['double', '双击', '单击仍执行原功能，稍有延迟'],
    ['triple', '三击', '单击仍执行原功能，稍有延迟'],
    ['long', '长按', '替代原来的长按，单击不变']
  ];
  const $ = id => document.getElementById(id);
  const pages = ['home', 'triggerPage', 'appsPage', 'tilesPage'];

  let config = Object.assign({}, DEFAULTS);
  let state = null;
  let managerStatus = null;
  let apps = null;
  let catalog = null;
  let legacy = null;
  let busy = false;
  let saving = false;
  let saveAgain = false;
  let saveTimer = 0;

  function message(text, kind) {
    const box = $('message');
    box.hidden = !text;
    box.textContent = text || '';
    box.className = 'ow-note' + (kind ? ' ' + kind : '');
  }
  function errorText(error) { return error && error.message ? error.message : String(error); }
  function el(tag, cls, text) {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text !== undefined) node.textContent = text;
    return node;
  }
  // WebView 83 (the manager's minimum) has no replaceChildren().
  function clear(node) { while (node.firstChild) node.removeChild(node.firstChild); }
  function row(title, sub, control) {
    const node = el('label', 'ow-row');
    const main = el('span', 'ow-row-main');
    main.appendChild(el('span', 'ow-row-title', title));
    if (sub) main.appendChild(el('span', 'ow-row-sub', sub));
    node.appendChild(main);
    if (control) node.appendChild(control);
    return node;
  }
  function input(type, name, checked, onChange) {
    const box = el('input', type === 'radio' ? 'radio' : 'ow-switch');
    box.type = type;
    if (name) box.name = name;
    box.checked = checked;
    box.addEventListener('change', onChange);
    return box;
  }

  // ---- state -------------------------------------------------------------------------------
  function live() { return !!(state && state.live && state.launcher); }
  function hidden() { return live() && state.launcher.state === 1; }
  function triggerTile() {
    if (config.triggerTile !== 'nfc') return config.triggerTile;
    const nfc = catalog && catalog.find(t => t.nfc);
    return nfc ? nfc.id : null;
  }
  // Tile keys of the A.92 control center; capture tiles carry their action as the key.
  const TILE_NAMES = {
    WifiTile: 'Wi-Fi', MobileTile: '移动数据', BrightnessTile: '亮度', RingerTile: '铃声',
    FindTile: '查找手机', DndTile: '勿扰', VibrateTile: '振动', AirplaneTile: '飞行模式',
    WaterTile: '水', BluetoothTile: '蓝牙', VolumeTile: '音量', ModeExChangeTile: '模式切换',
    NfcTile: 'NFC', SettingTile: '设置', screenshot: '截屏', record: '录屏'
  };
  function tileName(tile) {
    if (tile.nfc) return 'NFC';
    return TILE_NAMES[tile.key] || tile.label || tile.key || '格子 ' + tile.id;
  }
  function legacyMissing() {
    if (!legacy) return 0;
    const trigger = triggerTile();
    return legacy.apps.filter(p => config.apps.indexOf(p) < 0).length
      + legacy.tiles.filter(id => id !== trigger && config.tiles.indexOf(id) < 0).length;
  }
  function renderState() {
    const title = $('stateTitle'), detail = $('stateDetail'), box = $('state');
    let text = '状态未知', sub = '', kind = 'unknown';
    if (managerStatus && managerStatus.enabled === false) {
      text = '已停用'; sub = '用右上开关启用后才能隐藏。';
    } else if (state && state.enabled && !live()) {
      text = '未就绪'; sub = '隐藏组件正在启动或尚未部署。'; kind = 'warning';
    } else if (live()) {
      text = hidden() ? '已隐藏' : '正在显示'; kind = hidden() ? 'hidden' : 'shown';
      if (state.launcher.error) { sub = state.launcher.error; kind = 'warning'; }
      else if (state.launcher.notificationError) { sub = state.launcher.notificationError; kind = 'warning'; }
      else if (!state.launcher.trigger) { sub = '没有找到快捷格子，请检查快捷入口。'; kind = 'warning'; }
    } else if (state === null && managerStatus && managerStatus.error) {
      sub = managerStatus.error;
    }
    title.textContent = text;
    detail.textContent = sub;
    box.className = 'state ' + kind;
    const toggle = $('toggle');
    toggle.textContent = hidden() ? '恢复显示' : '隐藏';
    toggle.disabled = busy || !live();
  }
  function renderSummary() {
    const gesture = GESTURES.find(g => g[0] === config.gesture);
    let tile = 'NFC';
    if (config.triggerTile !== 'nfc') {
      const found = catalog && catalog.find(t => t.id === config.triggerTile);
      tile = found ? tileName(found) : '格子 ' + config.triggerTile;
    }
    $('triggerSub').textContent = tile + ' · ' + (gesture ? gesture[1] : config.gesture);
    $('appsSub').textContent = config.apps.length ? '已选 ' + config.apps.length + ' 个' : '未选择';
    $('tilesSub').textContent = config.tiles.length ? '已选 ' + config.tiles.length + ' 个' : '未选择';
    $('hideNetworkStatus').checked = config.hideNetworkStatus;
    $('hideNetworkSettings').checked = config.hideNetworkSettings;
    $('clearNotificationsOnHide').checked = config.clearNotificationsOnHide;
    $('importLegacy').hidden = !legacyMissing();
    ['openTrigger', 'openApps', 'openTiles', 'hideNetworkStatus', 'hideNetworkSettings', 'clearNotificationsOnHide', 'importLegacy']
      .forEach(id => { $(id).disabled = busy; });
  }
  async function refreshState() {
    try { state = await owo.invoke('state'); }
    catch (error) { state = null; message(errorText(error), 'danger'); }
    renderState();
  }
  async function refreshCatalog() {
    try {
      const result = await owo.invoke('tiles');
      catalog = result.live ? result.tiles : null;
    } catch (_) { catalog = null; }
  }

  async function toggle() {
    if (busy) return;
    busy = true; renderState(); renderSummary();
    message(hidden() ? '正在恢复…' : '正在隐藏…');
    try {
      state = await owo.invoke(hidden() ? 'show' : 'hide');
      message('');
    } catch (error) {
      message(errorText(error), 'danger');
      await refreshState();
    } finally {
      busy = false; renderState(); renderSummary();
    }
  }

  // ---- configuration ---------------------------------------------------------------------
  function normalize(saved) {
    const next = Object.assign({}, DEFAULTS, saved || {});
    next.apps = Array.isArray(next.apps) ? next.apps.slice() : [];
    next.tiles = Array.isArray(next.tiles) ? next.tiles.slice() : [];
    return next;
  }
  function change(mutate) {
    mutate(config);
    renderSummary();
    renderLists();
    clearTimeout(saveTimer);
    saveTimer = setTimeout(save, 500);
  }
  async function save() {
    if (saving) { saveAgain = true; return; }
    saving = true;
    message('保存中…');
    try {
      config = normalize(await owo.config.save(config));
      message('已保存', 'success');
    } catch (error) {
      message('保存失败：' + errorText(error), 'danger');
      try { config = normalize(await owo.config.get()); } catch (_) {}
    } finally {
      saving = false;
      renderSummary(); renderLists();
      if (saveAgain) { saveAgain = false; save(); }
    }
  }
  function toggleIn(list, value, on) {
    const at = list.indexOf(value);
    if (on && at < 0) list.push(value);
    if (!on && at >= 0) list.splice(at, 1);
  }

  // ---- lists -----------------------------------------------------------------------------
  function renderTrigger() {
    const gestures = $('gestureList');
    clear(gestures);
    GESTURES.forEach(g => gestures.appendChild(row(g[1], g[2],
      input('radio', 'gesture', config.gesture === g[0], () => change(c => { c.gesture = g[0]; })))));
    const list = $('triggerList');
    clear(list);
    if (!catalog) {
      $('triggerHint').textContent = '启用并就绪后才能读取实际格子，现在只能使用 NFC。';
      list.appendChild(row('NFC', '默认', input('radio', 'trigger', config.triggerTile === 'nfc',
        () => change(c => { c.triggerTile = 'nfc'; }))));
      return;
    }
    $('triggerHint').textContent = '这个格子始终显示，用来隐藏和恢复。';
    catalog.forEach(tile => {
      const selected = tile.nfc ? config.triggerTile === 'nfc' : config.triggerTile === tile.id;
      list.appendChild(row(tileName(tile), tile.nfc ? '默认' : '', input('radio', 'trigger', selected,
        () => change(c => {
          c.triggerTile = tile.nfc ? 'nfc' : tile.id;
          toggleIn(c.tiles, tile.id, false);
        }))));
    });
  }
  function renderApps() {
    const list = $('appList');
    clear(list);
    if (!apps) return;
    $('appsHint').textContent = '隐藏时从应用列表移除，含 OWOrnate 自身。';
    const counts = {};
    apps.forEach(a => { counts[a.label] = (counts[a.label] || 0) + 1; });
    const known = new Set(apps.map(a => a.package));
    const rows = apps.map(a => ({ package: a.package, label: a.label, system: a.system }));
    // Selected packages that are no longer installed stay visible so they can be removed.
    config.apps.filter(p => !known.has(p)).forEach(p => rows.push({ package: p, label: p, missing: true }));
    rows.forEach(a => {
      const sub = a.missing ? '未安装' : (counts[a.label] > 1 ? a.package : (a.system ? '系统应用' : ''));
      const node = row(a.label, sub, input('checkbox', '', config.apps.indexOf(a.package) >= 0,
        event => change(c => toggleIn(c.apps, a.package, event.target.checked))));
      if (!a.missing) {
        const icon = el('img', 'ow-icon');
        icon.alt = '';
        icon.src = owo.iconUrl(a.package);
        node.insertBefore(icon, node.firstChild);
      }
      list.appendChild(node);
    });
  }
  function renderTiles() {
    const list = $('tileList');
    clear(list);
    const trigger = triggerTile();
    if (!catalog) {
      $('tilesHint').textContent = '启用并就绪后才能读取实际格子。';
      config.tiles.forEach(id => list.appendChild(row('格子 ' + id, '已选', input('checkbox', '', true,
        event => change(c => toggleIn(c.tiles, id, event.target.checked))))));
      return;
    }
    $('tilesHint').textContent = '隐藏时从控制中心移除；快捷入口格子始终显示。';
    catalog.forEach(tile => {
      const isTrigger = tile.id === trigger;
      const box = input('checkbox', '', !isTrigger && config.tiles.indexOf(tile.id) >= 0,
        event => change(c => toggleIn(c.tiles, tile.id, event.target.checked)));
      box.disabled = isTrigger;
      list.appendChild(row(tileName(tile), isTrigger ? '快捷入口' : '', box));
    });
  }
  function renderLists() {
    const page = currentPage();
    if (page === 'triggerPage') renderTrigger();
    if (page === 'appsPage') renderApps();
    if (page === 'tilesPage') renderTiles();
  }

  // ---- navigation ------------------------------------------------------------------------
  // Tracked here so rendering never depends on history.state.
  let current = 'home';
  function currentPage() { return current; }
  function show(page) {
    current = page;
    pages.forEach(id => { $(id).hidden = id !== page; });
    renderSummary();
    renderLists();
  }
  async function open(page) {
    history.pushState({ page: page }, '');
    show(page);
    window.scrollTo(0, 0);
    if (page === 'appsPage' && apps === null) {
      try { apps = await owo.apps(); } catch (error) { $('appsHint').textContent = errorText(error); }
      renderApps();
    }
    if (page === 'triggerPage' || page === 'tilesPage') {
      await refreshCatalog();
      renderLists();
    }
  }
  window.addEventListener('popstate', event => show((event.state && event.state.page) || 'home'));

  $('toggle').addEventListener('click', toggle);
  $('openTrigger').addEventListener('click', () => open('triggerPage'));
  $('openApps').addEventListener('click', () => open('appsPage'));
  $('openTiles').addEventListener('click', () => open('tilesPage'));
  $('hideNetworkStatus').addEventListener('change', e => change(c => { c.hideNetworkStatus = e.target.checked; }));
  $('hideNetworkSettings').addEventListener('change', e => change(c => { c.hideNetworkSettings = e.target.checked; }));
  $('clearNotificationsOnHide').addEventListener('change', e => change(c => { c.clearNotificationsOnHide = e.target.checked; }));
  function applyLegacy(c) {
    const trigger = triggerTile();
    legacy.apps.forEach(p => toggleIn(c.apps, p, true));
    legacy.tiles.forEach(id => { if (id !== trigger) toggleIn(c.tiles, id, true); });
  }
  $('importLegacy').addEventListener('click', () => {
    if (legacy) change(applyLegacy);
  });
  owo.on('status', status => { managerStatus = status; refreshState(); });

  owo.ready.then(async () => {
    try { managerStatus = await owo.status(); } catch (_) {}
    let firstUse = false;
    try {
      const saved = await owo.config.get();
      firstUse = Object.keys(saved).length === 0;
      config = normalize(saved);
    } catch (error) { message(errorText(error), 'danger'); }
    renderSummary();
    await refreshState();
    await refreshCatalog();
    // The first read can race the control center; the summary names the trigger tile from it.
    if (!catalog && config.triggerTile !== 'nfc') { await new Promise(r => setTimeout(r, 800)); await refreshCatalog(); }
    try {
      const found = await owo.invoke('legacy');
      if (found.apps.length || found.tiles.length) legacy = found;
    } catch (_) {}
    // First use on a device that had the old one-key-hide: carry its lists over once.
    if (firstUse && legacy) {
      applyLegacy(config);
      renderSummary();
      await save();
      if (!$('message').classList.contains('danger')) {
        message('已导入旧名单：' + config.apps.length + ' 个应用、' + config.tiles.length + ' 个格子', 'success');
      }
    }
    renderSummary();
    show(currentPage());
  }, error => message(errorText(error), 'danger'));
})();
