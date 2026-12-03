import { describe, expect, it } from "vitest";
import en from "../../src/i18n/locales/en.json";
import ja from "../../src/i18n/locales/ja.json";
import ko from "../../src/i18n/locales/ko.json";
import zhCN from "../../src/i18n/locales/zh-CN.json";
import zhTW from "../../src/i18n/locales/zh-TW.json";

describe("錄音到時與保留提示", () => {
  it.each([en, ja, ko, zhCN, zhTW])("五語系具有到時提示、失敗原因與處理按鈕", (locale) => {
    expect(locale.voiceFlow.timeLimit.length).toBeGreaterThan(0);
    expect(locale.voiceFlow.saveFailed).toContain("{reason}");
    expect(locale.voiceFlow.retrySave.length).toBeGreaterThan(0);
    expect(locale.voiceFlow.discard.length).toBeGreaterThan(0);
  });
});
