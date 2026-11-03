// OWOrnate app-v1 page bridge. Served by the manager at /__owo/bridge.js.
// The manager hands this page one MessagePort; every call names a fixed capability.
(function () {
  'use strict';
  if (window.owo) return;

  var HANDSHAKE = 'owornate-bridge-v1';
  var port = null;
  var nextId = 1;
  var pending = new Map();
  var queue = [];
  var listeners = { status: [] };
  var settleReady;
  var ready = new Promise(function (resolve, reject) {
    settleReady = { resolve: resolve, reject: reject };
  });

  function attach(next) {
    if (port) {
      // The host replaced the channel (a new document load); old replies never arrive.
      pending.forEach(function (entry) { entry.reject(new Error('页面连接已重置，请重试')); });
      pending.clear();
      try { port.close(); } catch (ignored) {}
    }
    port = next;
    port.onmessage = receive;
    var waiting = queue;
    queue = [];
    waiting.forEach(send);
  }

  window.addEventListener('message', function (event) {
    if (event.data !== HANDSHAKE || !event.ports || event.ports.length !== 1) return;
    var first = port === null;
    attach(event.ports[0]);
    if (first) request('info').then(settleReady.resolve, settleReady.reject);
  });

  function receive(event) {
    var message;
    try { message = JSON.parse(event.data); } catch (ignored) { return; }
    if (!message || typeof message !== 'object') return;
    if (typeof message.event === 'string') {
      (listeners[message.event] || []).slice().forEach(function (listener) {
        try { listener(message.data); } catch (error) { setTimeout(function () { throw error; }); }
      });
      return;
    }
    var entry = pending.get(message.id);
    if (!entry) return;
    pending.delete(message.id);
    if (message.ok === true) entry.resolve(message.result);
    else entry.reject(new Error(typeof message.error === 'string' ? message.error : '页面请求失败'));
  }

  function send(item) {
    port.postMessage(JSON.stringify(item));
  }

  function request(method, args) {
    return new Promise(function (resolve, reject) {
      var id = nextId++;
      var item = { id: id, method: method, args: args || {} };
      pending.set(id, { resolve: resolve, reject: reject });
      if (port) send(item);
      else queue.push(item);
    });
  }

  var owo = Object.freeze({
    ready: ready,
    status: function () { return request('status'); },
    config: Object.freeze({
      get: function () { return request('config.get'); },
      save: function (config) {
        if (!config || typeof config !== 'object' || Array.isArray(config)) {
          return Promise.reject(new Error('配置必须是对象'));
        }
        return request('config.save', { config: config });
      }
    }),
    apps: function () { return request('apps'); },
    iconUrl: function (packageName) {
      return '/__owo/icon/' + encodeURIComponent(String(packageName)) + '.png';
    },
    invoke: function (operation) { return request('invoke', { operation: String(operation) }); },
    openManagement: function () { return request('openManagement'); },
    on: function (name, listener) {
      if (!listeners[name] || typeof listener !== 'function') throw new Error('不支持的事件');
      listeners[name].push(listener);
      return function () {
        var index = listeners[name].indexOf(listener);
        if (index >= 0) listeners[name].splice(index, 1);
      };
    }
  });
  Object.defineProperty(window, 'owo', { value: owo, enumerable: true });
})();
