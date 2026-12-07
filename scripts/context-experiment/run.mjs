// 畫面情境實驗（不隨 App 出貨）。計畫：docs/plan-screen-context-experiment.md
// 用法：GROQ_API_KEY=… node --import ./scripts/vocab-benchmark/ts-resolve.mjs scripts/context-experiment/run.mjs [--filter <regex>] [--mode active]
// --mode active（12/07 追加）：改用積極模式指示，只跑 act-A（不給）、act-C-helpful、act-C-misleading 三組，沿用 A 組的轉錄
// 金鑰只從環境變數讀，不印出、不寫檔。每次送出前檢查本實驗用量，超過 300 次就停。
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { LANG_META, chat, transcribe } from "../vocab-benchmark/run.mjs";
import { checkScreens, loadExperiment } from "./data.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(HERE, "../..");
const VOCAB_USAGE = path.join(ROOT, "tests/eval/vocab/results/usage.json");
const RESULT_DIR = path.join(ROOT, "tests/eval/context/results");
const USAGE_LOG = path.join(ROOT, "tests/eval/context/usage.json");
const EXPERIMENT_CAP = 320; // 12/07 為積極模式追加 72 次，由 300 調高
const MAX_WHISPER_PROMPT_BYTES = 896;
const WHISPER_PROMPT_PREFIX = "Important Vocabulary: ";

// 凍結的提示文字（第一次呼叫前 commit，之後不改）。畫面說明句已搬進 App 共用（v0.22 實作）
export { CONTEXT_NOTE } from "../../src/lib/enhanceMessages.ts";
import { CONTEXT_NOTE } from "../../src/lib/enhanceMessages.ts";
export const EXTRACT_PROMPT =
  "List every proper noun that appears in the screen text below (people, products, brands, places, organizations, drugs, laws, technical terms, game characters), copied exactly as written, one per line, in order of appearance. Output only the list, no numbering, no explanation. If there are none, output nothing.";

function readVocabUsageTotal() {
  if (!fs.existsSync(VOCAB_USAGE)) return 8; // 與 run.mjs readUsage 的起始值一致
  return JSON.parse(fs.readFileSync(VOCAB_USAGE, "utf8")).total;
}

const usageAtStart = readVocabUsageTotal();
const previousLog = fs.existsSync(USAGE_LOG) ? JSON.parse(fs.readFileSync(USAGE_LOG, "utf8")) : { total: 0, runs: [] };

function assertBudget() {
  const used = previousLog.total + (readVocabUsageTotal() - usageAtStart);
  if (used >= EXPERIMENT_CAP) throw new Error(`本實驗已用 ${used} 次，達上限 ${EXPERIMENT_CAP}，停止`);
}

function cacheFile(arm, id) {
  return path.join(RESULT_DIR, "cache", arm, `${id}.json`);
}
function readCache(arm, id) {
  const file = cacheFile(arm, id);
  if (!fs.existsSync(file)) return null;
  const cached = JSON.parse(fs.readFileSync(file, "utf8"));
  return cached.status === 200 ? cached : null;
}
function writeCache(arm, id, value) {
  const file = cacheFile(arm, id);
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, JSON.stringify(value, null, 2));
}

function buildContextBlock(content) {
  return `\n\n${CONTEXT_NOTE}\n<context>\n${content}\n</context>`;
}

/** App 的 Whisper 提示上限 896 位元組，超過整筆轉錄失敗：從尾端裁詞 */
export function formatWhisperPrompt(termList) {
  const kept = [...termList];
  const dropped = [];
  const encoder = new TextEncoder();
  while (kept.length > 0 && encoder.encode(WHISPER_PROMPT_PREFIX + kept.join(", ")).length > MAX_WHISPER_PROMPT_BYTES) {
    dropped.unshift(kept.pop());
  }
  return { prompt: kept.length > 0 ? WHISPER_PROMPT_PREFIX + kept.join(", ") : null, dropped };
}

export function parseTermList(text) {
  const terms = [];
  for (const line of text.split("\n")) {
    const term = line.replace(/^\s*(?:[-*•]\s*|\d+[.)、）]\s*)?/, "").trim();
    if (term && !terms.includes(term)) terms.push(term);
  }
  return terms;
}

