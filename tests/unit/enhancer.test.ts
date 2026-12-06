import { describe, it, expect, vi, beforeEach, afterEach } from "vitest";

const mockFetch = vi.fn();
vi.mock("@tauri-apps/plugin-http", () => ({
  fetch: mockFetch,
}));

vi.mock("../../src/i18n", () => ({
  default: {
    global: {
      locale: { value: "zh-TW" },
      t: (key: string) => key,
    },
  },
}));

vi.mock("../../src/i18n/prompts", () => ({
  getMinimalPromptForLocale: () => "mock-default-prompt",
  getVocabularyNoteForLocale: (locale: string) => `NOTE:${locale}`,
  getPromptForModeAndLocale: (mode: string) =>
    mode === "active" ? "mock-active-prompt" : "mock-default-prompt",
  isKnownDefaultPrompt: (prompt: string) => prompt === "mock-default-prompt",
  MINIMAL_PROMPTS: { "zh-TW": "mock-minimal-zh-tw", en: "mock-minimal-en" },
  ACTIVE_PROMPTS: { "zh-TW": "mock-active-zh-tw", en: "mock-active-en" },
}));

vi.mock("../../src/i18n/languageConfig", () => ({
  FALLBACK_LOCALE: "zh-TW",
}));

const TEST_API_KEY = "test-api-key-123";

function createSuccessResponse(
  content: string,
  usage?: {
    prompt_tokens: number;
    completion_tokens: number;
    total_tokens: number;
    prompt_time: number;
    completion_time: number;
    total_time: number;
  },
) {
  return {
    ok: true,
    json: vi.fn().mockResolvedValue({
      choices: [{ message: { content } }],
      usage,
    }),
  };
}

