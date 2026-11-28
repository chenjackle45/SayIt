// 抽出實際頁面程式，以假音訊節點驗邏輯；不代表 WebKit／iPhone 收音驗收。
const {readFileSync} = require('node:fs');
const vm = require('node:vm');
const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const swift = readFileSync(path.join(__dirname, '../Keyboard/WebAudioCapture.swift'), 'utf8');
const page = swift.split('<script>')[1].split('</script>')[0];

function probe({pending = false, pendingResume = false, failure} = {}) {
  const messages = [], timers = new Map(), nodes = [], tracks = [];
  let now = 0, nextTimer = 0, resolveResume, requests = 0;
  const pendingMedia = [], streams = [];
  const node = () => {
    const value = {connected: false, connect() { this.connected = true; }, disconnect() { this.connected = false; }};
    nodes.push(value);
    return value;
  };
  let processor, context;
  class AudioContext {
    constructor() { context = this; this.closed = false; this.sampleRate = 48000; }
    resume() { return pendingResume ? new Promise(resolve => { resolveResume = resolve; }) : Promise.resolve(); }
    close() { this.closed = true; return Promise.resolve(); }
    createMediaStreamSource() { return node(); }
    createScriptProcessor() { processor = node(); return processor; }
    createGain() { const gain = node(); gain.gain = {value: 1}; return gain; }
  }
  const listeners = {};
  const sandbox = {
    performance: {now: () => now},
    navigator: {
      audioSession: {type: 'auto'},
      mediaDevices: {getUserMedia(options) {
        requests++;
        assert.equal(JSON.stringify(options), '{"audio":true}');
        if (failure) return Promise.reject(failure);
        const track = {stopped: false, stop() { this.stopped = true; }};
        tracks.push(track);
        const attached = [track];
        const stream = {getTracks: () => [...attached], removeTrack(track) { attached.splice(attached.indexOf(track), 1); }};
        streams.push(stream);
        return pending ? new Promise((resolve, reject) => { pendingMedia.push({resolve: () => resolve(stream), reject}); }) : Promise.resolve(stream);
      }},
    },
    AudioContext,
    btoa: binary => Buffer.from(binary, 'binary').toString('base64'),
    setInterval(callback, delay) { const id = ++nextTimer; timers.set(id, {callback, delay, due: now + delay, repeat: true}); return id; },
    setTimeout(callback, delay) { const id = ++nextTimer; timers.set(id, {callback, delay, due: now + delay}); return id; },
    clearInterval: id => timers.delete(id),
    clearTimeout: id => timers.delete(id),
    webkit: {messageHandlers: {capture: {postMessage: value => messages.push(value)}}},
    addEventListener: (event, callback) => { listeners[event] = callback; },
  };
  sandbox.window = sandbox;
  vm.runInNewContext(page, sandbox);
  return {
    sandbox, messages, nodes, timers, streams,
    get track() { return tracks.at(-1); },
    get context() { return context; },
    get processor() { return processor; },
    get sink() { return nodes.at(-1); },
    get requests() { return requests; },
    resolveMedia: (index = 0) => pendingMedia[index].resolve(),
    rejectMedia: error => pendingMedia[0].reject(error),
    resolveResume: () => resolveResume(),
    pagehide: () => listeners.pagehide(),
    advance(milliseconds) {
      const target = now + milliseconds;
      while (true) {
        const due = [...timers.entries()].filter(([, timer]) => timer.due <= target).sort((a, b) => a[1].due - b[1].due)[0];
        if (!due) break;
        const [id, timer] = due;
        now = timer.due;
        if (timer.repeat) timer.due += timer.delay; else timers.delete(id);
        timer.callback();
      }
      now = target;
    },
  };
}

function assertStopped(p, reason) {
  assert.equal(p.track.stopped, true);
  assert.equal(p.streams.at(-1).getTracks().length, 0);
  assert.equal(p.context.closed, true);
  assert.equal(p.processor.onaudioprocess, null);
  assert.equal(p.nodes.every(node => !node.connected), true);
  assert.equal(p.timers.size, 0);
  assert.equal(p.sandbox.navigator.audioSession.type, 'auto');
  assert.equal(p.messages.at(-1).type, 'stopped');
  assert.equal(p.messages.at(-1).reason, reason);
}

