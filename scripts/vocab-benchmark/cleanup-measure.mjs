// 本輪獨立量測。離線命令及 --dry-run 不讀金鑰、不發網路請求。
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { loadCases, buildDictionary, LANG_META, transcribe, chat, isValidResult } from './run.mjs';
import { formatNewWhisperPrompt } from './arms-new.mjs';
import { selectWhisperVocabulary, selectAiVocabulary } from '../../src/lib/vocabularySelection.ts';
import { buildEnhanceMessages, stripTranscriptTags } from '../../src/lib/enhanceMessages.ts';
import { getPromptForModeAndLocale } from '../../src/i18n/prompts.ts';
import { applyTranscriptTextTransforms } from '../../src/lib/transcriptTextTransforms.ts';
import { assertBaselineReady, evaluateCleanup, parseClassification, cleanupCandidates, matchesFileRule } from './cleanup-logic.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const OUT = path.join(ROOT, 'tests/eval/vocab/results/cleanup-2026-12-03');
const ARMS = ['current', 'clean'];
const NOW = Date.parse('2026-12-03T00:00:00Z');
const read = (file) => fs.existsSync(file) ? JSON.parse(fs.readFileSync(file, 'utf8')) : null;
function write(file, value) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(`${file}.tmp`, JSON.stringify(value, null, 2) + '\n');
  fs.renameSync(`${file}.tmp`, file);
}
function freeze(file, value) {
  const prior = read(file);
  if (prior && JSON.stringify(prior) !== JSON.stringify(value)) throw new Error(`凍結內容不同，禁止覆寫：${path.basename(file)}`);
  if (!prior) write(file, value);
  return value;
}
const fileFor = (stage, arm, id) => path.join(OUT, stage, arm, `${id}.json`);
const baseline = (ids) => Object.fromEntries(ids.map((id) => [id, read(fileFor('transcribe', 'current', id))]));