async function main() {
  const filterIndex = process.argv.indexOf("--filter");
  const filter = filterIndex > 0 ? new RegExp(process.argv[filterIndex + 1]) : null;
  const isActiveMode = process.argv.includes("--mode") && process.argv[process.argv.indexOf("--mode") + 1] === "active";
  const { items } = loadExperiment();
  const problems = checkScreens(items);
  if (problems.length > 0) throw new Error(`畫面檢查沒過，先修畫面：\n${problems.join("\n")}`);

  const { applyTranscriptTextTransforms: transform } = await import(path.join(ROOT, "src/lib/transcriptTextTransforms.ts"));
  const { buildEnhanceMessages, stripTranscriptTags } = await import(path.join(ROOT, "src/lib/enhanceMessages.ts"));
  const prompts = await import(path.join(ROOT, "src/i18n/prompts.ts"));

  async function enhance(item, arm, transcript, contextContent) {
    const cached = readCache(arm, item.c.id);
    // 積極模式：200 但空輸出不算有效，重送（計分會把空輸出當缺題）
    if (cached?.input === transcript && (!isActiveMode || cached.text)) return;
    const locale = LANG_META[item.c.lang].promptLocale;
    const [system, user] = buildEnhanceMessages(transcript, {
      systemPrompt: prompts.getPromptForModeAndLocale(isActiveMode ? "active" : "minimal", locale),
      promptLocale: locale,
      isRevisedBuiltinPrompt: !isActiveMode, // 與 App 相同：只有精簡模式包 <transcript>
    });
    const systemContent = contextContent === null ? system.content : system.content + buildContextBlock(contextContent);
    assertBudget();
    const result = await chat(systemContent, user.content);
    if (result.text) result.text = transform(isActiveMode ? result.text.trim() : stripTranscriptTags(result.text), LANG_META[item.c.lang].transform);
    writeCache(arm, item.c.id, { input: transcript, context: contextContent, ...result });
    process.stdout.write(`llm ${arm} ${item.c.id} ${result.status}\n`);
  }

  try {
    if (isActiveMode) {
      for (const item of items) {
        if (filter && !filter.test(item.c.id)) continue;
        await enhance(item, "act-A", item.transcript, null);
        await enhance(item, "act-C-helpful", item.transcript, item.screen.helpful);
        await enhance(item, "act-C-misleading", item.transcript, item.screen.misleading);
      }
    } else {
      await runAll(items, filter, enhance, transform);
    }
  } finally {
    // 中途失敗也要記下已花的呼叫，避免像舊用量帳一樣遺失
    const used = readVocabUsageTotal() - usageAtStart;
    const log = { total: previousLog.total + used, runs: [...previousLog.runs, { at: new Date().toISOString(), calls: used, filter: filter?.source ?? null, mode: isActiveMode ? "active" : "minimal" }] };
    fs.writeFileSync(USAGE_LOG, `${JSON.stringify(log, null, 2)}\n`);
    process.stdout.write(`本次 ${used} 次；本實驗累計 ${log.total} / ${EXPERIMENT_CAP}\n`);
  }
}

async function runAll(items, filter, enhance, transform) {
  for (const item of items) {
    if (filter && !filter.test(item.c.id)) continue;
    const { c, screen, transcript } = item;
    await enhance(item, "A", transcript, null);
    await enhance(item, "B", transcript, `App: ${screen.app}`);
    for (const variant of ["helpful", "misleading"]) {
      await enhance(item, `C-${variant}`, transcript, screen[variant]);

      // D：抽詞 → 帶詞重跑 Whisper → 帶同一份詞整理
      let extracted = readCache(`extract-${variant}`, c.id);
      if (!extracted) {
        assertBudget();
        const startedAt = performance.now();
        const result = await chat(EXTRACT_PROMPT, screen[variant], 0);
        extracted = { ...result, terms: result.text ? parseTermList(result.text) : [], elapsedMs: Math.round(performance.now() - startedAt) };
        writeCache(`extract-${variant}`, c.id, extracted);
        process.stdout.write(`extract ${variant} ${c.id} ${result.status} ${extracted.terms.length} 詞\n`);
      }
      const { prompt, dropped } = formatWhisperPrompt(extracted.terms);
      let whisper = readCache(`whisper-D-${variant}`, c.id);
      if (!whisper || whisper.prompt !== prompt) {
        assertBudget();
        const result = await transcribe(c, prompt);
        const raw = result.text ? transform(result.text, LANG_META[c.lang].transform) : "";
        whisper = { prompt, dropped, ...result, raw };
        writeCache(`whisper-D-${variant}`, c.id, whisper);
        process.stdout.write(`whisper D-${variant} ${c.id} ${result.status}\n`);
      }
      if (whisper.status === 200 && whisper.raw) {
        await enhance(item, `D-${variant}`, whisper.raw, extracted.terms.join("\n"));
      }
    }
  }
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  main().catch((error) => {
    process.stderr.write(`${error.message}\n`);
    process.exit(1);
  });
}
