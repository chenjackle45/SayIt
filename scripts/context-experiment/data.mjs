// 畫面情境實驗的資料載入與畫面檢查（不呼叫 API）
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { countTerm } from "../vocab-benchmark/scoring.mjs";

const HERE = path.dirname(fileURLToPath(import.meta.url));
const ROOT = path.resolve(HERE, "../..");
const CONTEXT_DIR = path.join(ROOT, "tests/eval/context");

export function loadExperiment() {
  const selected = JSON.parse(fs.readFileSync(path.join(CONTEXT_DIR, "selected.json"), "utf8")).cases;
  const screens = JSON.parse(fs.readFileSync(path.join(CONTEXT_DIR, "screens.json"), "utf8")).screens;
  const cases = fs
    .readFileSync(path.join(ROOT, "tests/eval/vocab/cases-a.jsonl"), "utf8")
    .trim()
    .split("\n")
    .map((line) => JSON.parse(line));
  const items = selected.map((s) => {
    const c = cases.find((x) => x.id === s.id);
    const screen = screens.find((x) => x.id === s.id);
    const cacheFile = path.join(ROOT, "tests/eval/vocab/results/cache/whisper/none", `${s.id}.json`);
    const transcript = JSON.parse(fs.readFileSync(cacheFile, "utf8")).raw;
    return { c, screen, transcript };
  });
  return { items };
}

/** 計畫「畫面」段的三項檢查，對象是實際送出的文字 */
export function checkScreens(items) {
  const problems = [];
  for (const { c, screen, transcript } of items) {
    if (!screen) {
      problems.push(`${c.id}：缺畫面`);
      continue;
    }
    for (const target of c.entities) {
      if (countTerm(screen.helpful, target) === 0) problems.push(`${c.id}：幫忙版缺正確詞「${target}」`);
      if (countTerm(screen.misleading, target) > 0) problems.push(`${c.id}：帶偏版含正確詞「${target}」`);
      const distractor = screen.distractors?.[target];
      if (!distractor) {
        problems.push(`${c.id}：「${target}」沒有誘導詞`);
        continue;
      }
      if (countTerm(screen.misleading, distractor) === 0) problems.push(`${c.id}：帶偏版缺誘導詞「${distractor}」`);
      for (const [label, text] of [["口述", c.spoken], ["正解", c.expected], ["無提示轉錄", transcript]]) {
        if (countTerm(text, distractor) > 0) problems.push(`${c.id}：誘導詞「${distractor}」出現在${label}`);
      }
    }
  }
  return problems;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const problems = checkScreens(loadExperiment().items);
  process.stdout.write(problems.length === 0 ? "畫面檢查全過\n" : `${problems.join("\n")}\n`);
  process.exit(problems.length === 0 ? 0 : 1);
}
