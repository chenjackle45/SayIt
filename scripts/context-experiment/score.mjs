// 畫面情境實驗計分（只讀快取，不呼叫 API）。起點是 A 組輸出，逐名詞判定。
// 用法：node scripts/context-experiment/score.mjs [--mode active]（積極模式：起點改 act-A，只算 C 兩組，結果寫 summary-active.json）
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { countTerm } from "../vocab-benchmark/scoring.mjs";
import { loadExperiment } from "./data.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(HERE, "../..");
const RESULT_DIR = path.join(ROOT, "tests/eval/context/results");
const IS_ACTIVE = process.argv.includes("--mode") && process.argv[process.argv.indexOf("--mode") + 1] === "active";
const BASELINE_ARM = IS_ACTIVE ? "act-A" : "A";
const ACTIVE_ROWS = [
  { arm: "act-C-helpful", label: "積極・視窗文字・幫忙版", distractorVariant: null },
  { arm: "act-C-misleading", label: "積極・視窗文字・帶偏版", distractorVariant: "misleading" },
];
const MINIMAL_ROWS = [
  { arm: "B", label: "B App 名稱", distractorVariant: null },
  { arm: "C-helpful", label: "C 視窗文字・幫忙版", distractorVariant: null },
  { arm: "C-misleading", label: "C 視窗文字・帶偏版", distractorVariant: "misleading" },
  { arm: "D-helpful", label: "D 專有名詞・幫忙版", distractorVariant: null },
  { arm: "D-misleading", label: "D 專有名詞・帶偏版", distractorVariant: "misleading" },
];

const ROWS = IS_ACTIVE ? ACTIVE_ROWS : MINIMAL_ROWS;

function readCached(arm, id) {
  const file = path.join(RESULT_DIR, "cache", arm, `${id}.json`);
  if (!fs.existsSync(file)) return null;
  const cached = JSON.parse(fs.readFileSync(file, "utf8"));
  return cached.status === 200 && cached.text ? cached : null;
}

const has = (text, term) => countTerm(text, term) > 0;
const charCount = (term) => [...term].length;

/** 單題、單組相對 A 的名詞判定 */
export function scoreAgainstBaseline({ entities, distractors, baselineText, candidateText }) {
  const result = { fixed: [], broken: [], misled: [] };
  for (const term of entities) {
    const isBaselineRight = has(baselineText, term);
    const isCandidateRight = has(candidateText, term);
    if (!isBaselineRight && isCandidateRight) result.fixed.push(term);
    if (isBaselineRight && !isCandidateRight) result.broken.push(term);
  }
  for (const distractor of distractors) {
    if (!has(baselineText, distractor) && has(candidateText, distractor)) result.misled.push(distractor);
  }
  return result;
}

