// 在 repo 根目錄執行 node scripts/generate-sync-prompts.mjs
import { createHash } from "node:crypto";
import { writeFileSync } from "node:fs";
import { LANGUAGE_OPTIONS } from "../src/i18n/languageConfig.ts";
import {
  MINIMAL_PROMPTS, getAutoLanguagePrompt, getEditModePromptForLocale, getPromptForModeAndLocale, getVocabularyNoteForLocale,
} from "../src/i18n/prompts.ts";

const byLocale = {};
for (const locale of Object.keys(MINIMAL_PROMPTS).sort()) {
  byLocale[locale] = {
    minimal: getPromptForModeAndLocale("minimal", locale),
    active: getPromptForModeAndLocale("active", locale),
    revisedNote: getVocabularyNoteForLocale(locale, true),
    legacyNote: getVocabularyNoteForLocale(locale, false),
  };
}

// auto 用介面語言的兩種說明句，自訂固定用介面語言的 legacyNote。
const autoByUiLocale = {};
for (const locale of LANGUAGE_OPTIONS.map(({ locale }) => locale).sort()) {
  autoByUiLocale[locale] = {
    minimal: getAutoLanguagePrompt("minimal", locale),
    active: getAutoLanguagePrompt("active", locale),
  };
}

// 手機「選字後用說的改」用電腦版同一份編輯指示。
const editByUiLocale = {};
for (const locale of LANGUAGE_OPTIONS.map(({ locale }) => locale).sort()) {
  editByUiLocale[locale] = getEditModePromptForLocale(locale);
}

// SHA-256 輸入為依檔內鍵順序、無縮排或尾端換行的 content UTF-8 JSON。
const content = { byLocale, autoByUiLocale, editByUiLocale };
const sha256 = createHash("sha256").update(JSON.stringify(content)).digest("hex");
export const promptsJson = JSON.stringify({ sha256, content }, null, 2) + "\n";

if (import.meta.main) {
  writeFileSync("tests/fixtures/sync-alignment/prompts.json", promptsJson);
}
