// 手動重建桌機標準答案：node scripts/generate-sync-expected.mjs
import { writeFileSync } from "node:fs";
import { runnerImport } from "vite";

const { module: { cases, wrBundle, buildDesktopOutputs } } =
  await runnerImport("./scripts/sync-alignment.ts", { configFile: false });
cases.wr.bundle = wrBundle;
const expected = buildDesktopOutputs();
writeFileSync("tests/fixtures/sync-alignment/cases.json", JSON.stringify(cases, null, 2) + "\n");
writeFileSync("tests/fixtures/sync-alignment/expected.json", JSON.stringify(expected, null, 2) + "\n");
