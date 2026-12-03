// @vitest-environment node
// 所有API都是假資料；結果檔也在記憶體中，不碰真實量測成果。
import { vi, it, expect, beforeEach } from 'vitest';
const state = vi.hoisted(() => ({ files: new Map<string, string>(), calls: 0, fail: false, chatText: '{"common":[],"fragment":[]}', wide: false, recognized: false, paired: false, badStatus: false }));
vi.mock('node:fs', async (original) => {
  const real = await original<typeof import('node:fs')>();
  const isResult = (file) => String(file).includes('/results/cleanup-2026-12-03/');
  return { default: {
    ...real,
    existsSync: (f) => isResult(f) ? state.files.has(String(f)) : real.existsSync(f),
    readFileSync: (f, enc) => isResult(f) ? state.files.get(String(f)) : real.readFileSync(f, enc),
    mkdirSync: () => {},
    writeFileSync: (f, text) => state.files.set(String(f), String(text)),
    renameSync: (a, b) => { state.files.set(String(b), state.files.get(String(a))!); state.files.delete(String(a)); },
  } };
});
vi.mock('../../scripts/vocab-benchmark/run.mjs', async (original) => {
  const real = await original();
  return { ...real, loadCases: () => [{ id: 'fake', lang: 'zh-TW', spoken: '今天不要取消會議', expected: '今天不要取消會議', entities: ['Tauri'], keep: ['不要'] }],
    transcribe: vi.fn(async () => { state.calls++; return { status: state.fail ? 500 : 200, text: state.fail ? '' : '今天不要取消會議' }; }),
    chat: vi.fn(async () => { state.calls++; return { status: state.badStatus ? 500 : 200, text: state.chatText }; }),
  };
});
vi.mock('node:child_process', () => ({ execFileSync: vi.fn((_bin, args) => {
  const sql = args.at(-1);
  if (sql.includes('vocabulary_replacements')) return state.paired ? '[{"id":"candidate"}]' : '[]';
  if (sql.includes('transcriptions')) return state.recognized ? JSON.stringify(Array.from({length:8},()=>({raw_text:'README.md'}))) : '[]';
  if (state.wide) return JSON.stringify(Array.from({length: 110}, (_, i) => ({id: String(i), term: '測試詞' + i, source: 'ai', correctionCount: 1, createdAt: '2026-12-03T00:00:00Z', lastCorrectedAt: '2026-12-03T00:00:00Z'})));
  return JSON.stringify([{ id: 'candidate', term: 'README.md', source: 'ai', correctionCount: 1, createdAt: '2026-12-03T00:00:00Z', lastCorrectedAt: '2020-12-03T00:00:00Z' }]);
}) }));
import { main } from '../../scripts/vocab-benchmark/cleanup-measure.mjs';
const get = (suffix) => JSON.parse([...state.files.entries()].find(([p]) => p.endsWith(suffix))![1]);
beforeEach(() => { vi.restoreAllMocks(); state.files.clear(); state.calls = 0; state.fail = false; state.chatText = '{"common":[],"fragment":[]}'; state.wide = false; state.recognized = false; state.paired = false; state.badStatus = false; vi.stubEnv('CLEANUP_VOCAB_DB','/tmp/test-vocab.db');vi.stubEnv('CLEANUP_BENEFIT_OUT','/tmp/test-benefit.md'); });
it('prepare與dry-run不打API，freeze缺現況拒絕、不能產生假清單', async () => {
  await main(['prepare']);
  const prepared = get('prepare.json');
  await main(['prepare']);
  expect(get('prepare.json')).toEqual(prepared);
  expect(get('label-set.json').labels).toHaveLength(40);
  const log = vi.spyOn(console, 'log');
  for (const cmd of ['transcribe', 'enhance', 'classify']) await main([cmd, '--dry-run']);
  expect(state.calls).toBe(0);
  for (const stage of ['transcribe', 'classify']) expect(log.mock.calls.flat().some((line) => line.includes(stage) && line.includes('dry-run，不打網路'))).toBe(true);
  await expect(main(['freeze-enhance'])).rejects.toThrow('現況辨識未完成');
  await main(['report']);
  expect([...state.files.entries()].find(([p]) => p.endsWith('report.md'))![1]).toContain('未完成、不判讀');
});
it('失敗可重試、完成跳過；整理清單只能以本輪現況凍結，兩組輸入相同', async () => {
  state.fail = true;
  await main(['transcribe']);
  expect(get('transcribe/current/fake.json').error).toBe('API失敗，可重試');
  expect(state.calls).toBe(2);
  state.fail = false;
  await main(['transcribe']);
  expect(state.calls).toBe(4);
  await main(['transcribe']);
  expect(state.calls).toBe(4);
  await main(['freeze-enhance']);
  const frozen = get('enhance-frozen.json');
  expect(frozen.requests.fake.current.terms).toEqual(['會議','今天']);
  expect(frozen.ids).toEqual(['fake']);
  expect(frozen.requests.fake.current.input).toBe(frozen.requests.fake.clean.input);
  expect(frozen.requests.fake.current.terms).not.toEqual(frozen.requests.fake.clean.terms);
  await main(['freeze-enhance']);
  state.chatText = '<transcript>今天不要取消會議</transcript>';
  await main(['enhance']);
  expect(state.calls).toBe(6);
  expect(get('enhance/current/fake.json').text).toBe('今天不要取消會議');
  await main(['report']);
  expect([...state.files.entries()].find(([p]) => p.endsWith('report.md'))![1]).toContain('四條通過');
  await main(['enhance']);
  expect(state.calls).toBe(6);
  const key = [...state.files.keys()].find((p) => p.endsWith('transcribe/current/fake.json'))!;
  const changed = get('transcribe/current/fake.json');
  changed.text = '變更現況';
  state.files.set(key, JSON.stringify(changed));
  await expect(main(['freeze-enhance'])).rejects.toThrow('凍結內容不同');
  await expect(main(['enhance'])).rejects.toThrow('先執行 freeze-enhance');
  await main(['report']);
  expect([...state.files.entries()].find(([p]) => p.endsWith('report.md'))![1]).toContain('未完成、不判讀');
});
it('分類用temperature0、合法零候選可重入且報告誤報分欄', async () => {
  const { chat } = await import('../../scripts/vocab-benchmark/run.mjs');
  const log = vi.spyOn(console, 'log');
  await main(['classify']);
  expect(JSON.parse(vi.mocked(chat).mock.calls.at(-1)[1])).toContain('無為');
  expect(state.calls).toBe(1);
  expect(get('classify/current/labels.json')).toMatchObject({ request: { temperature: 0 }, falseKeep: { common: [], fragment: [] } });
  await main(['classify']);
  expect(state.calls).toBe(1);
  expect(log.mock.calls.flat()).toContain('classify：40 詞；待送 0 次');
});

