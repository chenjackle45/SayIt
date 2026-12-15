package tw.jackle.sayit.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tw.jackle.sayit.core.storage.LocalRecord
import tw.jackle.sayit.core.storage.RecordRetention
import tw.jackle.sayit.core.storage.VocabularySource
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.ui.theme.AppEmpty
import tw.jackle.sayit.ui.theme.AppPanel
import tw.jackle.sayit.ui.theme.AppPrimaryButton
import tw.jackle.sayit.ui.theme.AppRow
import tw.jackle.sayit.ui.theme.AppSeal
import tw.jackle.sayit.ui.theme.AppSegments
import tw.jackle.sayit.ui.theme.AppTitle
import tw.jackle.sayit.ui.theme.LocalSayItColors
import tw.jackle.sayit.ui.theme.formatDurationMs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(
    state: AppUiState,
    controller: AppController,
    onOpenSettings: () -> Unit,
    onSync: () -> Unit,
    onOpenKeyboardSettings: () -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenPrivacySettings: () -> Unit,
    onOpenRecord: (String) -> Unit,
) {
    val c = LocalSayItColors.current
    var tab by remember { mutableIntStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                AppSeal(size = 40.dp)
                Spacer(Modifier.width(10.dp))
                AppTitle(if (tab == 0) "記錄" else "詞庫", sizeSp = 30f)
                Spacer(Modifier.weight(1f))
                Surface(
                    shape = CircleShape,
                    color = c.card,
                    border = BorderStroke(1.dp, c.line),
                    modifier = Modifier.size(44.dp),
                ) {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "設定", tint = c.ink)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            AppSegments(listOf("記錄", "詞庫"), tab, onSelect = { tab = it })
        }

        SyncReminder(controller, onSync)
        if (tab == 0) {
            RecordsTab(
                state = state,
                onOpenKeyboardSettings = onOpenKeyboardSettings,
                onOpenTranscriptionSettings = onOpenTranscriptionSettings,
                onOpenPrivacySettings = onOpenPrivacySettings,
                onOpenRecord = onOpenRecord,
            )
        } else {
            DictionaryTab(state = state, controller = controller)
        }
    }
}