test('PCM 每塊保留 RMS 與樣本數，零音訊保持零', async () => {
  const p = probe();
  assert.equal(p.context, undefined);
  assert.equal(p.requests, 0);
  await p.sandbox.startCapture();
  assert.equal(p.sink.gain.value, 0);
  assert.equal(p.sandbox.navigator.audioSession.type, 'play-and-record');
  for (const samples of [new Float32Array([0.5, -0.5, 0.5, -0.5]), new Float32Array(4)]) {
    p.processor.onaudioprocess({inputBuffer: {getChannelData: () => samples}});
    const message = p.messages.at(-1);
    assert.deepEqual(Object.keys(message).sort(), ['count', 'id', 'pcm', 'rms', 'type']);
    assert.equal(message.rms, Math.abs(samples[0]));
    assert.equal(message.count, 4);
  }
});

test('麥克風被系統收回（track 結束）立刻停止，不等 30 秒上限', async () => {
  const p = probe();
  await p.sandbox.startCapture();
  p.track.onended();
  assertStopped(p, '麥克風被系統收回');
});

test('停止斷開全部節點、track 與計時器，重按停止不重送', async () => {
  const p = probe();
  await p.sandbox.startCapture();
  p.sandbox.stopCapture('手動停止');
  assertStopped(p, '手動停止');
  const count = p.messages.length;
  p.sandbox.stopCapture('再按一次');
  p.advance(60000);
  assert.equal(p.messages.length, count);
});

test('心跳每 0.5 秒維持收音；失聯超過 1.5 秒自行停止', async () => {
  const p = probe();
  await p.sandbox.startCapture();
  for (let i = 0; i < 10; i++) { p.advance(500); p.sandbox.captureHeartbeat(); }
  p.advance(1500);
  assert.equal(p.track.stopped, false);
  p.advance(250);
  assertStopped(p, '原生心跳逾時');
});

test('持續心跳也會在 30 秒硬停止', async () => {
  const p = probe();
  await p.sandbox.startCapture();
  for (let i = 0; i < 59; i++) { p.advance(500); p.sandbox.captureHeartbeat(); }
  assert.equal(p.track.stopped, false);
  p.advance(500);
  assertStopped(p, '已達 30 秒上限');
});

test('收音頁離開釋放麥克風', async () => {
  const p = probe();
  await p.sandbox.startCapture();
  p.pagehide();
  assertStopped(p, '收音頁離開');
});

for (const reason of ['手動取消啟動', '原生心跳逾時', '已達 30 秒上限']) {
  test(`等待授權時${reason}，晚到 stream 仍須關閉`, async () => {
    const p = probe({pending: true});
    const start = p.sandbox.startCapture();
    if (reason === '原生心跳逾時') p.advance(1750);
    else if (reason === '已達 30 秒上限') {
      for (let i = 0; i < 60; i++) { p.sandbox.captureHeartbeat(); p.advance(500); }
    } else p.sandbox.stopCapture(reason);
    const count = p.messages.length;
    assert.equal(p.messages.at(-1).reason, reason);
    p.resolveMedia();
    await start;
    assert.equal(p.track.stopped, true);
    assert.equal(p.streams.at(-1).getTracks().length, 0);
    assert.equal(p.context, undefined);
    assert.equal(p.messages.length, count);
  });
}

test('等待 AudioContext.resume 時取消，不再接收音訊', async () => {
  const p = probe({pendingResume: true});
  const start = p.sandbox.startCapture();
  await new Promise(resolve => setImmediate(resolve));
  p.sandbox.stopCapture('取消啟動');
  p.resolveResume();
  await start;
  assert.equal(p.track.stopped, true);
  assert.equal(p.streams.at(-1).getTracks().length, 0);
  assert.equal(p.context.closed, true);
  assert.equal(p.processor, undefined);
  assert.equal(p.messages.at(-1).reason, '取消啟動');
});

