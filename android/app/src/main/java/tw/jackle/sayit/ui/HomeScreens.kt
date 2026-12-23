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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Book
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import tw.jackle.sayit.ui.theme.AppFieldShape
import tw.jackle.sayit.ui.theme.AppPanel
import tw.jackle.sayit.ui.theme.AppPrimaryButton
import tw.jackle.sayit.ui.theme.AppRow
import tw.jackle.sayit.ui.theme.AppSeal
import tw.jackle.sayit.ui.theme.AppSegments
import tw.jackle.sayit.ui.theme.AppTitle
import tw.jackle.sayit.ui.theme.LocalSayItColors
import tw.jackle.sayit.ui.theme.appFieldColors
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
    onOpenKeyboardSettings: (Boolean) -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenPrivacySettings: () -> Unit,
    onOpenRecord: (String) -> Unit,
    onOpenFloating: () -> Unit = {},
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
        Column(modifier = Modifier.padding(horizontal = 20.dp).padding(top = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                AppSeal(size = 40.dp)
                Spacer(Modifier.width(10.dp))
                AppTitle("SayIt", 28f)
                Spacer(Modifier.weight(1f))
                Surface(
                    shape = CircleShape,
                    color = c.card,
                    border = BorderStroke(1.dp, c.line),
                    modifier = Modifier.size(48.dp),
                ) {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Rounded.Settings, contentDescription = "設定", tint = c.ink)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            AppSegments(listOf("記錄", "詞庫"), tab, onSelect = { tab = it })
            Spacer(Modifier.height(16.dp))
            SyncReminder(controller, onSync)
        }

        if (tab == 0) {
            RecordsTab(
                state = state,
                onOpenKeyboardSettings = onOpenKeyboardSettings,
                onOpenTranscriptionSettings = onOpenTranscriptionSettings,
                onOpenPrivacySettings = onOpenPrivacySettings,
                onOpenRecord = onOpenRecord,
                onOpenFloating = {
                    controller.dismissFloatingIntro()
                    onOpenFloating()
                },
                onDismissFloating = controller::dismissFloatingIntro,
            )
        } else {
            DictionaryTab(state = state, controller = controller)
        }
    }
}

