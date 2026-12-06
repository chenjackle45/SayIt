// 一次性：用實驗當時的組法（run.mjs enhance()）凍結兩題 C 組實際送出的完整訊息，
// 給 App 實作對照。只讀快取與現有程式，不呼叫 API。
// 用法：node --import ./scripts/vocab-benchmark/ts-resolve.mjs scripts/context-experiment/freeze-messages.mjs
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { LANG_META } from "../vocab-benchmark/run.mjs";
import { CONTEXT_NOTE } from "./run.mjs";
import { loadExperiment } from "./data.mjs";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "../..");
const { buildEnhanceMessages } = await import(path.join(ROOT, "src/lib/enhanceMessages.ts"));
const prompts = await import(path.join(ROOT, "src/i18n/prompts.ts"));

const IDS = ["a-zhTW-law-1", "a-en-tech-1"];
const { items } = loadExperiment();
const cases = IDS.map((id) => {
  const item = items.find((i) => i.c.id === id);
  const cached = JSON.parse(fs.readFileSync(path.join(ROOT, "tests/eval/context/results/cache/C-helpful", `${id}.json`), "utf8"));
  const locale = LANG_META[item.c.lang].promptLocale;
  const [system, user] = buildEnhanceMessages(cached.input, {
    systemPrompt: prompts.getPromptForModeAndLocale("minimal", locale),
    promptLocale: locale,
    isRevisedBuiltinPrompt: true,
  });
  // 與 run.mjs buildContextBlock 逐字相同
  const systemContent = system.content + `\n\n${CONTEXT_NOTE}\n<context>\n${cached.context}\n</context>`;
  return {
    id,
    promptLocale: locale,
    transcript: cached.input,
    screenContext: cached.context,
    messages: [
      { role: "system", content: systemContent },
      { role: user.role, content: user.content },
    ],
  };
});
const out = path.join(ROOT, "tests/fixtures/screen-context-expected-messages.json");
fs.mkdirSync(path.dirname(out), { recursive: true });
fs.writeFileSync(out, `${JSON.stringify({ frozenFrom: "scripts/context-experiment/run.mjs @ f017635（實驗 C 組）", cases }, null, 2)}\n`);
console.log(`寫出 ${out}（${cases.length} 題）`);
