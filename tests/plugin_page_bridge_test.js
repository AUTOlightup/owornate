'use strict';
// Drives plugin-page/bridge.js over a real MessageChannel, standing in for the WebView host.
const assert = require('assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

const source = fs.readFileSync(path.join(__dirname, '..', 'plugin-page', 'bridge.js'), 'utf8');
let passed = 0;

function page() {
  const listeners = [];
  const window = {
    addEventListener(type, fn) { if (type === 'message') listeners.push(fn); },
    dispatch(data, ports) { listeners.forEach((fn) => fn({ data, ports })); }
  };
  const context = vm.createContext({ window, Map, Promise, JSON, Object, Error, String, Array,
    setTimeout, encodeURIComponent });
  vm.runInContext(source, context, { filename: 'bridge.js' });
  return { window, owo: window.owo };
}

function host(window) {
  const channel = new MessageChannel();
  const requests = [];
  const inbox = [];
  const takers = [];
  channel.port1.onmessage = (event) => {
    const message = JSON.parse(event.data);
    requests.push(message);
    if (takers.length) takers.shift()(message);
    else inbox.push(message);
  };
  return {
    requests,
    connect() { window.dispatch('owornate-bridge-v1', [channel.port2]); },
    next() {
      return inbox.length ? Promise.resolve(inbox.shift()) : new Promise((resolve) => takers.push(resolve));
    },
    reply(id, result) { channel.port1.postMessage(JSON.stringify({ id, ok: true, result })); },
    fail(id, error) { channel.port1.postMessage(JSON.stringify({ id, ok: false, error })); },
    event(name, data) { channel.port1.postMessage(JSON.stringify({ event: name, data })); },
    close() { channel.port1.close(); }
  };
}

async function test(name, body) {
  await body();
  passed++;
  console.log('PASS ' + name);
}

(async () => {
  await test('calls made before the handshake are queued, ready resolves with info', async () => {
    const { window, owo } = page();
    assert.ok(Object.isFrozen(owo) && Object.isFrozen(owo.config), 'API is frozen');
    const status = owo.status();
    const h = host(window);
    h.connect();
    const first = await h.next();
    const second = await h.next();
    const byMethod = { [first.method]: first, [second.method]: second };
    assert.deepStrictEqual(Object.keys(byMethod).sort(), ['info', 'status']);
    assert.deepStrictEqual(byMethod.status.args, {});
    h.reply(byMethod.info.id, { id: 'dev.example.a', name: 'A', operations: ['ping'] });
    h.reply(byMethod.status.id, { enabled: null, confirmed: false, busy: true, error: '' });
    assert.strictEqual((await owo.ready).id, 'dev.example.a');
    assert.strictEqual((await status).busy, true);
    h.close();
  });

  await test('invoke, config and apps send fixed methods and resolve results', async () => {
    const { window, owo } = page();
    const h = host(window);
    h.connect();
    const info = await h.next();
    h.reply(info.id, { id: 'x' });
    await owo.ready;
    const invoked = owo.invoke('ping');
    const call = await h.next();
    assert.deepStrictEqual([call.method, call.args], ['invoke', { operation: 'ping' }]);
    h.reply(call.id, { pong: true });
    assert.deepStrictEqual(await invoked, { pong: true });

    const saved = owo.config.save({ hidden: ['com.a'], on: true });
    const save = await h.next();
    assert.deepStrictEqual([save.method, save.args], ['config.save', { config: { hidden: ['com.a'], on: true } }]);
    h.reply(save.id, { hidden: ['com.a'], on: true });
    assert.deepStrictEqual(await saved, { hidden: ['com.a'], on: true });

    for (const method of ['config.get', 'apps', 'openManagement']) {
      const pending = method === 'config.get' ? owo.config.get() : method === 'apps' ? owo.apps() : owo.openManagement();
      const request = await h.next();
      assert.strictEqual(request.method, method);
      h.reply(request.id, method === 'apps' ? [] : {});
      await pending;
    }
    assert.strictEqual(h.requests.length, 6, 'one message per call');
    h.close();
  });

  await test('host errors reject with the message; invalid config never leaves the page', async () => {
    const { window, owo } = page();
    const h = host(window);
    h.connect();
    const info = await h.next();
    h.reply(info.id, {});
    const pending = owo.invoke('nope');
    const call = await h.next();
    h.fail(call.id, '插件没有声明此操作');
    await assert.rejects(pending, /插件没有声明此操作/);
    await assert.rejects(owo.config.save([1]), /配置必须是对象/);
    await assert.rejects(owo.config.save(null), /配置必须是对象/);
    assert.strictEqual(h.requests.length, 2, 'rejected configs are not sent');
    h.close();
  });

  await test('status events reach listeners and can be removed', async () => {
    const { window, owo } = page();
    const h = host(window);
    h.connect();
    const info = await h.next();
    h.reply(info.id, {});
    await owo.ready;
    const seen = [];
    const stop = owo.on('status', (data) => seen.push(data.enabled));
    h.event('status', { enabled: true });
    await new Promise((resolve) => setTimeout(resolve, 20));
    stop();
    h.event('status', { enabled: false });
    await new Promise((resolve) => setTimeout(resolve, 20));
    assert.deepStrictEqual(seen, [true]);
    assert.throws(() => owo.on('shell', () => {}), /不支持的事件/);
    h.close();
  });

  await test('a replaced channel rejects unanswered calls and serves new ones', async () => {
    const { window, owo } = page();
    const first = host(window);
    first.connect();
    const info = await first.next();
    first.reply(info.id, {});
    await owo.ready;
    const stale = owo.invoke('ping');
    await first.next();
    const second = host(window);
    second.connect();
    await assert.rejects(stale, /页面连接已重置/);
    const fresh = owo.invoke('ping');
    const call = await second.next();
    second.reply(call.id, { ok: 1 });
    assert.deepStrictEqual(await fresh, { ok: 1 });
    assert.strictEqual(second.requests.filter((r) => r.method === 'info').length, 0, 'info only once');
    first.close();
    second.close();
  });

  await test('unrelated messages and malformed replies are ignored', async () => {
    const { window, owo } = page();
    window.dispatch('hello', []);
    window.dispatch('owornate-bridge-v1', []);
    const h = host(window);
    h.connect();
    const info = await h.next();
    h.reply(info.id, { name: 'n' });
    assert.strictEqual((await owo.ready).name, 'n');
    assert.strictEqual(owo.iconUrl('com.example.app'), '/__owo/icon/com.example.app.png');
    assert.strictEqual(owo.iconUrl('a/../b'), '/__owo/icon/a%2F..%2Fb.png');
    h.close();
  });

  console.log('plugin_page_bridge_test: OK (' + passed + ' cases)');
})().catch((error) => {
  console.error(error);
  process.exit(1);
});