it('收益只讀immutable副本，只寫指定暫存報告且數實際送出詞', async () => {
  const { execFileSync } = await import('node:child_process');
  await main(['benefit']);
  const files = [...state.files.entries()];
  expect(files).toHaveLength(1);
  expect(files[0][0]).toBe('/tmp/test-benefit.md');
  expect(files[0][1]).toContain('"ruleHits": 1');
  expect(files[0][1]).toContain('"whisperSent": 1');
  expect(files[0][1]).toContain('README.md');
  for (const args of vi.mocked(execFileSync).mock.calls) {
    expect(args[1]).toContain('-readonly');
    expect(args[1]).toContain('file:/tmp/test-vocab.db?immutable=1');
  }
  expect(state.calls).toBe(0);
});

it('分類誤報與命中分欄、越界濾除；非200或非法JSON須記失敗供重試', async () => {
  state.chatText = '{"common":["今天","無為","越界"],"fragment":["Teleg","Swift"]}';
  await main(['classify']);
  const result = get('classify/current/labels.json');
  expect(result.parsed.common).toEqual(['今天','無為']);
  expect(result.falseKeep).toEqual({ common: ['無為'], fragment: ['Swift'] });
  expect(result.counts).toEqual({ common: { expected:25, correct:1, predicted:2 }, fragment: { expected:4, correct:1, predicted:2 } });
  await main(['report']);
  expect([...state.files.entries()].find(([p]) => p.endsWith('report.md'))![1]).toContain('無為');
  state.files.clear();
  state.chatText = '無效JSON';
  await main(['classify']);
  expect(get('classify/current/labels.json')).toMatchObject({ status: 0, error: '分類未完成，可重試' });
});
it('候選排序名次四個區間', async () => {
  state.wide = true;
  await main(['benefit']);
  const text = [...state.files.values()][0];
  expect(text).toContain('"aiCandidates": 110');
  for (const [bin, n] of [['1–20',20],['21–50',30],['51–100',50],['101以上',10]]) expect(text).toContain(`"${bin}": ${n}`);
});

it('收益配對排除與近期原文退場；分類HTTP失敗不可當合法零候選', async () => {
  state.recognized = true;
  await main(['benefit']);
  expect([...state.files.values()][0]).toContain('"未進排序": 1');
  expect([...state.files.values()][0]).toContain('"whisperSent": 0');
  state.paired = true;
  await main(['benefit']);
  expect([...state.files.values()][0]).toContain('"candidates": 0');
  state.badStatus = true;
  await main(['classify']);
  expect(get('classify/current/labels.json').status).toBe(0);
});

it.each(['CLEANUP_VOCAB_DB','CLEANUP_BENEFIT_OUT'])('未設 %s 清楚報錯且不讀資料、不寫檔',async key=>{
 vi.stubEnv(key,'');const {execFileSync}=await import('node:child_process');vi.mocked(execFileSync).mockClear();
 await expect(main(['benefit'])).rejects.toThrow(key);expect(execFileSync).not.toHaveBeenCalled();expect(state.files.size).toBe(0);
});

it.each(['CLEANUP_VOCAB_DB','CLEANUP_BENEFIT_OUT'])('CLI 缺 %s 顯示可操作原因', async key=>{
 const {spawnSync}=await vi.importActual<typeof import('node:child_process')>('node:child_process');
 const result=spawnSync(process.execPath,['--experimental-loader','./scripts/vocab-benchmark/ts-resolve.mjs','scripts/vocab-benchmark/cleanup-measure.mjs','benefit'],{cwd:process.cwd(),env:{...process.env,CLEANUP_VOCAB_DB:'/tmp/test-vocab.db',CLEANUP_BENEFIT_OUT:'/tmp/test-benefit.md',[key]:''},encoding:'utf8'});
 expect(result.status).toBe(1);expect(result.stderr).toContain(`請設定 ${key}`);
});