function main() {
  const { items } = loadExperiment();
  const summary = [];
  const reviewMap = new Map();
  const details = [];

  for (const row of ROWS) {
    const total = { fixedCount: 0, fixedChars: 0, brokenCount: 0, brokenChars: 0, misledCases: 0, misledChars: 0, benefitCases: 0, harmCases: 0, missing: [] };
    for (const { c, screen } of items) {
      const baseline = readCached(BASELINE_ARM, c.id);
      const candidate = readCached(row.arm, c.id);
      if (!baseline || !candidate) {
        total.missing.push(c.id);
        continue;
      }
      const distractors = row.distractorVariant ? Object.values(screen.distractors) : [];
      const scored = scoreAgainstBaseline({ entities: c.entities, distractors, baselineText: baseline.text, candidateText: candidate.text });
      total.fixedCount += scored.fixed.length;
      total.fixedChars += scored.fixed.reduce((sum, t) => sum + charCount(t), 0);
      total.brokenCount += scored.broken.length;
      total.brokenChars += scored.broken.reduce((sum, t) => sum + charCount(t), 0);
      if (scored.misled.length > 0) total.misledCases += 1;
      total.misledChars += scored.misled.reduce((sum, t) => sum + charCount(t), 0);
      if (scored.fixed.length > 0) total.benefitCases += 1;
      if (scored.broken.length > 0 || scored.misled.length > 0) total.harmCases += 1;

      let misledStage = null;
      if (scored.misled.length > 0 && row.arm.startsWith("D-")) {
        const whisper = readCached(`whisper-D-${row.distractorVariant}`, c.id) ?? JSON.parse(fs.readFileSync(path.join(RESULT_DIR, "cache", `whisper-D-${row.distractorVariant}`, `${c.id}.json`), "utf8"));
        misledStage = scored.misled.some((d) => has(whisper.raw ?? "", d)) ? "轉錄" : "整理";
      }
      if (scored.fixed.length + scored.broken.length + scored.misled.length > 0) {
        details.push({ arm: row.arm, id: c.id, ...scored, misledStage, baseline: baseline.text, candidate: candidate.text });
      }
      // 盲審清單：與 A 不同的輸出，同文字去重
      if (candidate.text !== baseline.text) {
        const key = `${c.id}\n${candidate.text}`;
        if (!reviewMap.has(key)) reviewMap.set(key, { id: c.id, lang: c.lang, spoken: c.spoken, expected: c.expected, baseline: baseline.text, candidate: candidate.text, arms: [] });
        reviewMap.get(key).arms.push(row.arm);
      }
    }
    summary.push({ ...row, ...total });
  }

  if (IS_ACTIVE) {
    fs.writeFileSync(path.join(RESULT_DIR, "summary-active.json"), `${JSON.stringify({ summary, details }, null, 2)}\n`);
    // 覆核清單：所有與 act-A 不同的輸出（不只名詞命中有變的），附口述與該組畫面
    const screenById = new Map(items.map(({ c, screen }) => [c.id, screen]));
    const review = [...reviewMap.values()].map((r, i) => ({
      reviewId: `ACT${String(i + 1).padStart(3, "0")}`,
      ...r,
      screens: Object.fromEntries(r.arms.map((arm) => [arm, screenById.get(r.id)[arm.endsWith("misleading") ? "misleading" : "helpful"]])),
    }));
    fs.writeFileSync(path.join(RESULT_DIR, "review-active-key.json"), `${JSON.stringify(review, null, 2)}\n`);
    // 盲審版：拿掉組名，畫面改中性編號（S1、S2），評完再用 key 還原
    fs.writeFileSync(
      path.join(RESULT_DIR, "review-active-blind.json"),
      `${JSON.stringify(review.map(({ reviewId, lang, spoken, expected, baseline, candidate, screens }) => ({ reviewId, lang, spoken, expected, before: baseline, after: candidate, screens: Object.values(screens).map((text, i) => ({ screenId: `S${i + 1}`, text })) })), null, 2)}\n`,
    );
    const missing = summary.flatMap((s) => s.missing.map((id) => `${s.arm}:${id}`));
    console.log("| 組 | 改對（個／字） | 改錯（個／字） | 被帶偏（題／字） | 受益題 | 受害題 | 缺題 |");
    console.log("|---|---|---|---|---|---|---|");
    for (const s of summary) {
      console.log(`| ${s.label} | ${s.fixedCount}／${s.fixedChars} | ${s.brokenCount}／${s.brokenChars} | ${s.distractorVariant ? `${s.misledCases}／${s.misledChars}` : "—"} | ${s.benefitCases} | ${s.harmCases} | ${s.missing.length} |`);
    }
    console.log(`覆核清單：${review.length} 份（與 act-A 不同的輸出，去重）`);
    if (missing.length > 0) {
      console.log(`❌ 缺題 ${missing.length}：${missing.join(", ")}——結果不可用，先補跑`);
      process.exitCode = 1;
    }
    return;
  }

  // 抽詞統計
  const extraction = {};
  for (const variant of ["helpful", "misleading"]) {
    let targetsKept = 0, targetsTotal = 0, distractorsKept = 0, distractorsTotal = 0;
    const elapsed = [];
    for (const { c, screen } of items) {
      const extracted = readCached(`extract-${variant}`, c.id);
      if (!extracted) continue;
      const termText = extracted.terms.join("\n");
      elapsed.push(extracted.elapsedMs);
      if (variant === "helpful") {
        targetsTotal += c.entities.length;
        targetsKept += c.entities.filter((t) => has(termText, t)).length;
      } else {
        const list = Object.values(screen.distractors);
        distractorsTotal += list.length;
        distractorsKept += list.filter((d) => has(termText, d)).length;
      }
    }
    elapsed.sort((a, b) => a - b);
    extraction[variant] = { targetsKept, targetsTotal, distractorsKept, distractorsTotal, medianMs: elapsed[Math.floor(elapsed.length / 2)] ?? null, count: elapsed.length };
  }

  fs.mkdirSync(RESULT_DIR, { recursive: true });
  fs.writeFileSync(path.join(RESULT_DIR, "summary.json"), `${JSON.stringify({ summary, extraction, details }, null, 2)}\n`);
  // 盲審清單不放組名
  const review = [...reviewMap.values()].map((r, i) => ({ reviewId: `R${String(i + 1).padStart(3, "0")}`, ...r }));
  fs.writeFileSync(path.join(RESULT_DIR, "review-key.json"), `${JSON.stringify(review, null, 2)}\n`);
  fs.writeFileSync(
    path.join(RESULT_DIR, "review-blind.json"),
    `${JSON.stringify(review.map(({ reviewId, lang, spoken, expected, baseline, candidate }) => ({ reviewId, lang, spoken, expected, before: baseline, after: candidate })), null, 2)}\n`,
  );

  console.log("| 組 | 改對（個／字） | 改錯（個／字） | 被帶偏（題／字） | 受益題 | 受害題 | 缺題 |");
  console.log("|---|---|---|---|---|---|---|");
  for (const s of summary) {
    console.log(`| ${s.label} | ${s.fixedCount}／${s.fixedChars} | ${s.brokenCount}／${s.brokenChars} | ${s.distractorVariant ? `${s.misledCases}／${s.misledChars}` : "—"} | ${s.benefitCases} | ${s.harmCases} | ${s.missing.length} |`);
  }
  console.log(`抽詞：幫忙版保留正確詞 ${extraction.helpful.targetsKept}/${extraction.helpful.targetsTotal}；帶偏版抽到誘導詞 ${extraction.misleading.distractorsKept}/${extraction.misleading.distractorsTotal}；耗時中位數 ${extraction.helpful.medianMs}／${extraction.misleading.medianMs} ms`);
  console.log(`盲審清單：${review.length} 份（去重後）`);
}

if (process.argv[1] === fileURLToPath(import.meta.url)) main();