test('停止後手動重開，舊請求晚到不影響新收音', async () => {
  const p = probe({pending: true});
  const first = p.sandbox.startCapture();
  const oldTrack = p.track;
  p.sandbox.stopCapture('取消');
  const restart = p.sandbox.startCapture();
  const newTrack = p.track;
  p.resolveMedia(1);
  await restart;
  p.resolveMedia(0);
  await first;
  assert.equal(oldTrack.stopped, true);
  assert.equal(newTrack.stopped, false);
  assert.equal(p.requests, 2);
  assert.equal(p.messages.at(-1).type, 'started');
});

test('授權失敗保留原因並清掉計時器', async () => {
  const p = probe({failure: {name: 'NotAllowedError', message: '麥克風權限被拒絕'}});
  await p.sandbox.startCapture();
  assert.equal(p.messages.at(-1).type, 'failed');
  assert.equal(p.messages.at(-1).reason, 'NotAllowedError: 麥克風權限被拒絕');
  assert.equal(p.timers.size, 0);
});


test('取消等待授權後，晚到拒絕不覆蓋已停止狀態', async () => {
  const p = probe({pending: true});
  const start = p.sandbox.startCapture();
  p.sandbox.stopCapture('取消啟動');
  const count = p.messages.length;
  p.rejectMedia({name: 'NotAllowedError', message: '晚到拒絕'});
  await start;
  assert.equal(p.messages.length, count);
  assert.equal(p.messages.at(-1).reason, '取消啟動');
});

test('沒有 audioSession API 的 WebKit 仍能收音及停止', async () => {
  const p = probe();
  delete p.sandbox.navigator.audioSession;
  await p.sandbox.startCapture();
  assert.equal(p.messages.at(-1).type, 'started');
  p.sandbox.stopCapture('停止');
  assert.equal(p.track.stopped, true);
});


test('Float32 夾值、乘 32767、Int16 little-endian 與 base64', async () => {
  const p = probe();
  await p.sandbox.startCapture('fixture-uuid');
  const samples = new Float32Array([-2, -1, -0.5, 0, 0.5, 1, 2]);
  p.processor.onaudioprocess({inputBuffer: {getChannelData: () => samples}});
  const message = p.messages.at(-1);
  assert.equal(message.id, 'fixture-uuid');
  assert.equal(message.count, 7);
  assert.deepEqual([...Buffer.from(message.pcm, 'base64')], [1, 128, 1, 128, 1, 192, 0, 0, 255, 63, 255, 127, 255, 127]);
});

test('started 回報實際 AudioContext.sampleRate 與該次 UUID', async () => {
  const p = probe();
  await p.sandbox.startCapture('rate-uuid');
  assert.equal(p.messages.at(-1).type, 'started');
  assert.equal(p.messages.at(-1).sampleRate, 48000);
  assert.equal(p.messages.at(-1).id, 'rate-uuid');
});

test('停止、失敗與舊啟動保有各自 UUID', async () => {
  const p = probe({pending: true});
  const first = p.sandbox.startCapture('old');
  p.sandbox.stopCapture('取消');
  assert.equal(p.messages.at(-1).id, 'old');
  const next = p.sandbox.startCapture('new');
  p.resolveMedia(1);
  await next;
  p.resolveMedia(0);
  await first;
  assert.equal(p.messages.at(-1).id, 'new');
  const failed = probe({failure: {name: 'NotAllowedError', message: '拒絕'}});
  await failed.sandbox.startCapture('failed');
  assert.equal(failed.messages.at(-1).id, 'failed');
});


test('手動停止後頁面離開，仍通知原生取消進行中的上傳', async () => {
  const p = probe();
  await p.sandbox.startCapture('uploading');
  p.sandbox.stopCapture('手動停止');
  p.pagehide();
  assert.equal(p.messages.at(-1).type, 'pageHidden');
  assert.equal(p.messages.filter(message => message.type === 'stopped').length, 1);
});
