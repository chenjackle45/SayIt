import Database from "@tauri-apps/plugin-sql";

let db: Database | null = null;
let initPromise: Promise<Database> | null = null;
let databaseInitError: string | null = null;

export function getDatabaseInitError(): string | null {
  return databaseInitError;
}

export function setDatabaseInitError(error: string): void {
  databaseInitError = error;
}

async function tableExists(
  connection: Database,
  tableName: string,
): Promise<boolean> {
  const rows = await connection.select<{ name: string }[]>(
    "SELECT name FROM sqlite_master WHERE type='table' AND name=$1",
    [tableName],
  );
  return rows.length > 0;
}

async function hasColumn(
  connection: Database,
  tableName: string,
  columnName: string,
): Promise<boolean> {
  const columns = await connection.select<{ name: string }[]>(
    `PRAGMA table_info(${tableName})`,
  );
  return columns.some((col) => col.name === columnName);
}

/** 冪等 ADD COLUMN：欄位已存在時跳過，避免 crash 後重試時 duplicate column 錯誤 */
async function addColumnIfNotExists(
  connection: Database,
  tableName: string,
  columnDefinition: string,
): Promise<void> {
  const columnName = columnDefinition.split(/\s+/)[0];
  if (!columnName) {
    throw new Error(
      `[database] Invalid columnDefinition: "${columnDefinition}"`,
    );
  }
  if (!(await hasColumn(connection, tableName, columnName))) {
    await connection.execute(
      `ALTER TABLE ${tableName} ADD COLUMN ${columnDefinition};`,
    );
  }
}

/**
 * Dashboard 專用：建立連線池 + 執行 migration。
 * 只有 main-window.ts（Dashboard）應呼叫此函式。
 */
export async function initializeDatabase(): Promise<Database> {
  if (db) return db;
  if (initPromise) return initPromise;

  initPromise = doInitializeDatabase();
  try {
    return await initPromise;
  } catch (err) {
    initPromise = null;
    throw err;
  }
}

/**
 * HUD 專用：等待 Dashboard 建好連線池後複用，永不呼叫 Database.load()。
 * Database.load() 會在 Rust 端以 HashMap.insert() 覆蓋既有 Pool，
 * 若 Dashboard 正在用舊 Pool 跑 migration，transaction context 會遺失，
 * 導致 DROP TABLE 等破壞性操作失去 rollback 保護。
 */
export async function connectToDatabase(
  maxRetries = 100,
  retryDelayMs = 100,
): Promise<Database> {
  if (db) return db;

  for (let i = 0; i < maxRetries; i++) {
    try {
      const existing = Database.get("sqlite:app.db");
      await existing.execute("PRAGMA busy_timeout = 5000;");
      await existing.select<{ n: number }[]>("SELECT 1 AS n");
      db = existing;
      console.log("[database] HUD connected to existing database pool");
      return db;
    } catch {
      if (i < maxRetries - 1) {
        await new Promise((resolve) => setTimeout(resolve, retryDelayMs));
      }
    }
  }

  // Fallback：Dashboard 尚未載入（極罕見），HUD 自行初始化
  console.warn("[database] HUD fallback: initializing database directly");
  return doInitializeDatabase();
}