@Composable
private fun RecordsTab(
    state: AppUiState,
    onOpenKeyboardSettings: () -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenPrivacySettings: () -> Unit,
    onOpenRecord: (String) -> Unit,
) {
    val c = LocalSayItColors.current
    var showStats by remember { mutableStateOf(false) }

    val reminders = buildList {
        if (!state.keyboardEnabled) add("keyboard" to "SayIt 鍵盤還沒啟用——到設定開啟")
        if (!state.hasMicPermission) add("keyboard" to "麥克風尚未允許——語音錄音用不了")
        if (state.keyStatuses[EnhancementProvider.GROQ] != "已設定") add("key" to "尚未設定 Groq 金鑰——轉不了文字")
        if (state.enhancementEnabled && state.keyStatuses[state.enhancementProvider] != "已設定") {
            add("key" to "AI 整理服務（${state.enhancementProvider.displayName}）未設金鑰——會先跳過整理")
        }
    }

    val dayFormat = remember { SimpleDateFormat("MM/dd", Locale.getDefault()) }
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
    ) {
        if (reminders.isNotEmpty()) {
            item {
                val first = reminders.first()
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = c.warningBackground,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            if (first.first == "keyboard") onOpenKeyboardSettings()
                            else onOpenTranscriptionSettings()
                        },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(14.dp),
                    ) {
                        Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = c.warning)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(first.second, color = c.warning, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            if (reminders.size > 1) {
                                Text("另有 ${reminders.size - 1} 項待處理", color = c.warning, fontSize = 12.5.sp)
                            }
                        }
                        Text("查看", color = c.warning, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                    }
                }
            }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                val stats = state.statistics
                Text(
                    text = "今天 ${stats.todayCount} 句・${stats.todayCharacters} 字 · 本週 ${stats.weekCharacters} 字 · 省下 ${formatDurationMs(stats.savedMs)}",
                    color = c.secondary,
                    fontSize = 13.5.sp,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = { showStats = !showStats }) {
                    Icon(Icons.Default.Info, contentDescription = "累計統計", tint = c.secondary)
                }
            }
        }

        if (showStats) {
            item {
                val s = state.statistics
                AppPanel {
                    AppRow(title = "累計統計")
                    StatRow("總口述時間", formatDurationMs(s.recordMs))
                    StatRow("口述總字數", "${s.characters} 字")
                    StatRow("估算節省時間", formatDurationMs(s.savedMs))
                    StatRow("總使用次數", "${s.count} 次")
                    StatRow("平均每次字數", "${if (s.count == 0) 0 else s.characters / s.count} 字")
                    Text(
                        "依每分鐘打 40 字估算，扣掉說話時間",
                        color = c.secondary,
                        fontSize = 12.5.sp,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    )
                }
            }
        }

        if (state.records.isEmpty()) {
            item {
                val savingOn = state.savesRecords && state.retention != RecordRetention.NONE
                AppEmpty(
                    icon = if (savingOn) Icons.Default.History else Icons.Default.Lock,
                    title = if (savingOn) "還沒有記錄" else "本機保存已關閉",
                    subtitle = if (savingOn) "切換到 SayIt 鍵盤說一句話，說完的文字會出現在這裡" else "新的口述不會留下記錄。",
                )
            }
        } else {
            items(state.records, key = { it.id }) { record ->
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = c.card,
                    border = BorderStroke(1.dp, c.line),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenRecord(record.id) },
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "${dayFormat.format(Date(record.createdAtMs))} ${timeFormat.format(Date(record.createdAtMs))}",
                                color = c.secondary,
                                fontSize = 13.sp,
                            )
                            Spacer(Modifier.weight(1f))
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (record.wasEnhanced) c.goodBackground else c.secondaryBackground)
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = if (record.wasEnhanced) "已整理" else "原文",
                                    color = if (record.wasEnhanced) c.good else c.secondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = record.displayText,
                            color = c.ink,
                            fontSize = 15.5.sp,
                            lineHeight = 22.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenPrivacySettings)
                    .padding(vertical = 14.dp),
            ) {
                Icon(Icons.Default.Lock, contentDescription = null, tint = c.secondary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "記錄存在這支手機 · ${if (state.savesRecords && state.retention != RecordRetention.NONE) "保留${state.retention.title}" else "目前沒有保存"}",
                    color = c.secondary,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    val c = LocalSayItColors.current
    HorizontalDivider(color = c.line)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Text(label, color = c.secondary, fontSize = 14.5.sp, modifier = Modifier.weight(1f))
        Text(value, color = c.ink, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun RecordDetailScreen(
    record: LocalRecord,
    onBack: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = LocalSayItColors.current
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    val text = if (version == 0) record.displayText else record.rawText
    val dateFmt = remember { SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(onClick = onBack).padding(vertical = 8.dp)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = c.ink)
            Spacer(Modifier.width(6.dp))
            Text("記錄", color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(6.dp))
        Text(dateFmt.format(Date(record.createdAtMs)), color = c.secondary, fontSize = 14.5.sp)
        Spacer(Modifier.height(12.dp))
        if (record.wasEnhanced) {
            AppSegments(listOf("整理後", "原文"), version, onSelect = {
                version = it
                copied = false
            })
        } else {
            Text("原文 · 沒有整理", color = c.secondary, fontSize = 13.sp)
        }
        Spacer(Modifier.height(12.dp))
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = c.card,
            border = BorderStroke(1.dp, c.line),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = text,
                color = c.ink,
                fontSize = 17.5.sp,
                lineHeight = 27.sp,
                modifier = Modifier.padding(16.dp),
            )
        }
        Spacer(Modifier.height(16.dp))
        AppPrimaryButton(if (copied) "已複製" else "複製文字") {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("SayIt", text))
            copied = true
        }
        Spacer(Modifier.height(12.dp))
        val enhanceStr = record.enhanceMs?.let { " · 整理 ${formatDurationMs(it)}" }.orEmpty()
        Text(
            text = "${record.rawText.length} 字 · 錄音 ${formatDurationMs(record.recordMs)} · 轉文字 ${formatDurationMs(record.transcribeMs)}$enhanceStr",
            color = c.secondary,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = { confirmDelete = true }) {
            Text("刪除這筆記錄", color = c.danger, fontWeight = FontWeight.SemiBold)
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("刪除這筆記錄？") },
            text = { Text("刪除後無法復原。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    onDelete()
                }) { Text("刪除", color = c.danger) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun DictionaryTab(
    state: AppUiState,
    controller: AppController,
) {
    val c = LocalSayItColors.current
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var newTerm by remember { mutableStateOf("") }
    var filter by remember { mutableIntStateOf(0) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openOutputStream(uri)?.use { out ->
                    out.write(controller.exportVocabularyJson().toByteArray(Charsets.UTF_8))
                }
                controller.showMessage("詞庫已匯出")
            }.onFailure { controller.showMessage("匯出失敗：${it.message}") }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                val content = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
                controller.importVocabularyJson(content)
            }.onFailure { controller.showMessage("讀取失敗：${it.message}") }
        }
    }

    val filtered = state.vocabulary.filter { entry ->
        (query.isBlank() || entry.term.contains(query, ignoreCase = true)) &&
            (filter == 0 || (filter == 1 && entry.source == VocabularySource.MANUAL) || (filter == 2 && entry.source == VocabularySource.AI))
    }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newTerm,
                    onValueChange = { newTerm = it },
                    placeholder = { Text("新增專有名詞、人名、術語…") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = c.ink,
                    modifier = Modifier
                        .size(52.dp)
                        .clickable {
                            if (newTerm.isNotBlank()) {
                                controller.addVocabularyTerm(newTerm)
                                newTerm = ""
                            }
                        },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.Add, contentDescription = "新增詞條", tint = c.inverse)
                    }
                }
            }
        }

        item {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                placeholder = { Text("搜尋詞庫（共 ${state.vocabulary.size} 個詞）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        item {
            AppSegments(listOf("全部", "手動", "自動學的"), filter, onSelect = { filter = it })
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) },
                    modifier = Modifier.weight(1f),
                ) { Text("匯入桌面版 JSON") }
                OutlinedButton(
                    onClick = { exportLauncher.launch("sayit-dictionary.json") },
                    enabled = state.vocabulary.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) { Text("匯出 JSON") }
            }
        }

        if (filtered.isEmpty()) {
            item {
                AppEmpty(
                    icon = Icons.Default.Book,
                    title = if (state.vocabulary.isEmpty()) "詞庫還是空的" else "找不到符合的詞",
                    subtitle = "加入常用人名、公司名或術語，轉錄與 AI 整理會優先採用正確拼寫。",
                )
            }
        } else {
            item {
                AppPanel {
                    filtered.forEachIndexed { idx, entry ->
                        if (idx > 0) HorizontalDivider(color = c.line)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(entry.term, color = c.ink, fontSize = 15.5.sp, fontWeight = FontWeight.SemiBold)
                                Text(entry.source.label, color = c.secondary, fontSize = 12.5.sp)
                            }
                            IconButton(onClick = { controller.removeVocabularyTerm(entry.term) }) {
                                Icon(Icons.Default.Delete, contentDescription = "刪除", tint = c.secondary)
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}
