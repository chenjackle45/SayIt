import { defineStore } from "pinia";
import { computed, ref } from "vue";
import { getDatabase } from "../lib/database";
import { extractErrorMessage } from "../lib/errorUtils";
import { captureError } from "../lib/sentry";
import { emitEvent, VOCABULARY_CHANGED } from "../composables/useTauriEvents";
import type {
  ImportResult,
  VocabularyEntry,
  VocabularyExportEntry,
  VocabularySource,
  VocabularyReplacementEntry,
  VocabularySnapshot,
} from "../types/vocabulary";
import {
  MAX_IMPORT_ENTRIES,
  MAX_IMPORT_FILE_BYTES,
  parseImportContent,
  serializeExport,
} from "../lib/vocabularyTransfer";
import type { VocabularyChangedPayload } from "../types/events";
import i18n from "../i18n";
import { selectWhisperVocabulary, selectAiVocabulary } from "../lib/vocabularySelection";
import { buildCleanupCandidates } from "../lib/vocabularyCleanup";
import type { LearnedVocabularyPair } from "../lib/vocabularyLearning";

/** 匯入時每批 upsert 的詞條數（500 × 4 個參數，遠低於 SQLite 變數上限） */
const IMPORT_BATCH_SIZE = 500;

/** 供 view 顯示上限用（view 不直接碰 lib） */
export const DICTIONARY_IMPORT_MAX_FILE_BYTES = MAX_IMPORT_FILE_BYTES;
export const DICTIONARY_IMPORT_MAX_ENTRIES = MAX_IMPORT_ENTRIES;

/**
 * 送進語音辨識與 AI 整理提示的字典詞：手動加的詞優先（含匯入的詞），
 * 同類內照權重、再照新舊。名額有限，被聽錯的手動詞很難靠權重排進去（#84）。
 */
export const TOP_TERM_LIST_SQL =
  "SELECT term FROM vocabulary ORDER BY CASE WHEN source = 'manual' THEN 0 ELSE 1 END, weight DESC, created_at DESC LIMIT $1";

/** 字典頁搜尋（#81）：大小寫不敏感的包含比對；空字串＝不篩選 */
export function matchesTermQuery(term: string, query: string): boolean {
  const normalizedQuery = query.trim().toLowerCase();
  return term.toLowerCase().includes(normalizedQuery);
}

interface RawVocabularyRow {
  id: string;
  term: string;
  weight: number;
  source: string;
  is_reviewed: number;
  created_at: string;
  correction_count: number;
  last_corrected_at: string | null;
}

function mapRowToEntry(row: RawVocabularyRow): VocabularyEntry {
  return {
    id: row.id,
    term: row.term,
    weight: row.weight,
    source: row.source as VocabularySource,
    isReviewed: row.is_reviewed === 1,
    createdAt: row.created_at,
    correctionCount: row.correction_count,
    lastCorrectedAt: row.last_corrected_at,
  };
}

