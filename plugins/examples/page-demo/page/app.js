// app-v1 example page. External text (app names, results) is only ever set through textContent.
(function () {
  'use strict';
  var byId = function (id) { return document.getElementById(id); };
  var config = {};
  var apps = [];

  function note(element, text, tone) {
    element.textContent = text;
    element.className = 'ow-note' + (tone ? ' ' + tone : '');
    element.hidden = false;
  }

  function fail(error) {
    note(byId('result'), error && error.message ? error.message : String(error), 'warning');
  }

  function showStatus(status) {
    if (!status.confirmed) {
      var text = status.busy ? '正在读取状态…' : '状态未确认' + (status.error ? '：' + status.error : '');
      note(byId('status'), text, status.error ? 'warning' : '');
    } else {
      note(byId('status'), status.enabled ? '插件已启用' : '插件已停用，可用页头开关启用',
          status.enabled ? 'success' : '');
    }
  }

  function renderApps() {
    var list = byId('appList');
    while (list.firstChild) list.removeChild(list.firstChild);
    var shown = apps.filter(function (app) { return config.showSystem === true || !app.system; });
    byId('appsHint').textContent = shown.length + ' 个应用' + (config.showSystem === true ? '（含系统应用）' : '');
    shown.forEach(function (app) {
      var row = document.createElement('div');
      row.className = 'ow-row';
      var icon = document.createElement('img');
      icon.src = owo.iconUrl(app.package);
      icon.alt = '';
      var main = document.createElement('span');
      main.className = 'ow-row-main';
      var title = document.createElement('span');
      title.className = 'ow-row-title';
      title.textContent = app.label;
      var sub = document.createElement('span');
      sub.className = 'ow-row-sub';
      sub.textContent = app.package;
      main.appendChild(title);
      main.appendChild(sub);
      row.appendChild(icon);
      row.appendChild(main);
      list.appendChild(row);
    });
  }

  // In-page subpages use history so the manager's back gesture returns here first.
  // Entering a subpage starts at its top; going back keeps the restored position.
  function route() {
    var inApps = !!(history.state && history.state.page === 'apps');
    byId('home').hidden = inApps;
    byId('appsPage').hidden = !inApps;
    if (inApps) {
      renderApps();
      window.scrollTo(0, 0);
    }
  }

  owo.ready.then(function () {
    owo.on('status', showStatus);
    return Promise.all([owo.status(), owo.config.get(), owo.apps()]);
  }).then(function (results) {
    showStatus(results[0]);
    config = results[1];
    byId('showSystem').checked = config.showSystem === true;
    byId('greeting').value = typeof config.greeting === 'string' ? config.greeting : '';
    apps = results[2];
    byId('appsSub').textContent = apps.length + ' 个有桌面入口的应用';
    ['showSystem', 'greeting', 'save', 'ping', 'count', 'apps'].forEach(function (id) {
      byId(id).disabled = false;
    });
  }).catch(fail);

  byId('save').addEventListener('click', function () {
    var next = { showSystem: byId('showSystem').checked, greeting: byId('greeting').value };
    byId('save').disabled = true;
    owo.config.save(next).then(function (saved) {
      config = saved;
      note(byId('result'), '配置已保存', 'success');
    }, fail).then(function () { byId('save').disabled = false; });
  });

  ['ping', 'count'].forEach(function (name) {
    byId(name).addEventListener('click', function () {
      byId(name).disabled = true;
      owo.invoke(name).then(function (result) {
        note(byId('result'), JSON.stringify(result), 'success');
      }, fail).then(function () { byId(name).disabled = false; });
    });
  });

  byId('apps').addEventListener('click', function () {
    history.pushState({ page: 'apps' }, '');
    route();
  });
  byId('manage').addEventListener('click', function () { owo.openManagement().catch(fail); });
  window.addEventListener('popstate', route);
})();