function entries(cases, lang, arm) {
  return buildDictionary(cases, lang).filter((d) => arm === 'current' || d.kind !== 'common').map((d, i) => ({
    ...d, id: `sim-${i}`, correctionCount: 1, lastCorrectedAt: new Date(NOW).toISOString(), createdAt: new Date(NOW).toISOString(),
  }));
}
function promptFor(cases, c, arm) {
  return formatNewWhisperPrompt(selectWhisperVocabulary(entries(cases, c.lang, arm), [], true, NOW));
}
function requestFor(cases, c, arm, raw) {
  const terms = selectAiVocabulary(entries(cases, c.lang, arm), [], raw).map((x) => x.term);
  const [system, user] = buildEnhanceMessages(raw, {
    systemPrompt: getPromptForModeAndLocale('minimal', LANG_META[c.lang].promptLocale), vocabularyTermList: terms,
    promptLocale: LANG_META[c.lang].promptLocale, isRevisedBuiltinPrompt: true,
  });
  return { model: 'qwen/qwen3.8-27b', temperature: 0.1, system: system.content, user: user.content, terms, input: raw };
}
function prepare(cases) {
  // 固定會影響本輪請求的原始碼版本；重入不得悄悄混合兩版結果。
  const files = ['scripts/vocab-benchmark/run.mjs', 'scripts/vocab-benchmark/arms-new.mjs', 'scripts/vocab-benchmark/cleanup-measure.mjs', 'src/lib/vocabularySelection.ts', 'src/lib/vocabularyMatching.ts', 'src/lib/enhanceMessages.ts', 'src/i18n/prompts.ts', 'src/lib/transcriptTextTransforms.ts'];
  const versions = Object.fromEntries(files.map((f) => [f, createHash('sha256').update(fs.readFileSync(path.join(ROOT, f))).digest('hex')]));
  const prompts = Object.fromEntries(cases.map((c) => [c.id, Object.fromEntries(ARMS.map((arm) => [arm, promptFor(cases, c, arm)]))]));
  const manifest = { versions, history: '所有AI詞改正一次，2026-12-03剛學，近期原文空；無applied配對', ids: cases.map((c) => c.id), transcribeIds: cases.filter((c) => prompts[c.id].current !== prompts[c.id].clean).map((c) => c.id), prompts };
  return freeze(path.join(OUT, 'prepare.json'), manifest);
}
function frozenEnhance(cases, manifest) {
  const base = baseline(manifest.ids);
  assertBaselineReady(manifest.ids, base);
  const requests = Object.fromEntries(cases.map((c) => [c.id, Object.fromEntries(ARMS.map((arm) => [arm, requestFor(cases, c, arm, base[c.id].text)]))]));
  return { ids: cases.filter((c) => JSON.stringify(requests[c.id].current) !== JSON.stringify(requests[c.id].clean)).map((c) => c.id), requests };
}
function labelSet() {
  const common = ['inside', 'skills', 'Tools', '主管層', '小聚', '職訓', '停機', '協作偏好', '引用機制', '知識庫檔案數', '未命名會議', '今天', '因為', '問題', '時間', '可以', '然後', '我們', '東西', '應該', 'meeting', 'today', 'because', 'problem', 'really'];
  const fragment = ['Teleg', '已結案電商成交', '幫我把這個', '然後那個是'];
  const keep = ['無為', '大掌櫃', '偉盟', '陳泰呈', '會議', 'Session', 'Go', 'Swift', 'Vue', 'Rust', 'Tauri'];
  return { source: 'docs/plan-vocab-quota-health.md「使用者本人詞庫的清理建議」提供部分例詞，非完整原始40詞清單。補入 run.mjs COMMON_WORDS 及兩個明顯合成片段。標籤為本輪人工整理，會議與Session依founder指定保留。專業術語爬蟲／終端機／輪詢／試算表／技術棧及語意不明Hooker、CLAUDE Code不硬標為一般詞；檔名走規則，不進AI集。', labels: [...common.map((term) => ({ term, label: 'common' })), ...fragment.map((term) => ({ term, label: 'fragment' })), ...keep.map((term) => ({ term, label: 'keep' }))] };
}
async function executeRequests(stage, cases, ids, requests, dryRun) {
  const pending = cases.filter((c) => ids.includes(c.id)).flatMap((c) => ARMS.map((arm) => ({ c, arm, request: requests[c.id][arm] }))).filter(({ c, arm, request }) => {
    const prior = read(fileFor(stage, arm, c.id));
    return !isValidResult(prior) || JSON.stringify(prior.request) !== JSON.stringify(request);
  });
  console.log(`${stage}：差異 ${ids.length} 題；兩組 ${ids.length * 2}；待送 ${pending.length} 次（不含服務端重試）${dryRun ? '；dry-run，不打網路' : ''}`);
  if (dryRun) return;
  for (const { c, arm, request } of pending) {
    let result;
    try {
      result = stage === 'transcribe' ? await transcribe(c, request.prompt) : await chat(request.system, request.user);
      if (result.text) result.text = applyTranscriptTextTransforms(stage === 'enhance' ? stripTranscriptTags(result.text) : result.text, LANG_META[c.lang].transform);
      // 不落盤API原始錯誤或例外字串，避免錯誤內容夾帶憑證。
      result = { status: result.status, text: result.text, ...(result.status !== 200 ? { error: 'API失敗，可重試' } : {}) };
    } catch { result = { status: 0, text: '', error: '呼叫失敗，可重試（細節不落盤）' }; }
    write(fileFor(stage, arm, c.id), { request, ...result });
    console.log(`${stage} ${arm} ${c.id} ${result.status}`);
  }
}
function benefit() {
  const database = process.env.CLEANUP_VOCAB_DB;
  const dest = process.env.CLEANUP_BENEFIT_OUT;
  if (!database) throw new Error('請設定 CLEANUP_VOCAB_DB（詞庫唯讀副本路徑）');
  if (!dest) throw new Error('請設定 CLEANUP_BENEFIT_OUT（收益報告輸出路徑）');
  const uri = `file:${database}?immutable=1`;
  const query = (sql) => JSON.parse(execFileSync('sqlite3', ['-readonly', '-json', uri, sql], { encoding: 'utf8' }) || '[]');
  const vocabulary = query('SELECT id,term,source,correction_count AS correctionCount,last_corrected_at AS lastCorrectedAt,created_at AS createdAt FROM vocabulary ORDER BY weight DESC, created_at DESC');
  const applied = query("SELECT DISTINCT vocabulary_id AS id FROM vocabulary_replacements WHERE status='applied'").map((r) => r.id);
  const recent = query("SELECT raw_text FROM transcriptions ORDER BY timestamp DESC LIMIT 300").map((r) => r.raw_text);
  const candidates = cleanupCandidates(vocabulary, applied);
  const ranked = selectWhisperVocabulary(vocabulary, recent, true, Date.now());
  const sentPrompt = formatNewWhisperPrompt(ranked);
  // 從實際896-byte/50詞裁切結果反查，不把前50排序當成已送出。
  const sent = ranked.filter((term) => sentPrompt.slice('Important Vocabulary: '.length).split(', ').includes(term));
  const ranks = candidates.map((c) => ({ term: c.term, rank: ranked.indexOf(c.term) + 1 || null, sent: sent.includes(c.term), rule: matchesFileRule(c.term) }));
  const bins = { '1–20': 0, '21–50': 0, '51–100': 0, '101以上': 0, '未進排序': 0 };
  for (const r of ranks) bins[r.rank === null ? '未進排序' : r.rank <= 20 ? '1–20' : r.rank <= 50 ? '21–50' : r.rank <= 100 ? '51–100' : '101以上']++;
  const summary = { total: vocabulary.length, candidates: candidates.length, ruleHits: ranks.filter((r) => r.rule).length, aiCandidates: ranks.filter((r) => !r.rule).length, whisperSent: ranks.filter((r) => r.sent).length, rankDistribution: bins };
  console.log(`benefit 統計：${JSON.stringify(summary)}`);
  fs.writeFileSync(dest, `# 清理收益\n\n量測時間：${new Date().toISOString()}\n\n唯讀 immutable 副本；現行排序、最近300筆原文、實際50詞／896 bytes裁切。整理20名額依句子，未量。以下為候選詞在Whisper現行排序中的名次分布。\n\n${JSON.stringify(summary, null, 2)}\n\n|詞|名次|進提示|規則|\n|---|---:|---|---|\n${ranks.map((r) => `|${r.term}|${r.rank ?? '未進排序'}|${r.sent}|${r.rule}|`).join('\n')}\n`);
  console.log(`已寫入 ${dest}`);
}
function report(cases, manifest) {
  const frozen = read(path.join(OUT, 'enhance-frozen.json'));
  const stages = { transcribe: { current: {}, clean: {} }, enhance: { current: {}, clean: {} } };
  for (const c of cases) for (const arm of ARMS) {
    const tr = read(fileFor('transcribe', arm, c.id));
    if (tr?.request?.prompt === manifest.prompts[c.id][arm]) stages.transcribe[arm][c.id] = tr;
        if (!frozen) continue;
    const req = requestFor(cases, c, arm, stages.transcribe.current[c.id]?.text ?? '');
    const en = read(fileFor('enhance', arm, c.id));
    if (JSON.stringify(en?.request) === JSON.stringify(req)) stages.enhance[arm][c.id] = en;
  }
  const result = evaluateCleanup(cases, (c) => buildDictionary(cases, c.lang).map((d) => d.term), stages, read(path.join(OUT, 'semantic-review.json')) ?? {}, { transcribe: manifest.transcribeIds, enhance: frozen?.ids ?? manifest.ids });
  const classification = read(fileFor('classify', 'current', 'labels'));
  const lines = ['# 清理量測報告', '', `結論：${result.status}`, '', '判讀原文：', '1. 清理組辨識專有名詞命中比現況少 3 個以上 → 拒絕。', '2. 清理組整理專有名詞命中比現況少 3 個以上 → 拒絕。', '3. 清理組整理誤改題數多於現況 → 拒絕。', '4. 辨識與整理兩階段都逐題比對題庫 `keep` 欄位（辨識以 `spoken` 為基準、整理以 `expected` 為基準）：清理組有任何一題新增遺漏（現況有保留、清理組沒有），且人工確認是否定、日期、數量的意思改變 → 拒絕；逐題列在結果檔。', '', '完整性、計數與逐題新增遺漏：', '```json', JSON.stringify({ ...result, enhanceFrozen: Boolean(frozen) }, null, 2), '```', '', '人工確認：在本目錄 semantic-review.json 填入 {"階段/題號/詞": true或false}；true＝確認改義，false＝確認未改義。未確認不得判為通過。', '', `分類：${classification?.parsed ? JSON.stringify(classification) : '未完成'}`, '', '限制：合成一般詞；題庫原本未用滿20個整理名額，無法量到擠出效益。分類標籤來源見 label-set.json。'];
  fs.writeFileSync(path.join(OUT, 'report.md'), lines.join('\n') + '\n');
  console.log(`${result.status}；缺 ${result.missing.length} 項；新增 keep 遺漏 ${result.omissions.length} 項；report.md 已寫入`);
}
export async function main(argv = process.argv.slice(2)) {
  const [command] = argv;
  const dry = argv.includes('--dry-run');
  if (command === 'benefit') return benefit();
  const cases = loadCases();
  const manifest = prepare(cases);
  freeze(path.join(OUT, 'label-set.json'), labelSet());
  if (command === 'prepare') return console.log(`prepare：母集 ${cases.length}；辨識提示不同 ${manifest.transcribeIds.length}；預估 ${manifest.transcribeIds.length * 2} 次辨識請求`);
  if (command === 'transcribe') {
    const requests = Object.fromEntries(cases.map((c) => [c.id, Object.fromEntries(ARMS.map((arm) => [arm, { model: 'whisper-large-v3', prompt: manifest.prompts[c.id][arm], spoken: c.spoken, lang: c.lang }]))]));
    return executeRequests(command, cases, manifest.transcribeIds, requests, dry);
  }
  if (command === 'freeze-enhance' || command === 'enhance') {
    const base = baseline(manifest.ids);
    const missing = manifest.ids.filter((id) => !isValidResult(base[id]));
    if (command === 'enhance' && dry && missing.length) return console.log(`enhance dry-run：現況辨識缺 ${missing.length} 題；精確請求數待freeze；計畫估264次，上限${cases.length * 2}次；本次送出0次，不打網路`);
    const value = frozenEnhance(cases, manifest);
    if (command === 'freeze-enhance') { freeze(path.join(OUT, 'enhance-frozen.json'), value); return console.log(`整理請求不同 ${value.ids.length} 題；預估 ${value.ids.length * 2} 次`); }
    const frozen = read(path.join(OUT, 'enhance-frozen.json'));
    if (JSON.stringify(frozen) !== JSON.stringify(value)) throw new Error('先執行 freeze-enhance；凍結請求須與本輪現況辨識一致');
    return executeRequests(command, cases, frozen.ids, frozen.requests, dry);
  }
  if (command === 'classify') {
    const labels = labelSet().labels;
    const request = { system: '你負責詞庫清理。common＝一般語言常見詞，不是人名、品牌、產品或專業術語；fragment＝不完整或不成詞的片段。只回JSON物件 {"common":[],"fragment":[]}，只列本批詞，不應刪除的詞不要列。', user: JSON.stringify(labels.map((x) => x.term)), temperature: 0 };
    const file = fileFor('classify', 'current', 'labels');
    const prior = read(file);
    const done = isValidResult(prior) && prior.parsed && JSON.stringify(prior.request) === JSON.stringify(request);
    console.log(`classify：${labels.length} 詞；待送 ${done ? 0 : 1} 次${dry ? '；dry-run，不打網路' : ''}`);
    if (dry || done) return;
    let result;
    try {
      const response = await chat(request.system, request.user, 0);
      if (!isValidResult(response)) throw new Error('失敗');
      const parsed = parseClassification(response.text, labels.map((x) => x.term));
      const falseKeep = {};
      for (const key of ['common', 'fragment']) falseKeep[key] = parsed[key].filter((term) => labels.some((l) => l.term === term && l.label === 'keep'));
      const counts = Object.fromEntries(['common', 'fragment'].map((key) => [key, { expected: labels.filter((l) => l.label === key).length, correct: parsed[key].filter((term) => labels.some((l) => l.term === term && l.label === key)).length, predicted: parsed[key].length }]));
      result = { ...response, parsed, falseKeep, counts };
    } catch { result = { status: 0, text: '', error: '分類未完成，可重試' }; }
    write(file, { request, ...result });
    return;
  }
  if (command === 'report') return report(cases, manifest);
  throw new Error('子命令：prepare / transcribe / freeze-enhance / enhance / classify / report / benefit');
}
if (process.argv[1] === fileURLToPath(import.meta.url)) main().catch((error) => { console.error(`命令未完成：${error.message?.startsWith('請設定 CLEANUP_') ? error.message : (error.code ?? '前置條件或凍結檢查失敗')}（不輸出憑證或原始API錯誤）`); process.exitCode = 1; });
