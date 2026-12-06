// 畫面情境實驗：從凍結題單選 24 題（只讀既有無提示轉錄快取，不呼叫任何 API）
// 用法：node scripts/context-experiment/select.mjs
import fs from "node:fs";
import path from "node:path";
import { countTerm } from "../vocab-benchmark/scoring.mjs";

const ROOT = path.resolve(path.dirname(new URL(import.meta.url).pathname), "../..");
const CASES = path.join(ROOT, "tests/eval/vocab/cases-a.jsonl");
const CACHE = path.join(ROOT, "tests/eval/vocab/results/cache/whisper/none");
const OUT = path.join(ROOT, "tests/eval/context/selected.json");
const LANGS = ["zh-TW", "zh-CN", "en", "ja", "ko", "yue"];
const SEED = 20261206;

// 固定亂數（mulberry32），讓選題可重現
function createRandom(seed) {
  let a = seed >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}

function shuffle(list, random) {
  const copy = [...list];
  for (let i = copy.length - 1; i > 0; i -= 1) {
    const j = Math.floor(random() * (i + 1));
    [copy[i], copy[j]] = [copy[j], copy[i]];
  }
  return copy;
}

const cases = fs.readFileSync(CASES, "utf8").trim().split("\n").map((line) => JSON.parse(line));
const random = createRandom(SEED);
const selected = [];
const shortfall = [];

for (const lang of LANGS) {
  const pool = cases
    .filter((c) => c.lang === lang && !c.selfCorrection && c.entities.length > 0)
    .map((c) => {
      const transcript = JSON.parse(fs.readFileSync(path.join(CACHE, `${c.id}.json`), "utf8")).raw;
      const isTranscriptCorrect = c.entities.every((term) => countTerm(transcript, term) > 0);
      return { c, transcript, isTranscriptCorrect };
    });
  const correct = shuffle(pool.filter((p) => p.isTranscriptCorrect), random);
  const wrong = shuffle(pool.filter((p) => !p.isTranscriptCorrect), random);
  const picked = [...correct.slice(0, 2), ...wrong.slice(0, 2)];
  // 一邊不足 2 題時，用另一邊補到 4 題
  const rest = [...correct.slice(2), ...wrong.slice(2)];
  while (picked.length < 4 && rest.length > 0) picked.push(rest.shift());
  if (picked.length < 4 || correct.length < 2 || wrong.length < 2) {
    shortfall.push({ lang, correct: correct.length, wrong: wrong.length, picked: picked.length });
  }
  for (const p of picked) {
    selected.push({
      id: p.c.id,
      lang: p.c.lang,
      domain: p.c.domain,
      entities: p.c.entities,
      isTranscriptCorrect: p.isTranscriptCorrect,
    });
  }
}

fs.mkdirSync(path.dirname(OUT), { recursive: true });
fs.writeFileSync(OUT, `${JSON.stringify({ seed: SEED, shortfall, cases: selected }, null, 2)}\n`);
console.log(`選了 ${selected.length} 題 → ${path.relative(ROOT, OUT)}`);
for (const s of selected) console.log(`${s.isTranscriptCorrect ? "已對" : "有錯"} ${s.id} ${s.entities.join("、")}`);
if (shortfall.length > 0) console.log("不足：", JSON.stringify(shortfall));
