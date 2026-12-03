// Node 24；只呼叫正式清理函式，金鑰由環境變數提供。
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';
import { register } from 'node:module';

const repo = fileURLToPath(new URL('../../', import.meta.url));

export function evaluateCleanupModel(labels, labelFragments, founderFragments, formatFailures, requestFailures) {
  const predicted = new Set(labelFragments);
  const selected = (label) => labels.filter((row) => row.label === label && predicted.has(row.term)).map((row) => row.term);
  const hits = selected('fragment').length;
  const keepFalse = selected('keep');
  const commonFalse = selected('common');
  return {
    formatFailures, requestFailures, hits, keepFalse, commonFalse, founderFragments,
    passed: formatFailures === 0 && requestFailures === 0 && keepFalse.length === 0 && founderFragments.length === 0 && hits >= 3,
  };
}

export function redactCleanupSecrets(text, keys) {
  // API 也可能把輸入金鑰回顯於錯誤 body；同時清掉 JSON 跳脫形式。
  for (const key of keys) {
    text = text.split(JSON.stringify(key).slice(1, -1)).join('***').split(key).join('***');
  }
  return text;
}

async function runCleanupModels() {
  const outValue = process.env.CLEANUP_MODELS_OUT;
  const db = process.env.CLEANUP_VOCAB_DB;
  if (!outValue) throw new Error('必填 CLEANUP_MODELS_OUT（repo 外的絕對路徑）');
  const out = path.resolve(outValue);
  // 寫入前解析已存在的祖先，包含 symlink；dry-run 完全不建立目錄。
  let ancestor = out;
  while (!fs.existsSync(ancestor)) ancestor = path.dirname(ancestor);
  const canonicalOut = path.resolve(fs.realpathSync(ancestor), path.relative(ancestor, out));
  const relative = path.relative(fs.realpathSync(repo), canonicalOut);
  if (!path.isAbsolute(outValue) || relative === '' || (!relative.startsWith(`..${path.sep}`) && relative !== '..')) {
    throw new Error('CLEANUP_MODELS_OUT 必須在 repo 外');
  }
  if (!db?.startsWith('file:') || new URL(db).searchParams.get('immutable') !== '1') {
    throw new Error('CLEANUP_VOCAB_DB 必須為 file: URI 且 immutable=1（凍結副本）');
  }
  const query = (sql) => JSON.parse(execFileSync('sqlite3', ['-json', db, sql], { encoding: 'utf8' }) || '[]');
  const entries = query('SELECT id, term, source, correction_count AS correctionCount FROM vocabulary');
  const appliedIds = query("SELECT DISTINCT vocabulary_id AS id FROM vocabulary_replacements WHERE status='applied'").map((row) => row.id);
  const { buildCleanupCandidates, requestCleanup } = await import('../../src/lib/vocabularyCleanup.ts');
  const { LLM_MODEL_LIST } = await import('../../src/lib/modelRegistry.ts');
  const { labels } = JSON.parse(fs.readFileSync(process.env.CLEANUP_LABEL_SET || new URL('../../tests/eval/vocab/results/cleanup-2026-12-03/label-set.json', import.meta.url), 'utf8'));
  const labelTerms = buildCleanupCandidates(labels.map((row, index) => ({ id: String(index), term: row.term, source: 'ai', correctionCount: 1 })), []).ai.map((row) => row.term);
  const founderTerms = buildCleanupCandidates(entries, appliedIds).ai.map((row) => row.term);
  const batches = [];
  for (const [dataset, terms] of [['label', labelTerms], ['founder', founderTerms]]) {
    for (let i = 0; i < terms.length; i += 100) batches.push({ dataset, terms: terms.slice(i, i + 100) });
  }
  const dryRun = process.argv.includes('--dry-run');
  const keys = ['GROQ', 'GEMINI', 'OPENAI', 'ANTHROPIC'].map((provider) => process.env[`SAYIT_KEY_${provider}`]).filter(Boolean);
  const redact = (text) => redactCleanupSecrets(text, keys);
  const results = [];
  if (!dryRun) fs.mkdirSync(out, { recursive: true });
  console.log(`label-set ${labelTerms.length} 詞；founder 候選 ${founderTerms.length} 詞；每模型 ${batches.length} 次`);
  let calls = 0;
  for (const model of LLM_MODEL_LIST) {
    const key = process.env[`SAYIT_KEY_${model.providerId.toUpperCase()}`];
    if (!key || dryRun) {
      const status = !key ? '未測：沒有金鑰' : 'dry-run：不打網路';
      results.push({ model: model.id, status, plannedCalls: key ? batches.length : 0 });
      console.log(`${model.id}：${status}；預計 ${key ? batches.length : 0} 次（備妥金鑰後 ${batches.length} 次）`);
      continue;
    }
    const modelDir = path.join(out, model.id.replaceAll('/', '_'));
    fs.mkdirSync(modelDir, { recursive: true });
    const fragments = { label: [], founder: [] };
    let formatFailures = 0;
    let requestFailures = 0;
    for (const [index, batch] of batches.entries()) {
      const prefix = path.join(modelDir, `${index + 1}-${batch.dataset}`);
      const nativeFetch = globalThis.fetch;
      globalThis.fetch = async (url, init) => {
        const response = await nativeFetch(url, init);
        const raw = await response.text();
        fs.writeFileSync(`${prefix}.raw.txt`, redact(raw));
        // 讀完原文後重建 Response，正式 requestCleanup 仍自行解析 body。
        return new Response(raw, { status: response.status, headers: response.headers });
      };
      try {
        calls++;
        const result = await requestCleanup(batch.terms, model.providerId, model.id, key);
        if (result === null) formatFailures++;
        else fragments[batch.dataset].push(...result);
      } catch (error) {
        requestFailures++;
        fs.writeFileSync(`${prefix}.error.txt`, redact(String(error)));
      } finally {
        globalThis.fetch = nativeFetch;
      }
    }
    const result = { model: model.id, status: '已測', ...evaluateCleanupModel(labels, fragments.label, fragments.founder, formatFailures, requestFailures) };
    results.push(result);
    fs.writeFileSync(path.join(modelDir, 'result.json'), redact(JSON.stringify(result, null, 2)));
  }
  console.log('上線門檻：格式失敗 0、請求失敗 0、keep 誤判 0、founder 詞庫 fragment 0（非零須逐一交 founder 判）、label-set fragment ≥ 3/4');
  console.table(results.map((row) => ({ 模型: row.model, 狀態: row.status, 格式失敗: row.formatFailures, 請求失敗: row.requestFailures, 'fragment /4': row.hits, keep誤判: row.keepFalse?.length, common誤判: row.commonFalse?.length, founder誤判: row.founderFragments?.length, 門檻: row.status === '已測' ? row.passed ? '通過' : '未通過' : '未測' })));
  if (!dryRun) {
    fs.writeFileSync(path.join(out, 'summary.json'), redact(JSON.stringify({ calls, results }, null, 2)));
    // 詳細清單只留輸出目錄，不把 founder 的詞印到終端或 repo。
    console.log(`逐詞結果：${out}/summary.json；實際呼叫 ${calls} 次`);
  } else console.log(`dry-run：實際呼叫 0 次；備妥全部金鑰後 ${LLM_MODEL_LIST.length * batches.length} 次`);

}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  register('data:text/javascript,' + encodeURIComponent(`
    const http = 'data:text/javascript,' + encodeURIComponent('export const fetch = (...args) => globalThis.fetch(...args);');
    const i18n = 'data:text/javascript,' + encodeURIComponent('export default { global: { t: (key) => key } };');
    export async function resolve(specifier, context, next) {
      if (specifier === '@tauri-apps/plugin-http') return { url: http, shortCircuit: true };
      if (specifier === '../i18n' && context.parentURL?.includes('/src/lib/')) return { url: i18n, shortCircuit: true };
      try { return await next(specifier, context); }
      catch (error) {
        if (specifier.startsWith('.') && !/\\.[cm]?[jt]s$/.test(specifier)) return next(specifier + '.ts', context);
        throw error;
      }
    }
  `), import.meta.url);
  runCleanupModels().catch((error) => { console.error(String(error)); process.exitCode = 1; });
}
