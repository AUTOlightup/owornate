(function () {
  'use strict';

  var homePage = document.getElementById('home');
  var advancedPage = document.getElementById('advancedPage');
  var clientsPage = document.getElementById('clientsPage');
  var stateCard = document.getElementById('state');
  var stateTitle = document.getElementById('stateTitle');
  var stateDetail = document.getElementById('stateDetail');
  var messageBox = document.getElementById('message');
  var toggleApBtn = document.getElementById('toggleApBtn');
  var openClients = document.getElementById('openClients');
  var clientsSub = document.getElementById('clientsSub');
  var clientsSummary = document.getElementById('clientsSummary');
  var clientsList = document.getElementById('clientsList');
  var clientsEmpty = document.getElementById('clientsEmpty');
  var ssidInput = document.getElementById('ssidInput');
  var passInput = document.getElementById('passInput');
  var togglePassBtn = document.getElementById('togglePassBtn');
  var showIndicator = document.getElementById('showIndicator');
  var openAdvanced = document.getElementById('openAdvanced');
  var advancedSub = document.getElementById('advancedSub');
  var keepAwake = document.getElementById('keepAwake');
  var presetBtns = document.querySelectorAll('.preset-btn');

  var currentCfg = {
    schema: 1,
    ssid: 'OW2-Hotspot',
    password: 'ow2hotspot',
    channel: 6,
    wifiMode: 'n',
    dnsMode: 'auto',
    keepAwake: true,
    idleMinutes: 10,
    minBattery: 20,
    maxTempC: 42,
    showIndicator: true
  };
  var SNAP_KEY = 'ow_hotspot_snap_v1';
  var lastSavedCfg = Object.assign({}, currentCfg);
  var currentState = null;
  var currentPage = 'home';
  var busy = false;
  var saving = false;
  var saveAgain = false;
  var saveTimer = null;
  var msgClearTimer = null;
  var pollTimer = null;
  var stateInFlight = null;
  var lastConfirmedEnabled = null;

  function showMsg(text, tone, autoClearMs) {
    if (msgClearTimer !== null) {
      clearTimeout(msgClearTimer);
      msgClearTimer = null;
    }
    if (!text) {
      messageBox.hidden = true;
      messageBox.textContent = '';
      messageBox.className = 'ow-note';
      return;
    }
    messageBox.textContent = text;
    messageBox.className = 'ow-note' + (tone ? ' ' + tone : '');
    messageBox.hidden = false;
    if (autoClearMs && autoClearMs > 0) {
      msgClearTimer = setTimeout(function () {
        msgClearTimer = null;
        if (!saving && !busy) {
          messageBox.hidden = true;
          messageBox.textContent = '';
          messageBox.className = 'ow-note';
        }
      }, autoClearMs);
    }
  }

  function showPage(page) {
    currentPage = page === 'advanced' ? 'advanced' : (page === 'clients' ? 'clients' : 'home');
    homePage.hidden = currentPage !== 'home';
    advancedPage.hidden = currentPage !== 'advanced';
    clientsPage.hidden = currentPage !== 'clients';
    updateAdvancedSub();
    schedulePoll();
  }

  function updateAdvancedSub() {
    var protOn = currentCfg.idleMinutes > 0 || currentCfg.minBattery > 0 || currentCfg.maxTempC > 0;
    advancedSub.textContent = 'CH' + currentCfg.channel + ' · 11' + currentCfg.wifiMode +
      (protOn ? ' · 保护开' : '');
  }

  function formatBytes(n) {
    if (!n || n < 1024) return (n || 0) + ' B';
    if (n < 1048576) return (n / 1024).toFixed(1) + ' KB';
    return (n / 1048576).toFixed(1) + ' MB';
  }

  function stopReasonText(reason) {
    if (reason === 'idle') return '已因无设备连接自动关闭';
    if (reason === 'low_battery') return '已因电量过低自动关闭';
    if (reason === 'overheat') return '已因电池温度过高自动关闭';
    if (reason === 'no_uplink') return '已因移动网络断开自动关闭';
    if (reason === 'process_exited') return '热点进程异常退出';
    return '';
  }

  function updateToggleDisabled() {
    toggleApBtn.disabled = busy || saving || !(currentState && currentState.enabled);
  }

  function setDisabledAll(disabled) {
    var i;
    toggleApBtn.disabled = disabled || saving || !(currentState && currentState.enabled);
    ssidInput.disabled = disabled;
    passInput.disabled = disabled;
    togglePassBtn.disabled = disabled;
    showIndicator.disabled = disabled;
    openAdvanced.disabled = disabled;
    keepAwake.disabled = disabled;
    for (i = 0; i < presetBtns.length; i++) {
      presetBtns[i].disabled = disabled;
    }
  }

  function syncFormFromCfg() {
    var i, btn, k, v;
    ssidInput.value = currentCfg.ssid;
    passInput.value = currentCfg.password;
    showIndicator.checked = !!currentCfg.showIndicator;
    keepAwake.checked = !!currentCfg.keepAwake;
    for (i = 0; i < presetBtns.length; i++) {
      btn = presetBtns[i];
      k = btn.getAttribute('data-key');
      v = btn.getAttribute('data-val');
      if (String(currentCfg[k]) === v) {
        btn.classList.add('selected');
      } else {
        btn.classList.remove('selected');
      }
    }
    updateAdvancedSub();
  }

  function renderClients(st) {
    var i, item, nameEl, metaEl, clients = (st && st.apActive && st.clients) ? st.clients : [];
    while (clientsList.firstChild) {
      clientsList.removeChild(clientsList.firstChild);
    }
    if (!st || !st.apActive) {
      clientsSub.textContent = '热点未开启';
      clientsSummary.textContent = '';
      clientsEmpty.textContent = '热点未开启';
      clientsEmpty.hidden = false;
      return;
    }
    clientsSub.textContent = st.staCount > 0 ? (st.staCount + ' 台已连接') : '暂无连接';
    clientsSummary.textContent = '共 ' + st.staCount + ' 台 · ↑' + formatBytes(st.txBytes) + ' ↓' + formatBytes(st.rxBytes);
    if (!clients.length) {
      clientsEmpty.textContent = '暂无设备连接';
      clientsEmpty.hidden = false;
      return;
    }
    clientsEmpty.hidden = true;
    for (i = 0; i < clients.length; i++) {
      item = document.createElement('div');
      item.className = 'client-item';
      nameEl = document.createElement('span');
      nameEl.className = 'client-name';
      nameEl.textContent = clients[i].name || clients[i].ip;
      metaEl = document.createElement('span');
      metaEl.className = 'client-meta';
      metaEl.textContent = clients[i].ip + (clients[i].mac ? ' · ' + clients[i].mac : '');
      item.appendChild(nameEl);
      item.appendChild(metaEl);
      clientsList.appendChild(item);
    }
  }

  function saveSnapshot() {
    try {
      localStorage.setItem(SNAP_KEY, JSON.stringify({ cfg: currentCfg, state: currentState }));
    } catch (_) {}
  }

  function loadSnapshot() {
    try {
      var raw = localStorage.getItem(SNAP_KEY);
      if (!raw) return;
      var snap = JSON.parse(raw);
      if (snap && snap.cfg) {
        mergeCfg(snap.cfg);
        lastSavedCfg = Object.assign({}, currentCfg);
        syncFormFromCfg();
      }
      if (snap && snap.state) renderState(snap.state, true);
    } catch (_) {}
  }

  function renderState(st, fromCache) {
    var tempC, reason;
    currentState = st;
    tempC = (st.tempDeciC / 10).toFixed(1);
    if (!st.enabled) {
      stateCard.classList.remove('active');
      stateTitle.textContent = '插件未启用';
      stateDetail.textContent = '打开右上开关启用';
      toggleApBtn.textContent = '开启热点';
    } else if (st.apActive) {
      stateCard.classList.add('active');
      stateTitle.textContent = '运行中 · ' + st.staCount + ' 台';
      stateDetail.textContent = '↑' + formatBytes(st.txBytes) + ' ↓' + formatBytes(st.rxBytes) + ' · ' + tempC + '°C';
      toggleApBtn.textContent = '关闭热点';
    } else {
      stateCard.classList.remove('active');
      stateTitle.textContent = '热点已关闭';
      stateDetail.textContent = '电量 ' + st.batteryPct + '% · ' + tempC + '°C';
      toggleApBtn.textContent = '开启热点';
    }
    updateToggleDisabled();

    renderClients(st);
    if (!fromCache) {
      saveSnapshot();
      if (st.lastError) {
        showMsg(st.lastError, 'danger', 0);
      } else {
        reason = stopReasonText(st.lastStopReason);
        if (reason) showMsg(reason, 'warning', 0);
      }
      schedulePoll();
    }
  }

  function schedulePoll() {
    if (pollTimer !== null) {
      clearTimeout(pollTimer);
      pollTimer = null;
    }
    if (document.hidden) return;
    var interval = (currentState && currentState.apActive) || currentPage === 'clients' ? 3000 : 5000;
    pollTimer = setTimeout(function () {
      pollTimer = null;
      if (!busy && !saving) refreshState();
      else schedulePoll();
    }, interval);
  }

  function refreshState() {
    if (stateInFlight) return stateInFlight;
    stateInFlight = window.owo.invoke('state').then(function (st) {
      renderState(st, false);
      return st;
    }).catch(function (err) {
      showMsg(err && err.message ? err.message : String(err), 'danger', 0);
    }).then(function (res) {
      stateInFlight = null;
      return res;
    });
    return stateInFlight;
  }

  function mergeCfg(raw) {
    if (!raw || typeof raw !== 'object') return;
    if (typeof raw.ssid === 'string' && raw.ssid) currentCfg.ssid = raw.ssid;
    if (typeof raw.password === 'string' && raw.password) currentCfg.password = raw.password;
    if (typeof raw.channel === 'number') currentCfg.channel = raw.channel;
    if (typeof raw.wifiMode === 'string') currentCfg.wifiMode = raw.wifiMode;
    if (typeof raw.dnsMode === 'string') currentCfg.dnsMode = raw.dnsMode;
    if (typeof raw.keepAwake === 'boolean') currentCfg.keepAwake = raw.keepAwake;
    if (typeof raw.idleMinutes === 'number') currentCfg.idleMinutes = raw.idleMinutes;
    if (typeof raw.minBattery === 'number') currentCfg.minBattery = raw.minBattery;
    if (typeof raw.maxTempC === 'number') currentCfg.maxTempC = raw.maxTempC;
    if (typeof raw.showIndicator === 'boolean') currentCfg.showIndicator = raw.showIndicator;
  }

  function validateCredentials(ssid, pass) {
    if (!ssid || ssid.length > 32) return '热点名称需为 1-32 个字符';
    if (/[\\"`$]/.test(ssid)) return '热点名称不能包含 \\ " ` $';
    if (pass.length < 8 || pass.length > 63) return '密码需为 8-63 位';
    if (/[\s\\"`$]/.test(pass)) return '密码不能包含空格或 \\ " ` $';
    return '';
  }

  function needsRadioRestart() {
    if (!currentState || !currentState.apActive) return false;
    return currentCfg.ssid !== lastSavedCfg.ssid ||
      currentCfg.password !== lastSavedCfg.password ||
      currentCfg.channel !== lastSavedCfg.channel ||
      currentCfg.wifiMode !== lastSavedCfg.wifiMode ||
      currentCfg.dnsMode !== lastSavedCfg.dnsMode;
  }

  function scheduleSave(delayMs) {
    if (saveTimer !== null) {
      clearTimeout(saveTimer);
      saveTimer = null;
    }
    saveTimer = setTimeout(function () {
      saveTimer = null;
      flushSave();
    }, delayMs);
  }

  function flushSave() {
    var ssid = ssidInput.value.trim();
    var pass = passInput.value;
    var errText = validateCredentials(ssid, pass);
    if (errText) {
      showMsg(errText, 'warning', 0);
      return;
    }
    if (saving || busy) {
      saveAgain = true;
      return;
    }
    currentCfg.ssid = ssid;
    currentCfg.password = pass;
    currentCfg.showIndicator = !!showIndicator.checked;
    currentCfg.keepAwake = !!keepAwake.checked;

    saving = true;
    updateToggleDisabled();
    var restart = needsRadioRestart();
    showMsg(restart ? '正在重启热点以应用…' : '保存中…', '', 0);

    window.owo.config.save(currentCfg).then(function (saved) {
      mergeCfg(saved);
      lastSavedCfg = Object.assign({}, currentCfg);
      syncFormFromCfg();
      showMsg('已保存', 'success', 1800);
      if (restart) return refreshState();
    }).catch(function (err) {
      showMsg('保存失败：' + (err && err.message ? err.message : String(err)), 'danger', 0);
      return window.owo.config.get().then(function (oldCfg) {
        mergeCfg(oldCfg);
        lastSavedCfg = Object.assign({}, currentCfg);
        syncFormFromCfg();
      }).catch(function () {});
    }).then(function () {
      saving = false;
      updateToggleDisabled();
      if (saveAgain) {
        saveAgain = false;
        flushSave();
      }
    });
  }

  function bindEvents() {
    var i;
    for (i = 0; i < presetBtns.length; i++) {
      presetBtns[i].addEventListener('click', function (ev) {
        var btn = ev.currentTarget;
        var k = btn.getAttribute('data-key');
        var v = btn.getAttribute('data-val');
        if (k === 'channel' || k === 'idleMinutes' || k === 'minBattery' || k === 'maxTempC') {
          currentCfg[k] = parseInt(v, 10);
        } else {
          currentCfg[k] = v;
        }
        syncFormFromCfg();
        scheduleSave(350);
      });
    }

    showIndicator.addEventListener('change', function () {
      currentCfg.showIndicator = !!showIndicator.checked;
      scheduleSave(200);
    });

    keepAwake.addEventListener('change', function () {
      currentCfg.keepAwake = !!keepAwake.checked;
      scheduleSave(200);
    });

    function onTextInput() {
      var ssid = ssidInput.value.trim();
      var pass = passInput.value;
      var errText = validateCredentials(ssid, pass);
      if (errText) {
        showMsg(errText, 'warning', 0);
        return;
      }
      if (ssid !== currentCfg.ssid || pass !== currentCfg.password) {
        currentCfg.ssid = ssid;
        currentCfg.password = pass;
        scheduleSave(1200);
      }
    }

    function onTextCommit() {
      var ssid = ssidInput.value.trim();
      var pass = passInput.value;
      var errText = validateCredentials(ssid, pass);
      if (errText) {
        showMsg(errText, 'warning', 0);
        return;
      }
      if (ssid !== lastSavedCfg.ssid || pass !== lastSavedCfg.password) {
        currentCfg.ssid = ssid;
        currentCfg.password = pass;
        scheduleSave(150);
      }
    }

    ssidInput.addEventListener('input', onTextInput);
    passInput.addEventListener('input', onTextInput);
    ssidInput.addEventListener('change', onTextCommit);
    passInput.addEventListener('change', onTextCommit);
    ssidInput.addEventListener('blur', onTextCommit);
    passInput.addEventListener('blur', onTextCommit);
    ssidInput.addEventListener('keydown', function (ev) { if (ev.key === 'Enter') ev.target.blur(); });
    passInput.addEventListener('keydown', function (ev) { if (ev.key === 'Enter') ev.target.blur(); });

    togglePassBtn.addEventListener('click', function () {
      if (passInput.type === 'password') {
        passInput.type = 'text';
        togglePassBtn.textContent = '隐藏';
      } else {
        passInput.type = 'password';
        togglePassBtn.textContent = '显示';
      }
    });

      openClients.addEventListener('click', function () {
      history.pushState({ page: 'clients' }, '');
      showPage('clients');
      window.scrollTo(0, 0);
    });

    openAdvanced.addEventListener('click', function () {
      history.pushState({ page: 'advanced' }, '');
      showPage('advanced');
      window.scrollTo(0, 0);
    });

    window.addEventListener('popstate', function (ev) {
      showPage((ev.state && ev.state.page) ? ev.state.page : 'home');
    });

    toggleApBtn.addEventListener('click', function () {
      var op;
      if (busy || saving || !currentState || !currentState.enabled) return;
      busy = true;
      setDisabledAll(true);
      showMsg(currentState.apActive ? '正在关闭热点…' : '正在开启热点…', '', 0);
      op = currentState.apActive ? 'stop_ap' : 'start_ap';
      window.owo.invoke(op).then(function (st) {
        renderState(st);
        if (!st.lastError && !st.lastStopReason) showMsg('', '', 0);
      }).catch(function (err) {
        showMsg(err && err.message ? err.message : String(err), 'danger', 0);
      }).then(function () {
        busy = false;
        setDisabledAll(false);
      });
    });

    document.addEventListener('visibilitychange', function () {
      if (!document.hidden && !busy && !saving) refreshState();
      schedulePoll();
    });
  }

  loadSnapshot();
  window.owo.ready.then(function () {
    bindEvents();
    var cfgP = window.owo.config.get().then(function (cfg) {
      mergeCfg(cfg);
      lastSavedCfg = Object.assign({}, currentCfg);
      syncFormFromCfg();
      setDisabledAll(false);
      saveSnapshot();
    });
    var stateP = refreshState();
    return Promise.all([cfgP, stateP]);
  }).catch(function (err) {
    showMsg(err && err.message ? err.message : String(err), 'danger', 0);
  });

  window.owo.on('status', function (st) {
    if (st && st.confirmed && st.enabled !== lastConfirmedEnabled) {
      lastConfirmedEnabled = st.enabled;
      if (!busy && !saving) refreshState();
    }
  });
})();