@Composable
private fun RecordsTab(
    state: AppUiState,
    onOpenKeyboardSettings: (Boolean) -> Unit,
    onOpenTranscriptionSettings: () -> Unit,
    onOpenPrivacySettings: () -> Unit,
    onOpenRecord: (String) -> Unit,
    onOpenFloating: () -> Unit,
    onDismissFloating: () -> Unit,
) {
    val c = LocalSayItColors.current
    var showStats by remember { mutableStateOf(false) }

    val reminders = buildList {
        if (!state.keyboardEnabled) add("keyboard" to "SayIt 鍵盤還沒啟用")
        if (!state.hasMicPermission) add("keyboard" to "麥克風尚未允許")
        if (state.keyStatuses[EnhancementProvider.GROQ] != "已設定") add("key" to "尚未設定 Groq 金鑰")
        if (state.enhancementEnabled && state.keyStatuses[state.enhancementProvider] != "已設定") {
            add("key" to "${state.enhancementProvider.displayName} 未設金鑰，會略過整理")
        }
    }

    val dayFormat = remember { SimpleDateFormat("MM/dd", Locale.getDefault()) }
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(8.dp),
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
                            if (first.first == "keyboard") onOpenKeyboardSettings(false)
                            else onOpenTranscriptionSettings()
                        },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(14.dp),
                    ) {
                        Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = c.warning)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(first.second, color = c.warning, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                            if (reminders.size > 1) {
                                Text("另有 ${reminders.size - 1} 項待處理", color = c.warning, fontSize = 12.5.sp)
                            }
                        }
                        Text("查看", color = c.warning, fontWeight = FontWeight.Bold, fontSize = 13.5.sp)
                    }
                }
            }
        }

        if (state.shouldSuggestFloating) {
            item { FloatingSuggestion(onOpen = onOpenFloating, onDismiss = onDismissFloating) }
        }

        if (state.statistics.count > 0) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    val stats = state.statistics
                    Text(
                        text = "今天 ${stats.todayCount} 句・${stats.todayCharacters} 字 · 本週 ${stats.weekCharacters} 字 · 省下 ${formatDurationMs(stats.savedMs)}",
                        color = c.secondary,
                        fontSize = 14.5.sp,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { showStats = !showStats }) {
                        Icon(Icons.Rounded.Info, contentDescription = "累計統計", tint = c.secondary)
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
                        StatRow("平均每次字數", "${s.characters / s.count} 字")
                        Text(
                            "依每分鐘打 40 字估算，扣掉說話時間",
                            color = c.secondary,
                            fontSize = 12.5.sp,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }
            }
        }

        if (state.records.isEmpty()) {
            item {
                val savingOn = state.savesRecords && state.retention != RecordRetention.NONE
                AppPanel {
                    AppEmpty(
                        icon = if (savingOn) Icons.Rounded.Mic else Icons.Rounded.Lock,
                        title = if (savingOn) "說出第一句話" else "本機保存已關閉",
                        subtitle = if (savingOn) "到測試區，試著說一句話。\n點 SayIt 麥克風，說完按「送出」。" else "新的口述不會留下記錄。",
                    )
                    if (savingOn) {
                        Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                            AppPrimaryButton("前往鍵盤測試區") { onOpenKeyboardSettings(true) }
                        }
                    }
                }
            }
        } else {
            items(state.records, key = { it.id }) { record ->
                AppPanel {
                    Column(
                        modifier = Modifier.fillMaxWidth().clickable { onOpenRecord(record.id) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                    ) {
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
                                    text = if (record.isEdit) "已修改" else if (record.wasEnhanced) "已整理" else "原文",
                                    color = if (record.wasEnhanced) c.good else c.secondary,
                                    fontSize = 13.sp,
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
                Icon(Icons.Rounded.Lock, contentDescription = null, tint = c.secondary, modifier = Modifier.size(20.dp))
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
    state: AppUiState,
    controller: AppController,
    onBack: () -> Unit,
    onDelete: () -> Unit,
) {
    val c = LocalSayItColors.current
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    var copied by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var consentProvider by remember { mutableStateOf<EnhancementProvider?>(null) }
    val isReprocessing = record.id in state.reprocessing
    LaunchedEffect(record) {
        version = 0
        copied = false
    }

    val text = if (version == 0) record.displayText else record.rawText
    val dateFmt = remember { SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable(onClick = onBack).heightIn(min = 48.dp)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = c.ink)
            Spacer(Modifier.width(6.dp))
            Text("記錄", color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        Spacer(Modifier.height(6.dp))
        Text(dateFmt.format(Date(record.createdAtMs)), color = c.secondary, fontSize = 14.5.sp)
        Spacer(Modifier.height(12.dp))
        if (record.wasEnhanced) {
            AppSegments(if (record.isEdit) listOf("修改後", "說的指令") else listOf("整理後", "原文"), version, onSelect = {
                version = it
                copied = false
            })
        } else {
            Text("原文 · 沒有整理", color = c.secondary, fontSize = 13.sp)
        }
        Spacer(Modifier.height(12.dp))
        AppPanel {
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
        // 修改的記錄，原文是說出的指令，重新整理會拿指令蓋掉改好的字
        if (!record.isEdit) {
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = {
                    consentProvider = controller.providerNeedingConsent()
                    if (consentProvider == null) controller.reprocess(record)
                },
                enabled = !isReprocessing,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, c.line),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = c.ink, disabledContentColor = c.secondary),
                modifier = Modifier.fillMaxWidth().height(54.dp),
            ) {
                if (isReprocessing) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = c.secondary, strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    if (isReprocessing) "整理中…" else if (record.wasEnhanced) "重新整理" else "整理這段文字",
                    fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                )
            }
        }
        state.reprocessErrors[record.id]?.let { reason ->
            Spacer(Modifier.height(8.dp))
            Text("沒有整理：$reason", color = c.danger, fontSize = 14.sp)
        }
        Spacer(Modifier.height(12.dp))
        val enhanceStr = record.enhanceMs?.let { " · ${if (record.isEdit) "修改" else "整理"} ${formatDurationMs(it)}" }.orEmpty()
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

    consentProvider?.let { provider ->
        AlertDialog(
            onDismissRequest = { consentProvider = null },
            title = { Text("傳送文字至 ${provider.displayName} 整理？") },
            text = { Text("${provider.displayName} 會收到逐字稿、整理指示（含自訂指示），以及你選來修改的文字。之後隨時可在隱私設定撤回。") },
            confirmButton = {
                TextButton(onClick = {
                    consentProvider = null
                    controller.reprocess(record, agreeing = provider)
                }) { Text("同意並整理") }
            },
            dismissButton = {
                TextButton(onClick = { consentProvider = null }) { Text("不同意") }
            },
        )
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
        verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp),
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    shape = AppFieldShape,
                    colors = appFieldColors(),
                    value = newTerm,
                    onValueChange = { newTerm = it },
                    placeholder = { Text("新增人名或術語…") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                val canAdd = newTerm.isNotBlank()
                Surface(
                    shape = AppFieldShape,
                    color = if (canAdd) c.ink else c.mutedSurface,
                    modifier = Modifier.size(56.dp).clickable(enabled = canAdd) {
                        controller.addVocabularyTerm(newTerm)
                        newTerm = ""
                    },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Add, contentDescription = "新增詞條", tint = if (canAdd) c.inverse else c.secondary)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { importLauncher.launch(arrayOf("application/json", "*/*")) }) {
                    Icon(Icons.Rounded.FileDownload, null, Modifier.size(18.dp), tint = c.secondary)
                    Spacer(Modifier.width(4.dp))
                    Text("匯入桌面版 JSON", color = c.secondary, fontSize = 13.sp)
                }
                if (state.vocabulary.isNotEmpty()) {
                    TextButton(onClick = { exportLauncher.launch("sayit-dictionary.json") }) { Text("匯出 JSON") }
                }
            }
        }

        if (state.vocabulary.isNotEmpty()) {
            item {
                OutlinedTextField(
                    shape = AppFieldShape,
                    colors = appFieldColors(),
                    value = query,
                    onValueChange = { query = it },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                    placeholder = { Text("搜尋詞庫（共 ${state.vocabulary.size} 個詞）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            item {
                AppSegments(listOf("全部", "手動", "自動學的"), filter, onSelect = { filter = it })
            }
        }

        if (filtered.isEmpty()) {
            item {
                AppEmpty(
                    icon = Icons.Rounded.Book,
                    title = if (state.vocabulary.isEmpty()) "先加入一個常用詞" else "找不到符合的詞",
                    subtitle = "試試人名、公司名，或常被聽錯的術語。",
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
                                Icon(Icons.Rounded.Delete, contentDescription = "刪除", tint = c.secondary)
                            }
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

/** 舊使用者更新後在首頁看到一次的新功能推薦；點進去或關掉都不再出現。 */
@Composable
private fun FloatingSuggestion(onOpen: () -> Unit, onDismiss: () -> Unit) {
    val c = LocalSayItColors.current
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = c.secondaryBackground,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 14.dp, top = 12.dp, bottom = 12.dp)) {
            AppSeal(size = 36.dp)
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text("新功能：用原本的鍵盤也能說話", color = c.ink, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                Text("鍵盤旁邊會多一個「言」按鈕，按一下就能說。點這裡設定", color = c.secondary, fontSize = 12.5.sp, lineHeight = 18.sp)
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Rounded.Close, contentDescription = "不再顯示", tint = c.secondary)
            }
        }
    }
}
