// 抽出實際頁面程式，以假音訊節點驗邏輯；不代表 WebKit／iPhone 收音驗收。
const {readFileSync} = require('node:fs');
const vm = require('node:vm');
const test = require('node:test');
const assert = require('node:assert/strict');
const path = require('node:path');
const swift = readFileSync(path.join(__dirname, '../Keyboard/WebAudioCapture.swift'), 'utf8');
const page = swift.split('<script>')[1].split('</script>')[0];

function probe({pending = false, pendingResume = false, rate = 48000, failure} = {}) {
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
    constructor() { context = this; this.closed = false; this.sampleRate = rate; }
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
    assert.equal(message.count, Buffer.from(message.pcm, 'base64').length / 2);
    assert.ok(message.count >= 1 && message.count <= 2);
  }
});

test('麥克風被系統收回（track 結束）立刻停止', async () => {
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

test('第一塊音訊後牆鐘不結束錄音，交給原生樣本上限', async () => {
  const p = probe(); await p.sandbox.startCapture();
  p.processor.onaudioprocess({inputBuffer: {getChannelData: () => new Float32Array(1024)}});
  for (let i = 0; i < 1202; i++) { p.advance(500); p.sandbox.captureHeartbeat(); }
  assert.equal(p.track.stopped, false);
  p.sandbox.stopCapture('已錄滿 10 分鐘');
  assertStopped(p, '已錄滿 10 分鐘');
});

test('收音頁離開釋放麥克風', async () => {
  const p = probe();
  await p.sandbox.startCapture();
  p.pagehide();
  assertStopped(p, '收音頁離開');
});

for (const reason of ['手動取消啟動', '原生心跳逾時', '麥克風遲遲未開始收音，未送出']) {
  test(`等待授權時${reason}，晚到 stream 仍須關閉`, async () => {
    const p = probe({pending: true});
    const start = p.sandbox.startCapture();
    if (reason === '原生心跳逾時') p.advance(1750);
    else if (reason === '麥克風遲遲未開始收音，未送出') {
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
  const p = probe({rate: 16000});
  await p.sandbox.startCapture('fixture-uuid');
  const samples = new Float32Array([-2, -1, -0.5, 0, 0.5, 1, 2]);
  p.processor.onaudioprocess({inputBuffer: {getChannelData: () => samples}});
  const message = p.messages.at(-1);
  assert.equal(message.id, 'fixture-uuid');
  assert.equal(message.count, 7);
  assert.deepEqual([...Buffer.from(message.pcm, 'base64')], [1, 128, 1, 128, 1, 192, 0, 0, 255, 63, 255, 127, 255, 127]);
});

test('started 回報送往原生的固定 16 kHz 與該次 UUID', async () => {
  const p = probe();
  await p.sandbox.startCapture('rate-uuid');
  assert.equal(p.messages.at(-1).type, 'started');
  assert.equal(p.messages.at(-1).sampleRate, 16000);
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

const fixture = JSON.parse(readFileSync(path.join(__dirname, '../../tests/fixtures/recording-resample.json'), 'utf8'));
for (const rate of fixture.inputSampleRates) {
  test(`${rate} Hz 跨不對齊 chunk 保留 FIR 狀態、低頻與高頻門檻`, () => {
    const p = probe();
    for (const frequency of fixture.frequenciesHz) {
      const resample = p.sandbox.createResampler(rate);
      let received = 0, emitted = 0, energy = 0, measured = 0, chunk = 0;
      while (received < rate) {
        const length = Math.min(fixture.chunkSizes[chunk++ % fixture.chunkSizes.length], rate - received);
        const samples = Float32Array.from({length}, (_, i) => fixture.amplitude * Math.sin(2 * Math.PI * frequency * (received + i) / rate));
        const output = resample(samples);
        for (const sample of output) { if (emitted++ > 100) { energy += sample * sample; measured++; } }
        received += length;
      }
      const attenuation = -20 * Math.log10(Math.sqrt(energy / measured) / (fixture.amplitude * 32767 / Math.sqrt(2)));
      assert.equal(emitted, fixture.outputSampleRate);
      if (frequency === 1000) assert.ok(attenuation <= fixture.passbandMaxAttenuationDb, `${attenuation} dB`);
      else assert.ok(attenuation >= fixture.stopbandMinAttenuationDb, `${attenuation} dB`);
    }
    const input = Float32Array.from({length: 5000}, (_, i) => Math.sin(i / 19) / 2);
    const whole = p.sandbox.createResampler(rate)(input);
    const split = p.sandbox.createResampler(rate);
    const pieces = [split(input.subarray(0, 127)), split(input.subarray(127, 1099)), split(input.subarray(1099))];
    assert.deepEqual([...pieces.flatMap(value => [...value])], [...whole]);
  });

  test(`${rate} Hz 600 秒不對齊 chunk 恰產生 9600000 樣本`, () => {
    const resample = probe().sandbox.createResampler(rate);
    let received = 0, emitted = 0, chunk = 0;
    const blocks = fixture.chunkSizes.map(length => new Float32Array(length));
    while (received < rate * fixture.durationSeconds) {
      let samples = blocks[chunk++ % blocks.length];
      const remaining = rate * fixture.durationSeconds - received;
      if (samples.length > remaining) samples = samples.subarray(0, remaining);
      emitted += resample(samples).length;
      received += samples.length;
    }
    assert.equal(emitted, 9600000);
  });
}

test('原生接線使用 fromFile 並保留撤權/失敗檔；所有開始入口共用守門', () => {
  const controller = readFileSync(path.join(__dirname, '../Keyboard/KeyboardViewController.swift'), 'utf8');
  const upload = controller.split('private func upload(id:')[1].split('private func enhance(')[0];
  const session = readFileSync(path.join(__dirname, '../Shared/RecordingSession.swift'), 'utf8');
  assert.match(upload, /onStage: recordMemory, analysis: analysis\)/);
  assert.match(controller, /try recording\.upload\(id: id, hasFullAccess:/);
  assert.match(session, /network\.uploadTask\(with: upload\.request, fromFile: upload\.file/);
  assert.doesNotMatch(upload, /recording\.cancel|invalidate\(reason: \.cancelled\)/);
  assert.ok(upload.indexOf('recording.upload(') < upload.indexOf('已錄滿 10 分鐘，已自動送出'));
  assert.match(controller, /guard recording\.canBegin else/);
  const surface = readFileSync(path.join(__dirname, '../Keyboard/KeyboardSurface.swift'), 'utf8');
  assert.match(surface, /canBeginRecording && KeyboardPresentation\.canRespeak/);
  assert.match(surface, /mic\.isEnabled = canBeginRecording \|\| state == \.recording \|\| retry/);
  for (const stage of ['組包前', '組包後', '上傳開始']) assert.ok(session.includes(`onStage("${stage}")`));
});

test('共用 FIR 係數與採樣相位逐點相同；削波輸入的 ringing 飽和不反捲', () => {
  for (const rate of fixture.inputSampleRates) {
    const samples = Float32Array.from({length: 900}, (_, i) => i < 200 ? -1 : i < 500 ? 1 : -1);
    const actual = probe().sandbox.createResampler(rate)(samples);
    const integer = [...samples].map(value => Math.trunc(value * 32767));
    const expected = Array.from({length: Math.floor(samples.length * 16000 / rate)}, (_, n) => {
      const position = (n + 1) * rate / 16000 - 1;
      const end = Math.ceil(position), fraction = position - Math.floor(position);
      const filter = end => {
      let sum = 0;
      for (let i = 0; i < fixture.filterTaps && i <= end; i++) {
        const x = i - 31, cutoff = fixture.cutoffHz / rate;
        const coefficient = (x === 0 ? 2 * cutoff : Math.sin(2 * Math.PI * cutoff * x) / (Math.PI * x))
          * (0.54 - 0.46 * Math.cos(2 * Math.PI * i / 62));
        sum += integer[end - i] * coefficient;
      }
        return sum;
      };
      const current = filter(end);
      const value = fraction === 0 ? current : filter(end - 1) + (current - filter(end - 1)) * fraction;
      return Math.trunc(Math.max(-32768, Math.min(32767, value)));
    });
    assert.deepEqual([...actual], expected);
    assert.ok([...actual].includes(32767), '正向 ringing 飽和');
    assert.ok([...actual].includes(-32768), '負向 ringing 飽和');
  }
});

for (const rate of [...fixture.inputSampleRates, 8000]) {
  test(`${rate} Hz 3 kHz 擬合殘差 SNR 至少 40 dB`, () => {
    const input = Float32Array.from({length: rate}, (_, i) => fixture.amplitude * Math.sin(2 * Math.PI * fixture.snrFrequencyHz * i / rate));
    const resample = probe().sandbox.createResampler(rate);
    const output = []; let offset = 0, chunk = 0;
    while (offset < input.length) {
      const end = Math.min(input.length, offset + fixture.chunkSizes[chunk++ % fixture.chunkSizes.length]);
      output.push(...resample(input.subarray(offset, end))); offset = end;
    }
    const points = output.slice(160).map((y, i) => ({y, s: Math.sin(2 * Math.PI * fixture.snrFrequencyHz * (i + 160) / 16000), c: Math.cos(2 * Math.PI * fixture.snrFrequencyHz * (i + 160) / 16000)}));
    const a = 2 * points.reduce((sum, p) => sum + p.y * p.s, 0) / points.length;
    const b = 2 * points.reduce((sum, p) => sum + p.y * p.c, 0) / points.length;
    const residual = points.reduce((sum, p) => sum + (p.y - a * p.s - b * p.c) ** 2, 0);
    const snr = 10 * Math.log10(points.reduce((sum, p) => sum + p.y ** 2, 0) / residual);
    assert.ok(snr >= fixture.minimumSnrDb, `${rate}: ${snr} dB`);
  });
}

test('48 kHz 整數倍率保留原採樣相位', () => {
  const output = probe().sandbox.createResampler(48000)(Float32Array.from(fixture.integerPhaseInput, s => s / 32767));
  assert.deepEqual([...output], fixture.integerPhaseOutput);
});


test('8 kHz 輸入 3 kHz 正弦 RMS 差在 ±1 dB', t => {
  const input = Float32Array.from({length: 8000}, (_, i) => 0.25 * Math.sin(2 * Math.PI * 3000 * i / 8000));
  const output = probe().sandbox.createResampler(8000)(input);
  const rms = values => Math.sqrt(values.reduce((sum, x) => sum + x * x, 0) / values.length);
  const gain = 20 * Math.log10(rms([...output].slice(160)) / 32767 / rms([...input].slice(80)));
  assert.ok([...output].slice(0, 20).some(x => x !== 0), '啟動期已有有效樣本');
  t.diagnostic(`${gain} dB`);
  assert.ok(Math.abs(gain) <= 1, `${gain} dB`);
});