async function doInitializeDatabase(): Promise<Database> {
  // 使用 local variable，確保只有 schema 全部建立成功才設定 singleton
  const connection = await Database.load("sqlite:app.db");

  await connection.execute("PRAGMA journal_mode = WAL;");
  await connection.execute("PRAGMA synchronous = NORMAL;");
  await connection.execute("PRAGMA busy_timeout = 5000;");

  await connection.execute(`
    CREATE TABLE IF NOT EXISTS transcriptions (
      id TEXT PRIMARY KEY,
      timestamp INTEGER NOT NULL,
      raw_text TEXT NOT NULL,
      processed_text TEXT,
      recording_duration_ms INTEGER NOT NULL,
      transcription_duration_ms INTEGER NOT NULL,
      enhancement_duration_ms INTEGER,
      char_count INTEGER NOT NULL,
      trigger_mode TEXT NOT NULL CHECK(trigger_mode IN ('hold', 'toggle')),
      was_enhanced INTEGER NOT NULL DEFAULT 0,
      was_modified INTEGER,
      created_at TEXT NOT NULL DEFAULT (datetime('now'))
    );
  `);

  await connection.execute(`
    CREATE INDEX IF NOT EXISTS idx_transcriptions_timestamp
    ON transcriptions(timestamp DESC);
  `);

  await connection.execute(`
    CREATE INDEX IF NOT EXISTS idx_transcriptions_created_at
    ON transcriptions(created_at);
  `);

  await connection.execute(`
    CREATE TABLE IF NOT EXISTS vocabulary (
      id TEXT PRIMARY KEY,
      term TEXT NOT NULL UNIQUE,
      created_at TEXT NOT NULL DEFAULT (datetime('now'))
    );
  `);

  await connection.execute(`
    CREATE TABLE IF NOT EXISTS schema_version (
      version INTEGER PRIMARY KEY
    );
  `);

  await connection.execute(
    "INSERT OR IGNORE INTO schema_version (version) VALUES (1);",
  );

  // --- Migration v1 → v2: api_usage table ---
  const versionRows = await connection.select<{ version: number }[]>(
    "SELECT version FROM schema_version ORDER BY version DESC LIMIT 1",
  );
  const currentVersion = versionRows[0]?.version ?? 1;

  if (currentVersion < 2) {
    await connection.execute(`
      CREATE TABLE IF NOT EXISTS api_usage (
        id TEXT PRIMARY KEY,
        transcription_id TEXT NOT NULL,
        api_type TEXT NOT NULL CHECK(api_type IN ('whisper', 'chat')),
        model TEXT NOT NULL,
        prompt_tokens INTEGER,
        completion_tokens INTEGER,
        total_tokens INTEGER,
        prompt_time_ms REAL,
        completion_time_ms REAL,
        total_time_ms REAL,
        audio_duration_ms INTEGER,
        estimated_cost_ceiling REAL,
        created_at TEXT NOT NULL DEFAULT (datetime('now')),
        FOREIGN KEY (transcription_id) REFERENCES transcriptions(id)
      );
    `);

    await connection.execute(`
      CREATE INDEX IF NOT EXISTS idx_api_usage_transcription_id
      ON api_usage(transcription_id);
    `);

    await connection.execute(
      "INSERT OR REPLACE INTO schema_version (version) VALUES (2);",
    );

    console.log("[database] Migration v1 → v2: created api_usage table");
  }

  // --- Migration v2 → v3: vocabulary weight/source + api_usage CHECK expansion ---
  const v3VersionRows = await connection.select<{ version: number }[]>(
    "SELECT version FROM schema_version ORDER BY version DESC LIMIT 1",
  );
  const v3CurrentVersion = v3VersionRows[0]?.version ?? 1;

  if (v3CurrentVersion < 3) {
    // 先補上 weight/source 欄位，後續建立 idx_vocabulary_weight 才看得到 weight
    await addColumnIfNotExists(
      connection,
      "vocabulary",
      "weight INTEGER NOT NULL DEFAULT 1",
    );
    await addColumnIfNotExists(
      connection,
      "vocabulary",
      "source TEXT NOT NULL DEFAULT 'manual'",
    );

    // 不使用顯式交易：tauri-plugin-sql 連線池無連線親和性，
    // 跨 execute() 呼叫的 BEGIN/COMMIT 會落在不同連線而失敗
    // （cannot commit - no transaction is active）。改為依賴冪等語句 +
    // 下方關鍵表恢復邏輯確保可重複執行。
    await connection.execute(
      "CREATE INDEX IF NOT EXISTS idx_vocabulary_weight ON vocabulary(weight DESC);",
    );

    // api_usage 表重建（擴展 CHECK constraint 加入 'vocabulary_analysis'）
    // SQLite 不支援 ALTER CONSTRAINT，必須重建
    // 若上次 rebuild 在 DROP api_usage 後、RENAME 前崩潰，api_usage_new 會是
    // 唯一資料副本，先還原成 api_usage，避免被下方 DROP 清掉造成資料遺失
    if (
      !(await tableExists(connection, "api_usage")) &&
      (await tableExists(connection, "api_usage_new"))
    ) {
      await connection.execute("ALTER TABLE api_usage_new RENAME TO api_usage;");
    }
    // 清除上次失敗可能殘留的暫存表（此時 api_usage 必為資料來源，drop 安全）
    await connection.execute("DROP TABLE IF EXISTS api_usage_new;");
    await connection.execute(`
      CREATE TABLE api_usage_new (
        id TEXT PRIMARY KEY,
        transcription_id TEXT NOT NULL,
        api_type TEXT NOT NULL CHECK(api_type IN ('whisper', 'chat', 'vocabulary_analysis')),
        model TEXT NOT NULL,
        prompt_tokens INTEGER,
        completion_tokens INTEGER,
        total_tokens INTEGER,
        prompt_time_ms REAL,
        completion_time_ms REAL,
        total_time_ms REAL,
        audio_duration_ms INTEGER,
        estimated_cost_ceiling REAL,
        created_at TEXT NOT NULL DEFAULT (datetime('now')),
        FOREIGN KEY (transcription_id) REFERENCES transcriptions(id)
      );
    `);
    // api_usage 可能在先前失敗的 migration 中被 DROP 而未 RENAME 回來
    const hasApiUsage = await tableExists(connection, "api_usage");
    if (hasApiUsage) {
      await connection.execute(
        "INSERT INTO api_usage_new SELECT * FROM api_usage;",
      );
      await connection.execute("DROP TABLE api_usage;");
    }
    await connection.execute("ALTER TABLE api_usage_new RENAME TO api_usage;");
    await connection.execute(`
      CREATE INDEX IF NOT EXISTS idx_api_usage_transcription_id
      ON api_usage(transcription_id);
    `);

    await connection.execute(
      "INSERT OR REPLACE INTO schema_version (version) VALUES (3);",
    );

    console.log(
      "[database] Migration v2 → v3: vocabulary weight/source + api_usage CHECK expansion",
    );
  }

  // --- Migration v3 → v4: recording storage + status ---
  const v4VersionRows = await connection.select<{ version: number }[]>(
    "SELECT version FROM schema_version ORDER BY version DESC LIMIT 1",
  );
  const v4CurrentVersion = v4VersionRows[0]?.version ?? 1;

  if (v4CurrentVersion < 4) {
    // 先補上 audio_file_path/status 欄位，後續建立 idx_transcriptions_status 才看得到 status
    await addColumnIfNotExists(
      connection,
      "transcriptions",
      "audio_file_path TEXT",
    );
    await addColumnIfNotExists(
      connection,
      "transcriptions",
      "status TEXT NOT NULL DEFAULT 'success'",
    );

    await connection.execute(
      "CREATE INDEX IF NOT EXISTS idx_transcriptions_status ON transcriptions(status);",
    );
    await connection.execute(
      "INSERT OR REPLACE INTO schema_version (version) VALUES (4);",
    );
    console.log(
      "[database] Migration v3 → v4: recording storage + status columns",
    );
  }

  // --- Migration v4 → v5: hallucination_terms table ---
  const v5VersionRows = await connection.select<{ version: number }[]>(
    "SELECT version FROM schema_version ORDER BY version DESC LIMIT 1",
  );
  const v5CurrentVersion = v5VersionRows[0]?.version ?? 1;

  if (v5CurrentVersion < 5) {
    await connection.execute(`
      CREATE TABLE IF NOT EXISTS hallucination_terms (
        id TEXT PRIMARY KEY,
        term TEXT NOT NULL UNIQUE,
        source TEXT NOT NULL CHECK(source IN ('builtin', 'auto', 'manual')),
        locale TEXT NOT NULL,
        created_at TEXT NOT NULL DEFAULT (datetime('now'))
      );
    `);
    await connection.execute(`
      CREATE INDEX IF NOT EXISTS idx_hallucination_terms_locale
      ON hallucination_terms(locale);
    `);
    await connection.execute(
      "INSERT OR REPLACE INTO schema_version (version) VALUES (5);",
    );
    console.log("[database] Migration v4 → v5: hallucination_terms table");
  }

  // --- Migration v5 → v6: recalculate char_count from raw_text ---
  const v6VersionRows = await connection.select<{ version: number }[]>(
    "SELECT version FROM schema_version ORDER BY version DESC LIMIT 1",
  );
  const v6CurrentVersion = v6VersionRows[0]?.version ?? 1;

  if (v6CurrentVersion < 6) {
    await connection.execute(`
      UPDATE transcriptions
      SET char_count = LENGTH(raw_text)
      WHERE processed_text IS NOT NULL
        AND char_count != LENGTH(raw_text);
    `);
    await connection.execute(
      "INSERT OR REPLACE INTO schema_version (version) VALUES (6);",
    );
    console.log(
      "[database] Migration v5 → v6: recalculate char_count from raw_text",
    );
  }

  // --- Migration v6 → v7: remove hallucination_terms table ---
  const v7VersionRows = await connection.select<{ version: number }[]>(
    "SELECT version FROM schema_version ORDER BY version DESC LIMIT 1",
  );
  const v7CurrentVersion = v7VersionRows[0]?.version ?? 1;

  if (v7CurrentVersion < 7) {
    await connection.execute("DROP TABLE IF EXISTS hallucination_terms;");
    await connection.execute(
      "INSERT OR REPLACE INTO schema_version (version) VALUES (7);",
    );
    console.log(
      "[database] Migration v6 → v7: removed hallucination_terms table",
    );
  }

  // --- Migration v7 → v8: edit mode columns ---
  const v8VersionRows = await connection.select<{ version: number }[]>(
    "SELECT version FROM schema_version ORDER BY version DESC LIMIT 1",
  );
  const v8CurrentVersion = v8VersionRows[0]?.version ?? 1;

  if (v8CurrentVersion < 8) {
    await addColumnIfNotExists(
      connection,
      "transcriptions",
      "is_edit_mode INTEGER NOT NULL DEFAULT 0",
    );
    await addColumnIfNotExists(
      connection,
      "transcriptions",
      "edit_source_text TEXT",
    );

    await connection.execute(
      "INSERT OR REPLACE INTO schema_version (version) VALUES (8);",
    );
    console.log(
      "[database] Migration v7 → v8: edit mode columns",
    );
  }

  // --- 關鍵表驗證與恢復 ---
  // 先前版本的 migration 可能因連線池覆蓋導致 DROP TABLE 後未 RENAME，
  // 若 api_usage 不存在則以最新 schema 重建（資料已遺失，但 app 可正常運作）

  // vocabulary column 恢復（issue #27）：
  // 某些 Windows 環境下 v3 migration 將 schema_version 推進到 ≥3，
  // 但 weight/source column 卻沒成功落地，導致 INSERT 時報
  // "table vocabulary has no column named source"。
  // 這裡無條件重跑冪等的 addColumnIfNotExists，已存在則跳過、缺失則補上。
  if (await tableExists(connection, "vocabulary")) {
    await addColumnIfNotExists(
      connection,
      "vocabulary",
      "weight INTEGER NOT NULL DEFAULT 1",
    );
    await addColumnIfNotExists(
      connection,
      "vocabulary",
      "source TEXT NOT NULL DEFAULT 'manual'",
    );
  }

  if (!(await tableExists(connection, "api_usage"))) {
    // 可能有殘留的 api_usage_new（上次 migration 建了但沒 RENAME 成功）
    if (await tableExists(connection, "api_usage_new")) {
      await connection.execute(
        "ALTER TABLE api_usage_new RENAME TO api_usage;",
      );
      console.log("[database] Recovery: renamed api_usage_new → api_usage");
    } else {
      await connection.execute(`
        CREATE TABLE api_usage (
          id TEXT PRIMARY KEY,
          transcription_id TEXT NOT NULL,
          api_type TEXT NOT NULL CHECK(api_type IN ('whisper', 'chat', 'vocabulary_analysis')),
          model TEXT NOT NULL,
          prompt_tokens INTEGER,
          completion_tokens INTEGER,
          total_tokens INTEGER,
          prompt_time_ms REAL,
          completion_time_ms REAL,
          total_time_ms REAL,
          audio_duration_ms INTEGER,
          estimated_cost_ceiling REAL,
          created_at TEXT NOT NULL DEFAULT (datetime('now')),
          FOREIGN KEY (transcription_id) REFERENCES transcriptions(id)
        );
      `);
      await connection.execute(`
        CREATE INDEX IF NOT EXISTS idx_api_usage_transcription_id
        ON api_usage(transcription_id);
      `);
      console.log("[database] Recovery: recreated missing api_usage table");
    }
  }

  // --- Migration v8 → v9：改正次數與聽錯配對（必須在缺欄恢復之後） ---
  await addColumnIfNotExists(
    connection,
    "vocabulary",
    "correction_count INTEGER NOT NULL DEFAULT 0",
  );
  await addColumnIfNotExists(connection, "vocabulary", "last_corrected_at TEXT");
  await connection.execute(`
    CREATE TABLE IF NOT EXISTS vocabulary_replacements (
      id TEXT PRIMARY KEY,
      vocabulary_id TEXT NOT NULL,
      misheard TEXT NOT NULL,
      hit_count INTEGER NOT NULL DEFAULT 1,
      status TEXT NOT NULL DEFAULT 'suggested'
        CHECK(status IN ('suggested', 'applied', 'dismissed')),
      created_at TEXT NOT NULL DEFAULT (datetime('now')),
      updated_at TEXT NOT NULL DEFAULT (datetime('now')),
      UNIQUE(vocabulary_id, misheard),
      FOREIGN KEY (vocabulary_id) REFERENCES vocabulary(id)
    );
  `);
  await connection.execute(`
    CREATE TRIGGER IF NOT EXISTS delete_vocabulary_replacements
    AFTER DELETE ON vocabulary
    BEGIN
      DELETE FROM vocabulary_replacements WHERE vocabulary_id = OLD.id;
    END;
  `);
  // 同一 execute 借用同一連線；由版本條件限制回填，重啟不覆蓋學習累計。
  await connection.execute(`
    UPDATE vocabulary SET correction_count = 1, last_corrected_at = datetime('now')
    WHERE source = 'ai' AND correction_count = 0
      AND NOT EXISTS (SELECT 1 FROM schema_version WHERE version >= 9);
    INSERT OR IGNORE INTO schema_version (version) VALUES (9);
  `);

  // Migration v10：舊詞已檢視；必須在 v9 一次性回填之後記錄版本。
  await addColumnIfNotExists(connection, "vocabulary", "is_reviewed INTEGER NOT NULL DEFAULT 1");
  // view 的 INSTEAD OF trigger 讓刪除取快照／完整復原各是一個原子語句。
  // 不跨 execute 開交易，避免連線池切換連線；trigger 失敗會回滾整個外層語句。
  await connection.execute(`
    CREATE VIEW IF NOT EXISTS vocabulary_snapshots AS
    SELECT v.*, (
      SELECT json_group_array(json_object(
        'id', r.id, 'vocabularyId', r.vocabulary_id, 'misheard', r.misheard,
        'hitCount', r.hit_count, 'status', r.status,
        'createdAt', r.created_at, 'updatedAt', r.updated_at
      )) FROM vocabulary_replacements r WHERE r.vocabulary_id = v.id
    ) AS replacements FROM vocabulary v;

    CREATE TRIGGER IF NOT EXISTS delete_vocabulary_snapshot
    INSTEAD OF DELETE ON vocabulary_snapshots
    BEGIN
      DELETE FROM vocabulary WHERE id = OLD.id;
    END;

    CREATE TRIGGER IF NOT EXISTS restore_vocabulary_snapshot
    INSTEAD OF INSERT ON vocabulary_snapshots
    BEGIN
      INSERT INTO vocabulary (id, term, source, weight, created_at, is_reviewed, correction_count, last_corrected_at)
        VALUES (NEW.id, NEW.term, NEW.source, NEW.weight, NEW.created_at, NEW.is_reviewed, NEW.correction_count, NEW.last_corrected_at);
      INSERT INTO vocabulary_replacements (id, vocabulary_id, misheard, hit_count, status, created_at, updated_at)
        SELECT json_extract(value, '$.id'), json_extract(value, '$.vocabularyId'),
          json_extract(value, '$.misheard'), json_extract(value, '$.hitCount'),
          json_extract(value, '$.status'), json_extract(value, '$.createdAt'), json_extract(value, '$.updatedAt')
        FROM json_each(NEW.replacements);
    END;
    INSERT OR IGNORE INTO schema_version (version) VALUES (10);
  `);

  // Migration v11：失敗原因（只存代碼與 HTTP 狀態）與 Groq 額度狀態。每步可重跑，版本最後寫。
  await addColumnIfNotExists(connection, "transcriptions", "failure_kind TEXT");
  await addColumnIfNotExists(connection, "transcriptions", "failure_status INTEGER");
  await connection.execute(`
    CREATE TABLE IF NOT EXISTS groq_quota (
      model TEXT PRIMARY KEY,
      limit_requests INTEGER,
      remaining_requests INTEGER,
      reset_at INTEGER,
      blocked_until INTEGER,
      is_wait_known INTEGER NOT NULL DEFAULT 0,
      sent_at INTEGER NOT NULL
    );
    INSERT OR IGNORE INTO schema_version (version) VALUES (11);
  `);

  // 只有全部 schema 建立成功才設定 singleton
  db = connection;
  console.log("[database] SQLite initialized with WAL mode");

  return db;
}

export function getDatabase(): Database {
  if (!db) {
    throw new Error(
      "[database] Database not initialized. Call initializeDatabase() first.",
    );
  }
  return db;
}