export const useVocabularyStore = defineStore("vocabulary", () => {
  const termList = ref<VocabularyEntry[]>([]);
  const suggestedReplacementList = ref<(VocabularyReplacementEntry & { term: string })[]>([]);
  const isLoading = ref(false);
  const inboxTermList = computed(() => termList.value.filter((entry) => entry.source === "ai" && !entry.isReviewed));
  const inboxCount = computed(() => inboxTermList.value.length + suggestedReplacementList.value.length);

  const termCount = computed(() => termList.value.length);

  function isDuplicateTerm(term: string): boolean {
    const normalizedInput = term.trim().toLowerCase();
    return termList.value.some(
      (entry) => entry.term.trim().toLowerCase() === normalizedInput,
    );
  }

  async function fetchTermList() {
    isLoading.value = true;
    try {
      const db = getDatabase();
      const rows = await db.select<RawVocabularyRow[]>(
        "SELECT id, term, weight, source, created_at, is_reviewed, correction_count, last_corrected_at FROM vocabulary ORDER BY weight DESC, created_at DESC",
      );
      const replacements = await db.select<(VocabularyReplacementEntry & { term: string })[]>(
        `SELECT r.id, r.vocabulary_id AS vocabularyId, r.misheard, r.hit_count AS hitCount,
          r.status, r.created_at AS createdAt, r.updated_at AS updatedAt, v.term
         FROM vocabulary_replacements r JOIN vocabulary v ON v.id = r.vocabulary_id
         WHERE r.status = 'suggested' ORDER BY r.created_at, r.id`,
      );
      termList.value = rows.map(mapRowToEntry);
      suggestedReplacementList.value = replacements;
    } catch (error) {
      console.error(
        `[vocabulary-store] fetchTermList failed: ${extractErrorMessage(error)}`,
      );
      captureError(error, { source: "vocabulary", step: "fetch" });
      throw error;
    } finally {
      isLoading.value = false;
    }
  }

  async function addTerm(term: string) {
    const trimmedTerm = term.trim();
    if (!trimmedTerm) return;

    if (isDuplicateTerm(trimmedTerm)) {
      throw new Error(i18n.global.t("dictionary.duplicateEntry"));
    }

    const id = crypto.randomUUID();
    try {
      const db = getDatabase();
      await db.execute(
        "INSERT INTO vocabulary (id, term, source, is_reviewed) VALUES ($1, $2, 'manual', 1)",
        [id, trimmedTerm],
      );
      await fetchTermList();
      void emitEvent(VOCABULARY_CHANGED, {
        action: "added",
        term: trimmedTerm,
      } satisfies VocabularyChangedPayload);
    } catch (error) {
      const message = extractErrorMessage(error);
      if (message.includes("UNIQUE")) {
        throw new Error(i18n.global.t("dictionary.duplicateEntry"), {
          cause: error,
        });
      }
      console.error(`[vocabulary-store] addTerm failed: ${message}`);
      captureError(error, { source: "vocabulary", step: "add" });
      throw error;
    }
  }

  async function removeTerm(id: string) {
    const entry = termList.value.find((e) => e.id === id);
    if (!entry) return;

    try {
      const db = getDatabase();
      await db.execute("DELETE FROM vocabulary WHERE id = $1", [id]);
      await fetchTermList();
      void emitEvent(VOCABULARY_CHANGED, {
        action: "removed",
        term: entry.term,
      } satisfies VocabularyChangedPayload);
    } catch (error) {
      console.error(
        `[vocabulary-store] removeTerm failed: ${extractErrorMessage(error)}`,
      );
      captureError(error, { source: "vocabulary", step: "remove" });
      throw error;
    }
  }

  async function getCleanupCandidates() {
    await fetchTermList();
    const applied = await getDatabase().select<{ vocabulary_id: string }[]>(
      "SELECT DISTINCT vocabulary_id FROM vocabulary_replacements WHERE status = 'applied'",
    );
    return buildCleanupCandidates(termList.value, applied.map((row) => row.vocabulary_id));
  }

  async function markTermReviewed(id: string) {
    await getDatabase().execute("UPDATE vocabulary SET is_reviewed = 1 WHERE id = $1", [id]);
    await refreshInbox();
  }

  async function removeTermWithUndo(id: string, cleanupEntry?: VocabularyEntry): Promise<VocabularySnapshot | null> {
    const db = getDatabase();
    let guard = "";
    const params: (string | number)[] = [id];
    if (cleanupEntry) {
      const [{ terms }] = await db.select<{ terms: string }[]>(
        "SELECT json_group_array(term) AS terms FROM (SELECT term FROM vocabulary ORDER BY term)",
      );
      if ((JSON.parse(terms) as string[]).filter((term) => term.toLowerCase() === cleanupEntry.term.toLowerCase()).length !== 1) return null;
      guard = ` AND source = 'ai' AND correction_count < 2
        AND NOT EXISTS (SELECT 1 FROM vocabulary_replacements r WHERE r.vocabulary_id = vocabulary_snapshots.id AND r.status = 'applied')
        AND (SELECT json_group_array(term) FROM (SELECT term FROM vocabulary ORDER BY term)) = $2`;
      params.push(terms);
    }
    const rows = await db.select<(RawVocabularyRow & { replacements: string })[]>(
      `DELETE FROM vocabulary_snapshots WHERE id = $1${guard} RETURNING *`, params,
    );
    if (rows.length === 0) return null;
    const snapshot = { entry: mapRowToEntry(rows[0]), replacements: JSON.parse(rows[0].replacements) };
    await refreshInbox();
    return snapshot;
  }

  async function restoreTerm(snapshot: VocabularySnapshot) {
    const { entry, replacements } = snapshot;
    const db = getDatabase();
    while (true) {
      // 大小寫比對沿用 JS 的 Unicode 語意；SQLite lower 只處理 ASCII。
      const [{ terms }] = await db.select<{ terms: string }[]>(
        "SELECT json_group_array(term) AS terms FROM (SELECT term FROM vocabulary ORDER BY term)",
      );
      if ((JSON.parse(terms) as string[]).some((term) => term.toLowerCase() === entry.term.toLowerCase())) {
        throw new Error(i18n.global.t("dictionary.inbox.restoreConflict"));
      }
      const restored = await db.select<{ id: string }[]>(
        `INSERT INTO vocabulary_snapshots
          (id, term, source, weight, created_at, is_reviewed, correction_count, last_corrected_at, replacements)
         SELECT $1, $2, $3, $4, $5, $6, $7, $8, $9
         WHERE (SELECT json_group_array(term) FROM (SELECT term FROM vocabulary ORDER BY term)) = $10
         RETURNING id`,
        [entry.id, entry.term, entry.source, entry.weight, entry.createdAt, Number(entry.isReviewed),
          entry.correctionCount, entry.lastCorrectedAt, JSON.stringify(replacements), terms],
      );
      // HUD 若在讀寫間改了詞集合，這次不寫入，重讀後再判斷同名。
      if (restored.length > 0) break;
    }
    await refreshInbox();
  }

  async function applyReplacement(id: string) {
    await getDatabase().execute("UPDATE vocabulary_replacements SET status = 'applied', updated_at = datetime('now') WHERE id = $1", [id]);
    await refreshInbox();
  }

  async function dismissReplacement(id: string) {
    await getDatabase().execute("UPDATE vocabulary_replacements SET status = 'dismissed', updated_at = datetime('now') WHERE id = $1", [id]);
    await refreshInbox();
  }

  async function refreshInbox() {
    try {
      await fetchTermList();
    } catch {
      // 寫入已提交；讀取錯誤由 fetchTermList 記錄，仍保留操作結果並通知其他視窗。
    }
    emitVocabularyChanged();
  }

  /** 改詞（#81）：改 term 並轉為手動詞（使用者拍板：改過＝使用者指定）；權重、新增時間保留 */
  async function updateTerm(id: string, newTerm: string) {
    const entry = termList.value.find((e) => e.id === id);
    const trimmedTerm = newTerm.trim();
    if (!entry || !trimmedTerm || trimmedTerm === entry.term) return;

    const normalizedTerm = trimmedTerm.toLowerCase();
    const isDuplicate = termList.value.some(
      (e) => e.id !== id && e.term.trim().toLowerCase() === normalizedTerm,
    );
    if (isDuplicate) {
      throw new Error(i18n.global.t("dictionary.duplicateEntry"));
    }

    try {
      const db = getDatabase();
      await db.execute(
        "UPDATE vocabulary SET term = $1, source = 'manual', is_reviewed = 1 WHERE id = $2",
        [trimmedTerm, id],
      );
      await fetchTermList();
      emitVocabularyChanged();
    } catch (error) {
      const message = extractErrorMessage(error);
      if (message.includes("UNIQUE")) {
        throw new Error(i18n.global.t("dictionary.duplicateEntry"), {
          cause: error,
        });
      }
      console.error(`[vocabulary-store] updateTerm failed: ${message}`);
      captureError(error, { source: "vocabulary", step: "update" });
      throw error;
    }
  }

  const manualTermList = computed(() =>
    termList.value.filter((entry) => entry.source === "manual"),
  );

  const aiSuggestedTermList = computed(() =>
    termList.value.filter((entry) => entry.source === "ai"),
  );

  async function addAiSuggestedTerm(term: string) {
    const trimmedTerm = term.trim();
    if (!trimmedTerm) return;

    const id = crypto.randomUUID();
    try {
      const db = getDatabase();
      await db.execute(
        "INSERT INTO vocabulary (id, term, source, correction_count, last_corrected_at, is_reviewed) VALUES ($1, $2, 'ai', 1, datetime('now'), 0)",
        [id, trimmedTerm],
      );
      await fetchTermList();
      void emitEvent(VOCABULARY_CHANGED, {
        action: "added",
        term: trimmedTerm,
      } satisfies VocabularyChangedPayload);
    } catch (error) {
      const message = extractErrorMessage(error);
      if (message.includes("UNIQUE")) {
        // 已存在，靜默處理（呼叫端會做 weight +1）
        return;
      }
      console.error(`[vocabulary-store] addAiSuggestedTerm failed: ${message}`);
      captureError(error, { source: "vocabulary", step: "add-ai" });
      throw error;
    }
  }

  async function batchIncrementWeights(termIdList: string[]) {
    if (termIdList.length === 0) return;
    try {
      const db = getDatabase();
      for (const id of termIdList) {
        await db.execute(
          "UPDATE vocabulary SET weight = weight + 1 WHERE id = $1",
          [id],
        );
      }
      await fetchTermList();
    } catch (error) {
      console.error(
        `[vocabulary-store] batchIncrementWeights failed: ${extractErrorMessage(error)}`,
      );
      captureError(error, { source: "vocabulary", step: "increment-weights" });
      throw error;
    }
  }

  /** 取得所有詞條，供匯出使用（不含 id / createdAt） */
  async function exportEntries(): Promise<VocabularyExportEntry[]> {
    const db = getDatabase();
    const rows = await db.select<RawVocabularyRow[]>(
      "SELECT term, weight, source FROM vocabulary ORDER BY weight DESC, created_at DESC",
    );
    return rows.map((row) => ({
      term: row.term,
      weight: row.weight,
      source: row.source as VocabularySource,
    }));
  }

  /**
   * 批次匯入詞條。合併策略（term 以小寫比對）：
   * - 不存在 → 新增（added）
   * - 已存在且匯入 weight 較大 → 更新為較大值（merged）
   * - 已存在且 weight 未較大 → 略過（skipped）
   *
   * 不使用跨呼叫交易：tauri-plugin-sql 的連線池無連線親和性，BEGIN/COMMIT
   * 可能落在不同連線（見 #65）。改以分批 multi-row upsert 寫入，每批單一語句
   * 原子；upsert 取 MAX(weight) 使整個流程冪等，中途失敗重跑即可補齊。
   */
  async function importEntries(
    entries: VocabularyExportEntry[],
  ): Promise<ImportResult> {
    const result: ImportResult = { added: 0, merged: 0, skipped: 0 };
    if (entries.length === 0) return result;

    const db = getDatabase();

    // 建立現有詞條索引（小寫 term → { term 原字串, weight }）
    const existingRows = await db.select<{ term: string; weight: number }[]>(
      "SELECT term, weight FROM vocabulary",
    );
    const existingByTerm = new Map<string, { term: string; weight: number }>();
    for (const row of existingRows) {
      existingByTerm.set(row.term.trim().toLowerCase(), {
        term: row.term,
        weight: row.weight,
      });
    }

    // 分類只決定統計；三個分支都寫入 is_reviewed=1。
    // 合併時沿用 DB 既有的 term 字串（UNIQUE(term) 大小寫敏感），讓 ON CONFLICT 命中。
    const rowsToUpsert: VocabularyExportEntry[] = [];
    for (const entry of entries) {
      const key = entry.term.toLowerCase();
      const existing = existingByTerm.get(key);
      if (!existing) {
        rowsToUpsert.push(entry);
        // 同次匯入若有重複（理論上已去重）也視為已存在
        existingByTerm.set(key, { term: entry.term, weight: entry.weight });
        result.added += 1;
      } else if (entry.weight > existing.weight) {
        rowsToUpsert.push({ ...entry, term: existing.term });
        existing.weight = entry.weight;
        result.merged += 1;
      } else {
        rowsToUpsert.push({ ...entry, term: existing.term });
        result.skipped += 1;
      }
    }

    try {
      for (let i = 0; i < rowsToUpsert.length; i += IMPORT_BATCH_SIZE) {
        const batch = rowsToUpsert.slice(i, i + IMPORT_BATCH_SIZE);
        const placeholders: string[] = [];
        const params: (string | number)[] = [];
        batch.forEach((entry, index) => {
          const base = index * 4;
          placeholders.push(
            `($${base + 1}, $${base + 2}, $${base + 3}, $${base + 4}, CASE WHEN $${base + 4} = 'ai' THEN 1 ELSE 0 END, CASE WHEN $${base + 4} = 'ai' THEN datetime('now') ELSE NULL END, 1)`,
          );
          params.push(
            crypto.randomUUID(),
            entry.term,
            entry.weight,
            entry.source,
          );
        });
        await db.execute(
          `INSERT INTO vocabulary (id, term, weight, source, correction_count, last_corrected_at, is_reviewed) VALUES ${placeholders.join(", ")} ` +
            "ON CONFLICT(term) DO UPDATE SET weight = MAX(vocabulary.weight, excluded.weight), is_reviewed = 1",
          params,
        );
      }
    } catch (error) {
      console.error(
        `[vocabulary-store] importEntries failed: ${extractErrorMessage(error)}`,
      );
      captureError(error, { source: "vocabulary", step: "import" });
      // 前面幾批已落地：刷新清單、通知其他視窗，再把「寫入」錯誤丟回去（重跑即可補齊，冪等）。
      // 刷新本身若也失敗，不能遮蔽原始錯誤、也不能擋住通知
      try {
        await fetchTermList();
      } catch {
        /* fetchTermList 已自行記錄與上報 */
      }
      emitVocabularyChanged();
      throw error;
    }

    await fetchTermList();
    emitVocabularyChanged();
    return result;
  }

  function emitVocabularyChanged(): void {
    void emitEvent(VOCABULARY_CHANGED, {
      action: "added",
      term: "",
    } satisfies VocabularyChangedPayload);
  }

  /** 匯出成單一 JSON 檔的內容；字典為空回 null（view 只負責觸發下載） */
  async function buildExportDownload(): Promise<{
    filename: string;
    content: string;
    count: number;
  } | null> {
    const entries = await exportEntries();
    if (entries.length === 0) return null;
    const iso = new Date().toISOString();
    const stamp = iso.slice(0, 10).replace(/-/g, "");
    return {
      filename: `sayit-dictionary-${stamp}.json`,
      content: serializeExport(entries, iso),
      count: entries.length,
    };
  }

  /** 解析匯入檔內容並寫入；解析錯誤原樣拋出（INVALID_JSON / INVALID_FORMAT / TOO_MANY_ENTRIES） */
  async function importFromFileContent(
    filename: string,
    content: string,
  ): Promise<ImportResult | null> {
    const entries = parseImportContent(filename, content);
    if (entries.length === 0) return null;
    return importEntries(entries);
  }

  /**
   * 每次改正同一詞只累計一次；不同聽錯寫法分別保留。
   * 詞一學到就生效並直接列入 AI 推薦（is_reviewed=1，不進收件匣）；收件匣只放待使用者套用的配對（2026-11-28 使用者拍板）。
   */
  async function recordCorrections(pairs: LearnedVocabularyPair[]): Promise<string[]> {
    if (pairs.length === 0) return [];
    const db = getDatabase();
    const newTerms: string[] = [];
    for (const term of new Set(pairs.map((pair) => pair.term))) {
      const existing = termList.value.find((entry) => entry.term.toLowerCase() === term.toLowerCase());
      const storedTerm = existing?.term ?? term;
      await db.execute(
        `INSERT INTO vocabulary (id, term, source, correction_count, last_corrected_at, is_reviewed)
         VALUES ($1, $2, 'ai', 1, datetime('now'), 1)
         ON CONFLICT(term) DO UPDATE SET correction_count = vocabulary.correction_count + 1,
           last_corrected_at = excluded.last_corrected_at`,
        [crypto.randomUUID(), storedTerm],
      );
      if (!existing) newTerms.push(term);
      for (const pair of pairs.filter((pair) => pair.term === term)) {
        await db.execute(
          `INSERT INTO vocabulary_replacements (id, vocabulary_id, misheard)
           SELECT $1, id, $2 FROM vocabulary WHERE term = $3
           ON CONFLICT(vocabulary_id, misheard) DO UPDATE SET
             hit_count = vocabulary_replacements.hit_count + 1, updated_at = datetime('now')`,
          [crypto.randomUUID(), pair.misheard, storedTerm],
        );
      }
    }
    await fetchTermList();
    emitVocabularyChanged();
    return newTerms;
  }

  async function getWhisperTermList(smartLearningEnabled: boolean): Promise<string[]> {
    try {
      await fetchTermList();
      const recent = await getDatabase().select<{ raw_text: string }[]>(
        "SELECT raw_text FROM transcriptions ORDER BY timestamp DESC LIMIT 300",
      );
      return selectWhisperVocabulary(termList.value, recent.map((row) => row.raw_text), smartLearningEnabled, Date.now());
    } catch (error) {
      captureError(error, { source: "vocabulary", step: "whisper-selection" });
      return [];
    }
  }

  async function getAiTermList(rawText: string): Promise<string[]> {
    try {
      await fetchTermList();
      const rows = await getDatabase().select<{
        id: string; vocabulary_id: string; misheard: string; hit_count: number;
        status: VocabularyReplacementEntry["status"]; created_at: string; updated_at: string;
      }[]>("SELECT * FROM vocabulary_replacements");
      const replacements = rows.map((row) => ({
        id: row.id, vocabularyId: row.vocabulary_id, misheard: row.misheard,
        hitCount: row.hit_count, status: row.status, createdAt: row.created_at, updatedAt: row.updated_at,
      }));
      return selectAiVocabulary(termList.value, replacements, rawText).map((candidate) =>
        candidate.replacements.length === 0 ? candidate.term :
          `${candidate.term} (${candidate.replacements.map((misheard) => `${misheard} → ${candidate.term}`).join("; ")})`,
      );
    } catch (error) {
      captureError(error, { source: "vocabulary", step: "ai-selection" });
      return [];
    }
  }

  async function getTopTermListByWeight(limit: number): Promise<string[]> {
    try {
      const db = getDatabase();
      const rows = await db.select<{ term: string }[]>(TOP_TERM_LIST_SQL, [
        limit,
      ]);
      return rows.map((row) => row.term);
    } catch (error) {
      console.error(
        `[vocabulary-store] getTopTermListByWeight failed: ${extractErrorMessage(error)}`,
      );
      captureError(error, { source: "vocabulary", step: "top-by-weight" });
      return [];
    }
  }

  return {
    getCleanupCandidates,
    termList,
    inboxTermList,
    suggestedReplacementList,
    inboxCount,
    markTermReviewed,
    removeTermWithUndo,
    restoreTerm,
    applyReplacement,
    dismissReplacement,
    isLoading,
    termCount,
    manualTermList,
    aiSuggestedTermList,
    isDuplicateTerm,
    fetchTermList,
    addTerm,
    addAiSuggestedTerm,
    batchIncrementWeights,
    getTopTermListByWeight,
    recordCorrections,
    getWhisperTermList,
    getAiTermList,
    removeTerm,
    updateTerm,
    exportEntries,
    importEntries,
    buildExportDownload,
    importFromFileContent,
  };
});
