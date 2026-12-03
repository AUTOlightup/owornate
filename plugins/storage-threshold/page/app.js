// WebView 83 compatible page script for dev.owornate.storage-threshold.
(function () {
  'use strict';

  function byId(id) { return document.getElementById(id); }

  var presetButtons = Array.prototype.slice.call(document.querySelectorAll('.preset-btn'));
  var controls = presetButtons.concat([
    byId('minusBtn'),
    byId('plusBtn'),
    byId('thresholdInput'),
    byId('suppressPopup'),
    byId('saveBtn'),
    byId('refreshBtn')
  ]);

  var currentEnabled = false;

  function setControlsDisabled(disabled) {
    controls.forEach(function (el) { el.disabled = disabled; });
  }

  function showMessage(text, tone) {
    var box = byId('message');
    if (!text) {
      box.hidden = true;
      box.textContent = '';
      box.className = 'ow-note';
      return;
    }
    box.textContent = text;
    box.className = 'ow-note' + (tone ? ' ' + tone : '');
    box.hidden = false;
  }

  function formatMib(kib) {
    if (typeof kib !== 'number' || isNaN(kib)) return '--';
    return Math.round(kib / 1024) + ' MiB';
  }

  function highlightPreset(mb) {
    presetButtons.forEach(function (btn) {
      var match = Number(btn.getAttribute('data-mb')) === mb;
      btn.className = match ? 'preset-btn selected' : 'preset-btn';
      btn.setAttribute('aria-pressed', match ? 'true' : 'false');
    });
  }

  function setThresholdValue(mb) {
    var clamped = Math.max(0, Math.min(500, Math.round(mb)));
    byId('thresholdInput').value = String(clamped);
    highlightPreset(clamped);
  }

  function renderState(status, liveState) {
    var card = byId('state');
    var title = byId('stateTitle');
    var detail = byId('stateDetail');
    currentEnabled = !!(status && status.enabled);

    if (status && !status.confirmed) {
      card.className = 'state';
      title.textContent = status.busy ? '正在读取状态…' : '状态未确认';
      detail.textContent = status.error ? String(status.error) : '';
      return;
    }

    if (!currentEnabled) {
      card.className = 'state';
      title.textContent = '未启用';
      if (liveState) {
        detail.textContent = '当前系统阈值 ' + formatMib(liveState.effectiveLowKib) +
          ' · 剩余 ' + formatMib(liveState.usableKib) +
          ' · 可装约 ' + formatMib(liveState.allocatableKib);
      } else {
        detail.textContent = '可用页头开关启用';
      }
      return;
    }

    card.className = 'state active';
    if (liveState) {
      title.textContent = liveState.thresholdMb === 0
        ? '已屏蔽（0 MiB）'
        : ('当前阈值 ' + liveState.thresholdMb + ' MiB');
      detail.textContent = '剩余 ' + formatMib(liveState.usableKib) +
        ' · 可装约 ' + formatMib(liveState.allocatableKib) +
        (liveState.hookLive ? ' · SystemUI 已生效' : ' · SystemUI 未就绪');
    } else {
      title.textContent = '已启用';
      detail.textContent = '';
    }
  }

  function applyConfigToUi(cfg) {
    var mb = (cfg && typeof cfg.thresholdMb === 'number' && !isNaN(cfg.thresholdMb))
      ? cfg.thresholdMb : 20;
    setThresholdValue(mb);
    byId('suppressPopup').checked = !!(cfg && cfg.suppressPopup === true);
  }

  function refreshAll(statusOverride) {
    return Promise.all([
      statusOverride ? Promise.resolve(statusOverride) : owo.status(),
      owo.invoke('state').catch(function () { return null; })
    ]).then(function (res) {
      renderState(res[0], res[1]);
    });
  }

  owo.ready.then(function () {
    owo.on('status', function (nextStatus) {
      refreshAll(nextStatus).catch(function () {});
    });
    return Promise.all([
      owo.status(),
      owo.config.get(),
      owo.invoke('state').catch(function () { return null; })
    ]);
  }).then(function (results) {
    applyConfigToUi(results[1]);
    renderState(results[0], results[2]);
    setControlsDisabled(false);
  }).catch(function (err) {
    showMessage(err && err.message ? err.message : String(err), 'warning');
  });

  presetButtons.forEach(function (btn) {
    btn.addEventListener('click', function () {
      setThresholdValue(Number(btn.getAttribute('data-mb')));
      showMessage('');
    });
  });

  byId('minusBtn').addEventListener('click', function () {
    var cur = parseInt(byId('thresholdInput').value, 10);
    setThresholdValue((isNaN(cur) ? 20 : cur) - 10);
    showMessage('');
  });

  byId('plusBtn').addEventListener('click', function () {
    var cur = parseInt(byId('thresholdInput').value, 10);
    setThresholdValue((isNaN(cur) ? 20 : cur) + 10);
    showMessage('');
  });

  byId('thresholdInput').addEventListener('input', function () {
    var val = parseInt(byId('thresholdInput').value, 10);
    highlightPreset(isNaN(val) ? -1 : val);
  });

  byId('saveBtn').addEventListener('click', function () {
    var raw = byId('thresholdInput').value.trim();
    if (!/^\d+$/.test(raw)) {
      showMessage('请输入 0 到 500 之间的整数（MiB）', 'warning');
      return;
    }
    var mb = parseInt(raw, 10);
    if (mb < 0 || mb > 500) {
      showMessage('阈值范围限制为 0 到 500 MiB', 'warning');
      return;
    }
    setThresholdValue(mb);
    setControlsDisabled(true);
    owo.config.save({
      schema: 1,
      thresholdMb: mb,
      suppressPopup: byId('suppressPopup').checked
    }).then(function (saved) {
      applyConfigToUi(saved);
      return refreshAll(null);
    }).then(function () {
      showMessage(
        currentEnabled ? '配置已保存并生效' : '配置已保存，启用插件后生效',
        'success'
      );
    }).catch(function (err) {
      showMessage(err && err.message ? err.message : String(err), 'warning');
    }).then(function () {
      setControlsDisabled(false);
    });
  });

  byId('refreshBtn').addEventListener('click', function () {
    setControlsDisabled(true);
    refreshAll(null).then(function () {
      showMessage('空间状态已刷新', 'success');
    }).catch(function (err) {
      showMessage(err && err.message ? err.message : String(err), 'warning');
    }).then(function () {
      setControlsDisabled(false);
    });
  });
})();