describe("enhancer.ts", () => {
  beforeEach(() => {
    vi.resetModules();
    mockFetch.mockReset();
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  describe("逐字稿標籤（v0.17）", () => {
    it("[P0] 內建指示：逐字稿包進 <transcript>，輸出抄回的標籤會剝掉", async () => {
      mockFetch.mockResolvedValue(createSuccessResponse("<transcript>\n整理後文字\n</transcript>"));
      const { enhanceText } = await import("../../src/lib/enhancer");
      const result = await enhanceText("原文", TEST_API_KEY, { isRevisedBuiltinPrompt: true });
      const body = JSON.parse(mockFetch.mock.calls[0][1].body);
      expect(body.messages[1].content).toBe("<transcript>\n原文\n</transcript>");
      expect(result.text).toBe("整理後文字");
    });

    it("[P0] 自訂指示：user message 逐字不變，輸出裡的標籤不動", async () => {
      mockFetch.mockResolvedValue(createSuccessResponse("<transcript>保留</transcript>"));
      const { enhanceText } = await import("../../src/lib/enhancer");
      const result = await enhanceText("原文", TEST_API_KEY, { systemPrompt: "自訂" });
      const body = JSON.parse(mockFetch.mock.calls[0][1].body);
      expect(body.messages).toEqual([
        { role: "system", content: "自訂" },
        { role: "user", content: "原文" },
      ]);
      expect(result.text).toBe("<transcript>保留</transcript>");
    });
  });

  describe("正常流程", () => {
    it("[P0] 應回傳 AI 整理後的文字", async () => {
      mockFetch.mockResolvedValue(
        createSuccessResponse("這是整理後的書面語文字。"),
      );

      const { enhanceText } = await import("../../src/lib/enhancer");
      const result = await enhanceText(
        "嗯那個就是我想說的就是這個東西很好用",
        TEST_API_KEY,
      );

      expect(result.text).toBe("這是整理後的書面語文字。");
      expect(result.usage).toBeNull();
    });

    it("[P0] 有 usage 時應回傳解析後的 ChatUsageData", async () => {
      mockFetch.mockResolvedValue(
        createSuccessResponse("整理後文字", {
          prompt_tokens: 100,
          completion_tokens: 50,
          total_tokens: 150,
          prompt_time: 0.2,
          completion_time: 0.3,
          total_time: 0.5,
        }),
      );

      const { enhanceText } = await import("../../src/lib/enhancer");
      const result = await enhanceText("測試輸入文字測試", TEST_API_KEY);

      expect(result.text).toBe("整理後文字");
      expect(result.usage).toEqual({
        promptTokens: 100,
        completionTokens: 50,
        totalTokens: 150,
        promptTimeMs: 200,
        completionTimeMs: 300,
        totalTimeMs: 500,
      });
    });

    it("[P0] 應傳送正確的請求 body 格式", async () => {
      mockFetch.mockResolvedValue(createSuccessResponse("整理後文字"));

      const { enhanceText } = await import("../../src/lib/enhancer");
      await enhanceText("測試輸入文字", TEST_API_KEY);

      const callArgs = mockFetch.mock.calls[0];
      expect(callArgs[0]).toBe(
        "https://api.groq.com/openai/v1/chat/completions",
      );
      expect(callArgs[1].method).toBe("POST");
      expect(callArgs[1].headers["Content-Type"]).toBe("application/json");
      expect(callArgs[1].headers.Authorization).toBe(`Bearer ${TEST_API_KEY}`);

      const body = JSON.parse(callArgs[1].body);
      expect(body.model).toBe("qwen/qwen3.8-27b");
      expect(body.temperature).toBe(0.1);
      // Qwen3.x 預設開 <think> 思考模式，必須明確關閉（省時間、避免逾時）
      expect(body.reasoning_effort).toBe("none");
      expect(body.max_tokens).toBe(8192);
      expect(body.messages).toHaveLength(2);
      expect(body.messages[0].role).toBe("system");
      expect(body.messages[1].role).toBe("user");
      expect(body.messages[1].content).toBe("測試輸入文字");
    });

    it("[P0] Anthropic provider 應使用正確的 URL、header、body 格式", async () => {
      mockFetch.mockResolvedValue({
        ok: true,
        json: vi.fn().mockResolvedValue({
          content: [{ type: "text", text: "Anthropic 整理結果" }],
          usage: { input_tokens: 40, output_tokens: 60 },
        }),
      });

      const { enhanceText } = await import("../../src/lib/enhancer");
      const result = await enhanceText("測試輸入", TEST_API_KEY, {
        modelId: "claude-haiku-4-5-20251001",
      });

      expect(result.text).toBe("Anthropic 整理結果");
      expect(result.usage).toEqual({
        promptTokens: 40,
        completionTokens: 60,
        totalTokens: 100,
        promptTimeMs: undefined,
        completionTimeMs: undefined,
        totalTimeMs: undefined,
      });

      const callArgs = mockFetch.mock.calls[0];
      expect(callArgs[0]).toBe("https://api.anthropic.com/v1/messages");

      const headers = callArgs[1].headers;
      expect(headers["x-api-key"]).toBe(TEST_API_KEY);
      expect(headers["anthropic-version"]).toBe("2023-06-01");
      expect(headers.Authorization).toBeUndefined();

      const body = JSON.parse(callArgs[1].body);
      expect(body.system).toBeDefined();
      expect(body.messages).toHaveLength(1);
      expect(body.messages[0].role).toBe("user");
      expect(body.max_tokens).toBe(8192);
    });

    it("[P0] 應 trim 回傳的文字", async () => {
      mockFetch.mockResolvedValue(
        createSuccessResponse("  整理後文字有空白  \n"),
      );

      const { enhanceText } = await import("../../src/lib/enhancer");
      const result = await enhanceText(
        "原始文字原始文字原始文字",
        TEST_API_KEY,
      );

      expect(result.text).toBe("整理後文字有空白");
    });

    it("[P1] 傳入 signal 時應轉交給 fetch", async () => {
      mockFetch.mockResolvedValue(createSuccessResponse("整理後文字"));

      const { enhanceText } = await import("../../src/lib/enhancer");
      const abortController = new AbortController();
      await enhanceText("測試輸入文字", TEST_API_KEY, {
        signal: abortController.signal,
      });

      const callArgs = mockFetch.mock.calls[0];
      expect(callArgs[1].signal).toBe(abortController.signal);
    });
  });

  describe("API Key 驗證", () => {
    it("[P0] 空 API Key 應拋出錯誤", async () => {
      const { enhanceText } = await import("../../src/lib/enhancer");
      await expect(enhanceText("測試文字", "")).rejects.toThrow(
        "API Key not configured",
      );
    });

    it("[P0] 純空白 API Key 應拋出錯誤", async () => {
      const { enhanceText } = await import("../../src/lib/enhancer");
      await expect(enhanceText("測試文字", "   ")).rejects.toThrow(
        "API Key not configured",
      );
    });
  });

  describe("空 choices 回應", () => {
    it("[P0] choices 陣列為空時應回傳原始文字", async () => {
      mockFetch.mockResolvedValue({
        ok: true,
        json: vi.fn().mockResolvedValue({ choices: [] }),
      });

      const { enhanceText } = await import("../../src/lib/enhancer");
      const result = await enhanceText("原始口語文字測試", TEST_API_KEY);

      expect(result.text).toBe("原始口語文字測試");
    });

    it("[P0] message content 為空字串時應回傳原始文字", async () => {
      mockFetch.mockResolvedValue({
        ok: true,
        json: vi.fn().mockResolvedValue({
          choices: [{ message: { content: "" } }],
        }),
      });

      const { enhanceText } = await import("../../src/lib/enhancer");
      const result = await enhanceText("原始口語文字測試", TEST_API_KEY);

      expect(result.text).toBe("原始口語文字測試");
    });
  });

  describe("HTTP 錯誤處理", () => {
    it("[P0] HTTP 非 200 應拋出 EnhancerApiError", async () => {
      mockFetch.mockResolvedValue({
        ok: false,
        status: 401,
        statusText: "Unauthorized",
        text: vi.fn().mockResolvedValue("error body"),
      });

      const { enhanceText, EnhancerApiError } = await import(
        "../../src/lib/enhancer"
      );
      const error = await enhanceText(
        "測試文字測試文字測試",
        TEST_API_KEY,
      ).catch((e: unknown) => e);
      expect(error).toBeInstanceOf(EnhancerApiError);
      expect((error as InstanceType<typeof EnhancerApiError>).statusCode).toBe(
        401,
      );
    });

    it("[P0] HTTP 500 應拋出 EnhancerApiError", async () => {
      mockFetch.mockResolvedValue({
        ok: false,
        status: 500,
        statusText: "Internal Server Error",
        text: vi.fn().mockResolvedValue("server error"),
      });

      const { enhanceText, EnhancerApiError } = await import(
        "../../src/lib/enhancer"
      );
      const error = await enhanceText(
        "測試文字測試文字測試",
        TEST_API_KEY,
      ).catch((e: unknown) => e);
      expect(error).toBeInstanceOf(EnhancerApiError);
      expect((error as InstanceType<typeof EnhancerApiError>).statusCode).toBe(
        500,
      );
    });

    it("[P0] 網路錯誤應自然拋出", async () => {
      mockFetch.mockRejectedValue(new TypeError("Failed to fetch"));

      const { enhanceText } = await import("../../src/lib/enhancer");
      await expect(
        enhanceText("測試文字測試文字測試", TEST_API_KEY),
      ).rejects.toThrow("Failed to fetch");
    });
  });

  describe("自訂 prompt 與上下文注入 (Story 2.2)", () => {
    it("[P0] 傳入自訂 systemPrompt 應使用自訂 prompt", async () => {
      mockFetch.mockResolvedValue(createSuccessResponse("整理後文字"));

      const { enhanceText } = await import("../../src/lib/enhancer");
      await enhanceText("測試輸入文字", TEST_API_KEY, {
        systemPrompt: "你是一個英文助手",
      });

      const callArgs = mockFetch.mock.calls[0];
      const body = JSON.parse(callArgs[1].body);
      expect(body.messages[0].content).toBe("你是一個英文助手");
    });

    it("[P0] 不傳 options 應使用 getDefaultSystemPrompt", async () => {
      mockFetch.mockResolvedValue(createSuccessResponse("整理後文字"));

      const { enhanceText, getDefaultSystemPrompt } = await import(
        "../../src/lib/enhancer"
      );
      await enhanceText("測試輸入文字", TEST_API_KEY);

      const callArgs = mockFetch.mock.calls[0];
      const body = JSON.parse(callArgs[1].body);
      expect(body.messages[0].content).toBe(getDefaultSystemPrompt());
    });

    it("[P0] vocabularyTermList 應注入 <vocabulary> 標籤", async () => {
      mockFetch.mockResolvedValue(createSuccessResponse("整理後文字"));

      const { enhanceText } = await import("../../src/lib/enhancer");
      await enhanceText("測試輸入文字", TEST_API_KEY, {
        vocabularyTermList: ["TypeScript", "Vue.js", "Tauri"],
      });

      const callArgs = mockFetch.mock.calls[0];
      const body = JSON.parse(callArgs[1].body);
      expect(body.messages[0].content).toContain(
        "<vocabulary>\nTypeScript, Vue.js, Tauri\n</vocabulary>",
      );
    });

    it("[P0] #84 promptLocale 選項 → 送出的指示帶該語言說明句", async () => {
      mockFetch.mockResolvedValue(createSuccessResponse("整理後文字"));

      const { enhanceText } = await import("../../src/lib/enhancer");
      await enhanceText("測試輸入文字", TEST_API_KEY, {
        vocabularyTermList: ["Anny"],
        promptLocale: "ja",
      });

      const body = JSON.parse(mockFetch.mock.calls[0][1].body);
      expect(body.messages[0].content).toContain(
        "NOTE:ja\n<vocabulary>\nAnny\n</vocabulary>",
      );
    });

    it("[P0] 空 vocabularyTermList 不應注入 <vocabulary> 標籤", async () => {
      mockFetch.mockResolvedValue(createSuccessResponse("整理後文字"));

      const { enhanceText } = await import("../../src/lib/enhancer");
      await enhanceText("測試輸入文字", TEST_API_KEY, {
        vocabularyTermList: [],
      });

      const callArgs = mockFetch.mock.calls[0];
      const body = JSON.parse(callArgs[1].body);
      expect(body.messages[0].content).not.toContain("<vocabulary>");
    });
  });

  describe("buildSystemPrompt (Story 2.2)", () => {
    it("[P0] 應正確組裝 vocabulary", async () => {
      const { buildSystemPrompt } = await import("../../src/lib/enhancer");
      const result = buildSystemPrompt("基礎 prompt", ["詞彙A", "詞彙B"]);

      expect(result).toBe(
        "基礎 prompt\n\nNOTE:zh-TW\n<vocabulary>\n詞彙A, 詞彙B\n</vocabulary>",
      );
    });

    it("[P0] #84 說明句用指定的指示語言、緊接在清單前", async () => {
      const { buildSystemPrompt } = await import("../../src/lib/enhancer");
      const result = buildSystemPrompt("基礎 prompt", ["Anny"], "en");

      expect(result).toBe(
        "基礎 prompt\n\nNOTE:en\n<vocabulary>\nAnny\n</vocabulary>",
      );
    });

    it("[P0] #84 無字典時不加說明句、輸出與基礎 prompt 逐字相同", async () => {
      const { buildSystemPrompt } = await import("../../src/lib/enhancer");

      expect(buildSystemPrompt("基礎 prompt", [], "en")).toBe("基礎 prompt");
      expect(buildSystemPrompt("基礎 prompt", undefined, "en")).toBe(
        "基礎 prompt",
      );
    });

    it("[P0] vocabulary 為空時只回傳基礎 prompt", async () => {
      const { buildSystemPrompt } = await import("../../src/lib/enhancer");
      const result = buildSystemPrompt("基礎 prompt", []);

      expect(result).toBe("基礎 prompt");
    });

    it("[P0] 有 vocabulary 時應包含 vocabulary 標籤", async () => {
      const { buildSystemPrompt } = await import("../../src/lib/enhancer");
      const result = buildSystemPrompt("基礎 prompt", ["詞彙"]);

      expect(result).toContain("<vocabulary>");
    });

    it("[P0] 無 vocabulary 時不應有 vocabulary 標籤", async () => {
      const { buildSystemPrompt } = await import("../../src/lib/enhancer");
      const result = buildSystemPrompt("基礎 prompt");

      expect(result).not.toContain("<vocabulary>");
    });
  });

  describe("大量詞彙截取 (Story 3.2)", () => {
    it("[P0] buildSystemPrompt 應截取最多 50 個詞彙", async () => {
      const { buildSystemPrompt } = await import("../../src/lib/enhancer");
      const largeTermList = Array.from(
        { length: 70 },
        (_, i) => `Term${i + 1}`,
      );

      const result = buildSystemPrompt("基礎 prompt", largeTermList);

      expect(result).toContain("Term1");
      expect(result).toContain("Term50");
      expect(result).not.toContain("Term51");
    });

    it("[P0] 恰好 50 個詞彙應全部包含", async () => {
      const { buildSystemPrompt } = await import("../../src/lib/enhancer");
      const exactTermList = Array.from(
        { length: 50 },
        (_, i) => `Term${i + 1}`,
      );

      const result = buildSystemPrompt("基礎 prompt", exactTermList);

      expect(result).toContain("Term1");
      expect(result).toContain("Term50");
    });
  });

  describe("stripReasoningTags", () => {
    it("[P0] 應移除 <think> 標籤及其內容", async () => {
      const { stripReasoningTags } = await import("../../src/lib/enhancer");
      const input = "<think>\n這是思考過程\n</think>\n整理後的文字";
      expect(stripReasoningTags(input)).toBe("整理後的文字");
    });

    it("[P0] 無 <think> 標籤時應原樣回傳", async () => {
      const { stripReasoningTags } = await import("../../src/lib/enhancer");
      expect(stripReasoningTags("純文字內容")).toBe("純文字內容");
    });

    it("[P1] 應處理多個 <think> 區塊", async () => {
      const { stripReasoningTags } = await import("../../src/lib/enhancer");
      const input = "<think>思考1</think>結果1<think>思考2</think>結果2";
      expect(stripReasoningTags(input)).toBe("結果1結果2");
    });

    it("[P0] reasoning model 回應應只保留最終輸出", async () => {
      mockFetch.mockResolvedValueOnce(
        createSuccessResponse(
          "<think>\n分析語意...\n確認修正方向\n</think>\n這是整理後的書面文字",
        ),
      );
      const { enhanceText } = await import("../../src/lib/enhancer");
      const result = await enhanceText("口語轉錄", TEST_API_KEY);
      expect(result.text).toBe("這是整理後的書面文字");
    });
  });

  describe("整理結果套用原文轉換（#83）", () => {
    const SIMPLIFIED = "请帮我把这份报告寄给张经理，然后提醒他礼拜五之前要回信。";
    const TRADITIONAL = "請幫我把這份報告寄給張經理，然後提醒他禮拜五之前要回信。";

    it.each(["zh-TW", "yue"])(
      "[P0] transcriptLocale=%s 時簡體輸出轉成繁體",
      async (locale) => {
        mockFetch.mockResolvedValue(createSuccessResponse(SIMPLIFIED));
        const { enhanceText } = await import("../../src/lib/enhancer");
        const result = await enhanceText("原文", TEST_API_KEY, {
          transcriptLocale: locale,
        });
        expect(result.text).toBe(TRADITIONAL);
      },
    );

    it.each([["en"], ["zh-CN"], [undefined]])(
      "[P0] transcriptLocale=%s 時輸出原樣保留",
      async (locale) => {
        mockFetch.mockResolvedValue(createSuccessResponse(SIMPLIFIED));
        const { enhanceText } = await import("../../src/lib/enhancer");
        const result = await enhanceText("原文", TEST_API_KEY, {
          transcriptLocale: locale,
        });
        expect(result.text).toBe(SIMPLIFIED);
      },
    );

    it("[P1] 空回應退回原文時不轉換（isRawFallback）", async () => {
      mockFetch.mockResolvedValue(createSuccessResponse(""));
      const { enhanceText } = await import("../../src/lib/enhancer");
      const result = await enhanceText(SIMPLIFIED, TEST_API_KEY, {
        transcriptLocale: "zh-TW",
      });
      expect(result.isRawFallback).toBe(true);
      expect(result.text).toBe(SIMPLIFIED);
    });
  });

  describe("Timeout 處理", () => {
    it("[P0] Groq 5 秒仍在等待、超過 15 秒才拋出逾時錯誤（#94）", async () => {
      vi.useFakeTimers();

      mockFetch.mockImplementation(
        () =>
          new Promise((resolve) => {
            setTimeout(() => resolve(createSuccessResponse("晚了")), 20000);
          }),
      );

      const { enhanceText } = await import("../../src/lib/enhancer");
      let settledError: unknown = "pending";
      const promise = enhanceText("測試文字測試文字測試", TEST_API_KEY).catch((err) => {
        settledError = err;
      });

      await vi.advanceTimersByTimeAsync(5000);
      expect(settledError).toBe("pending");

      await vi.advanceTimersByTimeAsync(10000);
      await promise;
      expect(settledError).toBeInstanceOf(Error);
      expect((settledError as Error).message).toBe("Enhancement timeout");
      expect((settledError as Error & { code?: string }).code).toBe("ENHANCEMENT_TIMEOUT");

      vi.useRealTimers();
    });
  });

  describe("getDefaultSystemPrompt 多語言", () => {
    it("[P0] 應透過 getMinimalPromptForLocale 回傳當前 locale 的預設 prompt", async () => {
      const { getDefaultSystemPrompt } = await import("../../src/lib/enhancer");
      const result = getDefaultSystemPrompt();

      expect(result).toBe("mock-default-prompt");
    });
  });

  describe("Prompt mode 相關函式", () => {
    it("[P0] getPromptForModeAndLocale('minimal', 'zh-TW') 應回傳精簡版 prompt", async () => {
      // 這裡用 mock，但驗證 mode 參數被正確傳遞
      const { getPromptForModeAndLocale } = await import(
        "../../src/i18n/prompts"
      );
      const result = getPromptForModeAndLocale("minimal", "zh-TW");
      expect(result).toBe("mock-default-prompt");
    });

    it("[P0] getPromptForModeAndLocale('active', 'en') 應回傳積極版 prompt", async () => {
      const { getPromptForModeAndLocale } = await import(
        "../../src/i18n/prompts"
      );
      const result = getPromptForModeAndLocale("active", "en");
      expect(result).toBe("mock-active-prompt");
    });

    it("[P0] isKnownDefaultPrompt 應識別預設 prompt", async () => {
      const { isKnownDefaultPrompt } = await import("../../src/i18n/prompts");
      expect(isKnownDefaultPrompt("mock-default-prompt")).toBe(true);
    });

    it("[P1] isKnownDefaultPrompt 對自訂 prompt 應回傳 false", async () => {
      const { isKnownDefaultPrompt } = await import("../../src/i18n/prompts");
      expect(isKnownDefaultPrompt("my custom prompt")).toBe(false);
    });
  });

  describe("EnhancerApiError 結構化錯誤", () => {
    it("[P0] 應具備正確的 statusCode、name 與 body 屬性", async () => {
      const { EnhancerApiError } = await import("../../src/lib/enhancer");
      const error = new EnhancerApiError(
        429,
        "Too Many Requests",
        "rate limited",
      );

      expect(error.statusCode).toBe(429);
      expect(error.name).toBe("EnhancerApiError");
      expect(error.body).toBe("rate limited");
      expect(error.message).toBe(
        "Enhancement API error: 429 Too Many Requests",
      );
    });

    it("[P0] 應為 Error 的 instance", async () => {
      const { EnhancerApiError } = await import("../../src/lib/enhancer");
      const error = new EnhancerApiError(503, "Service Unavailable", "");

      expect(error).toBeInstanceOf(Error);
    });
  });
});

describe("enhanceWithAnomalyGuard", () => {
  beforeEach(() => {
    vi.resetModules();
    mockFetch.mockReset();
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it("[P1] 正常整理（無長度爆炸）→ wasAnomalous=false 並採用整理結果", async () => {
    mockFetch.mockResolvedValue(
      createSuccessResponse("這是一段整理後的書面語文字。"),
    );
    const { enhanceWithAnomalyGuard } = await import("../../src/lib/enhancer");
    const result = await enhanceWithAnomalyGuard(
      "這是一段整理後的書面語文字",
      TEST_API_KEY,
    );
    expect(result.wasAnomalous).toBe(false);
    expect(result.text).toBe("這是一段整理後的書面語文字。");
    expect(mockFetch).toHaveBeenCalledTimes(1);
  });

  it("[P1] 持續長度爆炸 → 重試後 fallback 回 rawText 並標記 wasAnomalous", async () => {
    mockFetch.mockResolvedValue(createSuccessResponse("爆".repeat(50)));
    const { enhanceWithAnomalyGuard } = await import("../../src/lib/enhancer");
    const result = await enhanceWithAnomalyGuard("短文", TEST_API_KEY, undefined, 3);
    expect(result.wasAnomalous).toBe(true);
    expect(result.text).toBe("短文");
    // 1 次初始 + 3 次重試
    expect(mockFetch).toHaveBeenCalledTimes(4);
  });

  it("[P1] 首次長度爆炸、重試後正常 → 採用正常結果", async () => {
    mockFetch
      .mockResolvedValueOnce(createSuccessResponse("爆".repeat(50)))
      .mockResolvedValueOnce(createSuccessResponse("正常整理後的文字"));
    const { enhanceWithAnomalyGuard } = await import("../../src/lib/enhancer");
    const result = await enhanceWithAnomalyGuard(
      "一段原始口語文字",
      TEST_API_KEY,
      undefined,
      3,
    );
    expect(result.wasAnomalous).toBe(false);
    expect(result.text).toBe("正常整理後的文字");
    expect(mockFetch).toHaveBeenCalledTimes(2);
  });

  it("[P1] LLM 回空內容 → wasEmptyResponse=true、text 為原文（呼叫端據此保留既有結果）", async () => {
    mockFetch.mockResolvedValue(createSuccessResponse(""));
    const { enhanceWithAnomalyGuard } = await import("../../src/lib/enhancer");
    const result = await enhanceWithAnomalyGuard("一段原始口語文字", TEST_API_KEY);
    expect(result.wasEmptyResponse).toBe(true);
    expect(result.wasAnomalous).toBe(false);
    expect(result.wasDrift).toBe(false);
    expect(result.text).toBe("一段原始口語文字");
  });

  it("[P1] 只有 <think> 區塊、去掉後為空 → 同樣視為空回應", async () => {
    mockFetch.mockResolvedValue(createSuccessResponse("<think>想一想</think>"));
    const { enhanceWithAnomalyGuard } = await import("../../src/lib/enhancer");
    const result = await enhanceWithAnomalyGuard("一段原始口語文字", TEST_API_KEY);
    expect(result.wasEmptyResponse).toBe(true);
  });

  it("[P1] 語意飄移（整理結果與原文幾乎不相干）→ wasDrift=true、不 fallback、保留整理文字供拒絕", async () => {
    mockFetch.mockResolvedValue(
      createSuccessResponse("股票市場今日收盤下跌"),
    );
    const { enhanceWithAnomalyGuard } = await import("../../src/lib/enhancer");
    const result = await enhanceWithAnomalyGuard(
      "今天天氣很好適合出門散步",
      TEST_API_KEY,
    );
    expect(result.wasAnomalous).toBe(false);
    expect(result.wasDrift).toBe(true);
    expect(result.driftOverlapRatio).toBeLessThan(0.2);
  });

  it("[P0] #83 繁中原文＋模型輸出簡體 → wasDrift=false、結果轉成繁體", async () => {
    mockFetch.mockResolvedValue(
      createSuccessResponse(
        "今天开会讨论了下个月的行销预算。业务部门希望增加广告费用，财务部门则认为应该先检视过去三个月的转换率。",
      ),
    );
    const { enhanceWithAnomalyGuard } = await import("../../src/lib/enhancer");
    const result = await enhanceWithAnomalyGuard(
      "今天開會討論了下個月的行銷預算業務部門希望增加廣告費用財務部門則認為應該先檢視過去三個月的轉換率",
      TEST_API_KEY,
      { transcriptLocale: "zh-TW" },
    );
    expect(result.wasDrift).toBe(false);
    expect(result.text).toBe(
      "今天開會討論了下個月的行銷預算。業務部門希望增加廣告費用，財務部門則認為應該先檢視過去三個月的轉換率。",
    );
  });

  it("[P1] 正常整理（高 bigram 重疊）→ wasDrift=false", async () => {
    mockFetch.mockResolvedValue(
      createSuccessResponse("這是一段整理後的書面語文字。"),
    );
    const { enhanceWithAnomalyGuard } = await import("../../src/lib/enhancer");
    const result = await enhanceWithAnomalyGuard(
      "這是一段整理後的書面語文字",
      TEST_API_KEY,
    );
    expect(result.wasDrift).toBe(false);
  });
});


describe("階段 1：每次 HTTP（含整理重試）即時取鑰", () => {
  beforeEach(() => { vi.resetModules(); mockFetch.mockReset(); });
  it("整理異常重試採用另一台剛換的金鑰", async () => {
    const { enhanceWithAnomalyGuard } = await import("../../src/lib/enhancer");
    const source = vi.fn().mockResolvedValueOnce("old-key").mockResolvedValueOnce("new-key");
    mockFetch.mockResolvedValueOnce(createSuccessResponse("異常內容".repeat(300))).mockResolvedValueOnce(createSuccessResponse("原始內容"));
    await enhanceWithAnomalyGuard("原始內容", source, undefined, 1);
    expect(source).toHaveBeenCalledTimes(2);
    expect(mockFetch.mock.calls[0][1].headers.Authorization).toBe("Bearer old-key");
    expect(mockFetch.mock.calls[1][1].headers.Authorization).toBe("Bearer new-key");
  });
  it("另一台刪除後，重試停止送 HTTP", async () => {
    const { enhanceWithAnomalyGuard } = await import("../../src/lib/enhancer");
    const source = vi.fn().mockResolvedValueOnce("old-key").mockResolvedValueOnce("");
    mockFetch.mockResolvedValueOnce(createSuccessResponse("異常內容".repeat(300)));
    await expect(enhanceWithAnomalyGuard("原始內容", source, undefined, 1)).rejects.toThrow("API Key not configured");
    expect(mockFetch).toHaveBeenCalledTimes(1);
  });
  it("鑰匙圈讀取錯誤不送 HTTP，也不轉成未設定", async () => {
    const { enhanceText } = await import("../../src/lib/enhancer");
    const { ApiKeyReadError } = await import("../../src/lib/apiKeyError");
    const error = new ApiKeyReadError("-25308");
    await expect(enhanceText("原始內容", async () => { throw error; })).rejects.toBe(error);
    expect(mockFetch).not.toHaveBeenCalled();
  });
});
