// @vitest-environment node
import { readFileSync } from "node:fs";
import { expect, it } from "vitest";
import { promptsJson } from "../../scripts/generate-sync-prompts.mjs";
import { buildDesktopOutputs, cases, wrBundle } from "../../scripts/sync-alignment";
import expected from "../fixtures/sync-alignment/expected.json";
import source from "../fixtures/sync-alignment/wr-source.json";

it("所有內建提示詞、auto 與詞庫說明的內容雜湊和檔案逐位元一致", () => {
  const file = readFileSync("tests/fixtures/sync-alignment/prompts.json");
  expect(file.equals(Buffer.from(promptsJson)), "請重跑 node scripts/generate-sync-prompts.mjs").toBe(true);
});

it("桌機固定時間、最近 300 筆原文算出的 wr 與完整同步包一致", () => {
  expect(source.vocabulary.recentRawTexts).toHaveLength(300);
  expect(wrBundle).toStrictEqual(cases.wr.bundle);
});

it("強制轉繁關閉時，從原始逐字稿比對四家送出訊息與 Whisper 最終 prompt", () => {
  for (const input of Object.values(cases)) expect(input.forceTraditional).toBe(false);
  expect(buildDesktopOutputs()).toStrictEqual(expected);
  // CI（ubuntu）上約 7.5 秒，超過預設 5 秒上限
}, 30_000);
