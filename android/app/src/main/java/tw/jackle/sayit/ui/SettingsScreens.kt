package tw.jackle.sayit.ui

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Laptop
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import tw.jackle.sayit.BuildConfig
import tw.jackle.sayit.R
import tw.jackle.sayit.core.api.KeyValidationResult
import tw.jackle.sayit.core.storage.AppearanceMode
import tw.jackle.sayit.core.storage.EnvironmentIssue
import tw.jackle.sayit.core.storage.ImeEnvironmentHelper
import tw.jackle.sayit.core.storage.RecordRetention
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.core.text.ModelCatalog
import tw.jackle.sayit.core.text.PromptPreset
import tw.jackle.sayit.core.text.TranscriptLanguage
import tw.jackle.sayit.core.text.WhisperModel
import tw.jackle.sayit.floating.FloatingMicService
import tw.jackle.sayit.ui.theme.AppFieldShape
import tw.jackle.sayit.ui.theme.AppPanel
import tw.jackle.sayit.ui.theme.AppPrimaryButton
import tw.jackle.sayit.ui.theme.AppRow
import tw.jackle.sayit.ui.theme.AppSeal
import tw.jackle.sayit.ui.theme.AppSegments
import tw.jackle.sayit.ui.theme.AppTitle
import tw.jackle.sayit.ui.theme.LocalSayItColors
import tw.jackle.sayit.ui.theme.SayItUrls
import tw.jackle.sayit.ui.theme.appFieldColors

@Composable
private fun SettingsPageShell(
    title: String,
    backLabel: String = "設定",
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalSayItColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 10.dp),
    ) {
        SettingsBack(backLabel, onBack)
        AppTitle(title)
        Spacer(Modifier.height(18.dp))
        content()
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
internal fun SettingsBack(backLabel: String, onBack: () -> Unit) {
    val c = LocalSayItColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clickable(onClick = onBack)
            .heightIn(min = 48.dp),
    ) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = c.ink)
        Spacer(Modifier.width(6.dp))
        Text(backLabel, color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    }
    Spacer(Modifier.height(12.dp))
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        color = LocalSayItColors.current.secondary,
        fontSize = 13.5.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
    )
}

internal fun AppUiState.transcriptionKeyStatuses(rejected: Boolean) =
    if (rejected && keyStatuses[EnhancementProvider.GROQ] == "已設定") {
        keyStatuses + (EnhancementProvider.GROQ to "目前金鑰驗證失敗，請更換")
    } else keyStatuses

internal val Map<EnhancementProvider, String>.serviceHints: List<String?>
    get() = EnhancementProvider.entries.map { if (this[it] == "已設定") null else "先設定金鑰" }

internal val AppUiState.enhancementWarning: String?
    get() {
        if (!enhancementEnabled) return null
        val reasons = buildList {
            when (keyStatuses[enhancementProvider]) {
                "已設定" -> Unit
                "讀取失敗" -> add("金鑰讀取失敗")
                else -> add("未設定金鑰")
            }
            if (enhancementConsent == false) add("尚未同意傳送文字")
        }
        return if (reasons.isEmpty()) null
        else "整理尚不可用：${enhancementProvider.displayName} ${reasons.joinToString("、")}"
    }

internal val AppUiState.thresholdNotice: String?
    get() = if (shortTextClamped) "短文字門檻同步值超過上限，已調整為 ${Int.MAX_VALUE} 字" else null

internal fun parseThreshold(text: String): Int? = text.toIntOrNull()?.takeIf { it > 0 }

internal val AppUiState.shortTextTitle: String
    get() = if (!shortTextEnabled) "短文字門檻：全部送 AI 整理"
        else "短文字門檻：未滿 ${shortTextThreshold} 字不送 AI 整理"

@Composable
internal fun SettingsOverviewScreen(
    session: SyncSession,
    controller: AppController,
    state: AppUiState,
    onBack: () -> Unit,
    onOpenTranscription: () -> Unit,
    onOpenKeyboard: () -> Unit,
    onOpenPrivacy: () -> Unit,
    onOpenGeneral: () -> Unit,
    onOpenAbout: () -> Unit,
) {
    val c = LocalSayItColors.current
    if (session.scan != null) {
        key(session.scan) {
            SyncScreen(
                controller = controller,
                session = session,
                onManual = { session.close(onOpenTranscription) },
                onComplete = { session.close() },
            )
        }
        return
    }
    val keyWarn = state.keyStatuses[EnhancementProvider.GROQ] != "已設定" ||
        (state.enhancementEnabled && state.keyStatuses[state.enhancementProvider] != "已設定")
    val kbWarn = !state.keyboardEnabled || !state.hasMicPermission

    SettingsPageShell(title = "設定", backLabel = "返回", onBack = onBack) {
        SyncReminder(controller, session::start)
        listOfNotNull(state.enhancementWarning, state.thresholdNotice).forEach { notice ->
            Text(
                notice, color = c.warning, fontSize = 14.sp, lineHeight = 20.sp,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                    .background(c.warningBackground, RoundedCornerShape(16.dp)).padding(14.dp),
            )
        }
        AppPanel {
            AppRow(
                title = "從電腦更新",
                subtitle = "先在電腦按「顯示同步碼」",
                icon = Icons.Rounded.Laptop,
                chevron = true,
                onClick = session::start,
            )
        }
        Spacer(Modifier.height(16.dp))
        AppPanel {
            AppRow(
                title = "轉錄與整理",
                subtitle = when {
                    keyWarn -> "需要設定金鑰"
                    state.enhancementWarning != null -> "目前只轉文字"
                    state.enhancementEnabled -> "語音轉文字 · AI 整理"
                    else -> "只轉文字"
                },
                icon = Icons.Rounded.AutoAwesome,
                chevron = true,
                warning = keyWarn,
                onClick = onOpenTranscription,
            )
            HorizontalDivider(Modifier.padding(start = 52.dp), color = c.line)
            AppRow(
                title = "鍵盤",
                subtitle = if (kbWarn) "有項目需要處理" else "權限、觸覺回饋與測試",
                icon = Icons.Rounded.Keyboard,
                chevron = true,
                warning = kbWarn,
                onClick = onOpenKeyboard,
            )
        }
        Spacer(Modifier.height(16.dp))
        AppPanel {
            AppRow(
                title = "隱私",
                subtitle = "傳送同意與本機保存",
                icon = Icons.Rounded.Security,
                chevron = true,
                onClick = onOpenPrivacy,
            )
            HorizontalDivider(Modifier.padding(start = 52.dp), color = c.line)
            AppRow(
                title = "一般",
                subtitle = "外觀：${state.appearance.title}",
                icon = Icons.Rounded.Tune,
                chevron = true,
                onClick = onOpenGeneral,
            )
            HorizontalDivider(Modifier.padding(start = 52.dp), color = c.line)
            AppRow(
                title = "關於",
                subtitle = "版本 ${BuildConfig.VERSION_NAME}",
                icon = Icons.Rounded.Info,
                chevron = true,
                onClick = onOpenAbout,
            )
        }
    }
}

private val String.promptTooLong: Boolean get() = codePointCount(0, length) > 20_000

internal fun canSavePrompt(text: String, saved: String?) =
    text.isNotBlank() && text != saved && !text.promptTooLong

@Composable
fun TranscriptionSettingsScreen(
    groqRejected: Boolean,
    state: AppUiState,
    controller: AppController,
    onBack: () -> Unit,
) {
    val c = LocalSayItColors.current
    val scope = rememberCoroutineScope()

    val keyFocus = remember { FocusRequester() }
    var focusKey by remember { mutableStateOf(false) }
    var rejected by rememberSaveable { mutableStateOf(groqRejected) }
    val statuses = state.transcriptionKeyStatuses(rejected)
    // 金鑰格先顯示正在用的整理服務；Groq 金鑰沒設或被拒時先顯示 Groq，轉錄要用到它
    var selectedKeyProvider by remember {
        mutableStateOf(if (statuses[EnhancementProvider.GROQ] == "已設定") state.enhancementProvider else EnhancementProvider.GROQ)
    }
    val hasKey = state.keyStatuses[selectedKeyProvider] == "已設定"
    var replacing by remember(selectedKeyProvider) { mutableStateOf(false) }
    var keyInput by remember(selectedKeyProvider) { mutableStateOf("") }
    var validating by remember { mutableStateOf(false) }
    var confirmDeleteKey by remember { mutableStateOf(false) }
    var customPromptDraft by rememberSaveable { mutableStateOf<String?>(null) }

    SettingsPageShell(title = "轉錄與整理", onBack = onBack) {
        SectionHeader("API 金鑰（AndroidKeyStore 加密儲存）")
        AppPanel {
            var choosingProvider by remember { mutableStateOf(false) }
            Box {
                AppRow(
                    title = selectedKeyProvider.displayName,
                    subtitle = statuses[selectedKeyProvider] ?: "未設定",
                    warning = selectedKeyProvider == EnhancementProvider.GROQ && statuses[selectedKeyProvider] != "已設定",
                    onClick = if (validating) null else ({ choosingProvider = true }),
                    trailing = { Text("切換服務商", color = c.secondary, fontSize = 14.sp) },
                )
                DropdownMenu(choosingProvider, onDismissRequest = { choosingProvider = false }) {
                    EnhancementProvider.entries.forEach { provider ->
                        DropdownMenuItem(
                            text = { Text("${provider.displayName} · ${statuses.getValue(provider)}") },
                            onClick = {
                                selectedKeyProvider = provider
                                choosingProvider = false
                            },
                        )
                    }
                }
            }
            HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
            if (statuses[selectedKeyProvider] == "已設定" && !replacing) {
                AppRow(title = "更換金鑰", chevron = true, onClick = { replacing = true })
            } else Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    enabled = !validating,
                    shape = AppFieldShape,
                    colors = appFieldColors(),
                    value = keyInput,
                    onValueChange = { keyInput = it },
                    label = { Text("貼上 ${selectedKeyProvider.displayName} 金鑰") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth().focusRequester(keyFocus),
                )
                if (focusKey) LaunchedEffect(selectedKeyProvider) {
                    keyFocus.requestFocus()
                    focusKey = false
                }
                AppPrimaryButton(
                    title = if (validating) "驗證中…" else if (selectedKeyProvider == EnhancementProvider.GROQ) "驗證並儲存 Groq 金鑰" else "儲存 ${selectedKeyProvider.displayName} 金鑰",
                    enabled = !validating && keyInput.trim().isNotEmpty(),
                ) {
                    if (selectedKeyProvider == EnhancementProvider.GROQ) {
                        validating = true
                        scope.launch {
                            val res = controller.validateAndSaveGroqKey(keyInput)
                            validating = false
                            when (res) {
                                KeyValidationResult.Verified -> {
                                    rejected = false
                                    replacing = false
                                    keyInput = ""
                                    controller.showMessage("Groq 金鑰驗證通過並已儲存")
                                }
                                is KeyValidationResult.SavedUnverified -> {
                                    rejected = false
                                    replacing = false
                                    keyInput = ""
                                    controller.showMessage(res.message)
                                }
                                is KeyValidationResult.Failed -> controller.showMessage(res.reason)
                            }
                        }
                    } else {
                        // 手機上手動存整理服務的金鑰，就是要拿來整理：存成功就改用它
                        if (controller.saveApiKey(selectedKeyProvider, keyInput)) {
                            // 已經在用同一家（可能是跟電腦同步來的）就不改寫，免得斷掉「跟電腦一致」
                            if (state.enhancementProvider != selectedKeyProvider) controller.setEnhancementProvider(selectedKeyProvider)
                            keyInput = ""
                            replacing = false
                        }
                    }
                }
                if (selectedKeyProvider == EnhancementProvider.GROQ) GroqLinks()
            }
            if (hasKey && !validating) {
                HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
                TextButton(onClick = { confirmDeleteKey = true }, modifier = Modifier.padding(horizontal = 8.dp)) {
                    Text("刪除 ${selectedKeyProvider.displayName} 金鑰", color = c.secondary, fontSize = 14.sp)
                }
            }
        }

        SectionHeader("語音轉文字（Groq Whisper）")
        AppPanel {
            WhisperModel.entries.forEachIndexed { idx, model ->
                if (idx > 0) HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
                AppRow(
                    title = model.displayName,
                    subtitle = model.subtitle,
                    onClick = { controller.setWhisperModel(model) },
                    trailing = {
                        RadioButton(selected = state.whisperModel == model, onClick = { controller.setWhisperModel(model) })
                    },
                )
            }
            HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
            AppRow(
                title = "固定輸出繁體中文（台灣用字）",
                subtitle = "使用本機 OpenCC 轉換；說日文時部分漢字也會轉成繁體",
                trailing = {
                    Switch(checked = state.forceTraditionalChinese, onCheckedChange = controller::setForceTraditionalChinese)
                },
            )
        }

        SectionHeader("轉錄語言")
        AppPanel {
            TranscriptLanguage.entries.forEachIndexed { idx, lang ->
                if (idx > 0) HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
                AppRow(
                    title = lang.displayName,
                    onClick = { controller.setTranscriptLanguage(lang) },
                    trailing = {
                        RadioButton(selected = state.transcriptLanguage == lang, onClick = { controller.setTranscriptLanguage(lang) })
                    },
                )
            }
        }

        SectionHeader("AI 文字整理")
        AppPanel {
            AppRow(
                title = "啟用 AI 文字整理",
                subtitle = "自動去贅字、修錯字與補全形標點（關閉則只輸出轉錄原文）",
                trailing = {
                    Switch(checked = state.enhancementEnabled, onCheckedChange = controller::setEnhancementEnabled)
                },
            )
            if (state.enhancementEnabled) {
                val hints = statuses.serviceHints
                HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("整理服務商", color = c.secondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    AppSegments(
                        subtitles = hints,
                        titles = listOf("Groq", "OpenAI", "Claude", "Gemini"),
                        selectedIndex = EnhancementProvider.entries.indexOf(state.enhancementProvider),
                        onSelect = { index ->
                            val service = EnhancementProvider.entries[index]
                            if (hints[index] == null) {
                                controller.setEnhancementProvider(service)
                            } else if (!validating) {
                                selectedKeyProvider = service
                                focusKey = true
                            }
                        },
                    )
                }
                if (state.canFollowComputer) {
                    TextButton(onClick = controller::followComputer) { Text("跟電腦一致") }
                }
                val selectable = hints[state.enhancementProvider.ordinal] == null
                ModelCatalog.modelsFor(state.enhancementProvider).forEach { spec ->
                    HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
                    AppRow(
                        title = spec.displayName,
                        subtitle = "${spec.id} · ${spec.note}",
                        onClick = if (selectable) ({ controller.setEnhancementModel(spec.id) }) else null,
                        trailing = {
                            RadioButton(enabled = selectable, selected = state.enhancementModel == spec.id, onClick = { controller.setEnhancementModel(spec.id) })
                        },
                    )
                }
                HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    val count = state.shortTextThreshold
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(state.shortTextTitle, Modifier.weight(1f), color = c.ink, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
                        Switch(checked = state.shortTextEnabled, onCheckedChange = {
                            controller.setShortTextThreshold(if (it) count else 0)
                        })
                    }
                    state.thresholdNotice?.let { Text(it, color = c.warning) }
                    if (state.shortTextEnabled) {
                        var draft by remember(count) { mutableStateOf(count.toString()) }
                        val value = parseThreshold(draft)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(enabled = value != null && value > 1, onClick = {
                                draft = (value!! - 1).toString()
                            }) { Icon(Icons.Rounded.Remove, "減少字數") }
                            OutlinedTextField(
                                shape = AppFieldShape,
                                colors = appFieldColors(),
                                value = draft,
                                onValueChange = { draft = it },
                                modifier = Modifier.weight(1f),
                                label = { Text("字數") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                singleLine = true,
                                isError = value == null,
                            )
                            IconButton(enabled = value != null && value < Int.MAX_VALUE, onClick = {
                                draft = (value!! + 1).toString()
                            }) { Icon(Icons.Rounded.Add, "增加字數") }
                        }
                        if (value == null) Text("請輸入 1 到 2147483647 的整數", color = c.warning)
                        TextButton(enabled = value != null, onClick = {
                            controller.setShortTextThreshold(value!!)
                        }) { Text("儲存門檻") }
                    }
                }
            }
        }
        if (state.enhancementEnabled) {
            SectionHeader("整理方式")
            AppPanel {
                val options = if (state.hasSyncedPrompt) listOf(null) + PromptPreset.entries else PromptPreset.entries
                options.forEachIndexed { index, preset ->
                    if (index > 0) HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
                    AppRow(
                        title = preset?.displayName ?: "跟電腦一致",
                        subtitle = preset?.subtitle ?: "使用電腦上的整理設定",
                        onClick = {
                            if (preset == PromptPreset.CUSTOM) customPromptDraft = controller.beginCustomPrompt()
                            else controller.setPromptPreset(preset)
                        },
                        trailing = { RadioButton(selected = state.selectedPrompt == preset, onClick = null) },
                    )
                }
            }
        }
    }

    customPromptDraft?.let { draft ->
        AlertDialog(
            onDismissRequest = { customPromptDraft = null },
            containerColor = c.card,
            title = { Text("自訂指示", color = c.ink) },
            text = {
                OutlinedTextField(
                    shape = AppFieldShape,
                    colors = appFieldColors(),
                    value = draft,
                    onValueChange = {
                        customPromptDraft = it
                        controller.promptDraft = it
                    },
                    minLines = 8,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth(),
                    supportingText = {
                        if (draft.promptTooLong) Text("自訂指示超過 20,000 字元，請縮短後再儲存。", color = c.warning)
                    },
                )
            },
            confirmButton = {
                TextButton(enabled = canSavePrompt(draft, state.localCustomPrompt), onClick = {
                    controller.setCustomPrompt(draft)
                    customPromptDraft = null
                    controller.showMessage("已儲存自訂整理指示")
                }) { Text("儲存自訂指示") }
            },
            dismissButton = {
                TextButton(onClick = {
                    controller.promptDraft = null
                    customPromptDraft = null
                }) { Text("取消", color = c.secondary) }
            },
        )
    }

    if (confirmDeleteKey) {
        AlertDialog(
            onDismissRequest = { confirmDeleteKey = false },
            title = { Text("刪除 ${selectedKeyProvider.displayName} 金鑰？") },
            text = { Text("刪除後將無法使用該服務，直到重新填入。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteKey = false
                    controller.deleteApiKey(selectedKeyProvider)
                    if (selectedKeyProvider == EnhancementProvider.GROQ) rejected = false
                }) { Text("刪除", color = c.danger) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteKey = false }) { Text("取消") }
            },
        )
    }
}

@Composable
fun FloatingMicScreen(
    state: AppUiState,
    controller: AppController,
    onOpenKey: () -> Unit,
    onBack: () -> Unit,
) {
    val c = LocalSayItColors.current
    val context = LocalContext.current
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        controller.refresh()
        if (!granted) {
            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                android.net.Uri.fromParts("package", context.packageName, null)))
        }
    }
    // 原生 Android 會捲到 SayIt 那一列並標色；不認得這個參數的手機照常開啟設定頁。
    val openSystemPage = {
        context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).putExtra(":settings:fragment_args_key",
            ComponentName(context, FloatingMicService::class.java).flattenToString()))
    }
    SettingsPageShell(title = "浮動麥克風", onBack = onBack) {
        if (!state.floatingEnabled) {
            Text("用原本的鍵盤也能說話。只要設定一次。", color = c.secondary, fontSize = 15.sp, lineHeight = 22.sp)
            SectionHeader("等一下在系統設定這樣按")
            AppPanel(Modifier.padding(bottom = 14.dp)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    // 各家系統設定長得不一樣，只靠服務名稱和「最上面的開關」認路。
                    FloatingStep(1, "找到「SayIt 浮動麥克風」，點進去",
                        "沒看到的話，滑到最下面，先點「下載的應用程式」或「已安裝的應用程式」")
                    FloatingStep(2, "打開最上面的開關，再按「允許」", "系統會警告「完全控制」，這是 Android 的固定文字。開好會自動回到這裡")
                    Column(
                        Modifier.fillMaxWidth().background(c.secondaryBackground, RoundedCornerShape(14.dp)),
                    ) {
                        FloatingSwitch("使用「SayIt 浮動麥克風」", "打開這個", true)
                        HorizontalDivider(Modifier.padding(horizontal = 14.dp), color = c.line)
                        FloatingSwitch("捷徑", "不用開", false)
                    }
                }
            }
            Text(
                "「無障礙」權限只用來知道鍵盤、輸入框和游標在哪裡、是不是密碼欄，並把你說的話寫進去。你按「復原」時，刪掉剛寫的那段；按「SayIt 鍵盤」時，啟用並切到它。不讀取也不保存畫面內容。",
                color = c.secondary, fontSize = 14.sp, lineHeight = 21.sp,
            )
            Spacer(Modifier.height(14.dp))
            AppPrimaryButton(if (state.floatingConsent) "前往開啟無障礙服務" else "同意並前往開啟") {
                if (controller.agreeToFloating()) openSystemPage()
            }
            Text(
                "按下「言」按鈕才會錄音。錄音和詞庫會送到 Groq 轉成文字；使用整理功能時，文字會送到你選的服務。",
                color = c.secondary, fontSize = 13.5.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 10.dp),
            )
        } else {
            AppPanel { AppRow("已開啟", "用其他鍵盤時，「言」按鈕會出現在旁邊", Icons.Rounded.CheckCircle) }
        }
        val keyStatus = state.keyStatuses[EnhancementProvider.GROQ]
        val provider = state.enhancementProvider
        val asksEnhancement = state.enhancementEnabled && state.enhancementConsent == null &&
            state.keyStatuses[provider] == "已設定"
        val ready = state.hasMicPermission && keyStatus == "已設定" && state.groqAudioConsent && !asksEnhancement
        if (!ready) SectionHeader("還差這些才能使用")
        if (!ready) AppPanel {
            if (!state.hasMicPermission) {
                AppRow(EnvironmentIssue.MICROPHONE_DENIED.title, "點此允許錄音", chevron = true,
                    onClick = { mic.launch(Manifest.permission.RECORD_AUDIO) })
            }
            if (keyStatus != "已設定") {
                val issue = if (keyStatus == "讀取失敗") EnvironmentIssue.KEY_READ_FAILED else EnvironmentIssue.KEY_MISSING
                AppRow(issue.title, "前往設定金鑰", chevron = true, onClick = onOpenKey)
            }
            if (!state.groqAudioConsent) {
                AppRow("尚未同意傳送錄音", "將錄音與詞庫送到 Groq 轉成文字", trailing = {
                    TextButton(onClick = { controller.setGroqAudioConsent(true) }) { Text("同意") }
                })
            }
            if (asksEnhancement) {
                AppRow("要用 ${provider.displayName} 整理文字嗎？", "同意後，${provider.displayName} 會收到逐字稿、整理指示（含自訂指示），以及你選來修改的文字", trailing = {
                    TextButton(onClick = controller::useTranscriptionOnly) { Text("只轉文字") }
                    TextButton(onClick = { controller.setEnhancementConsent(true) }) { Text("同意") }
                })
            }
        }
        if (state.floatingEnabled && ready) {
            SectionHeader("試試看")
            var sample by rememberSaveable { mutableStateOf("") }
            OutlinedTextField(
                value = sample, onValueChange = { sample = it }, shape = AppFieldShape, colors = appFieldColors(),
                placeholder = { Text("點這裡，再按旁邊的「言」按鈕說話") },
                minLines = 2, modifier = Modifier.fillMaxWidth(),
            )
            Text(
                if (state.keyboardSelected) "現在用的是 SayIt 鍵盤，切換到其他鍵盤才會出現。"
                else "按一下開始說，再按一下寫進去。按住不動可以切到 SayIt 鍵盤，直接拖可以換位置。密碼欄不會出現。",
                color = c.secondary, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (state.floatingEnabled && state.floatingShortcut) {
            Text(
                "貼在螢幕邊緣、只露出半個的「言」是系統捷徑，點到會關掉浮動麥克風。到系統設定把「捷徑」關掉，它就會消失。",
                color = c.warning, fontSize = 14.sp, lineHeight = 21.sp,
                modifier = Modifier.fillMaxWidth().padding(top = 16.dp)
                    .background(c.warningBackground, RoundedCornerShape(16.dp))
                    .clickable(onClick = openSystemPage).padding(14.dp),
            )
        }
        if (state.floatingConsent) {
            TextButton(onClick = { controller.setFloatingConsent(false) }) { Text("停用", color = c.danger) }
        } else {
            TextButton(onClick = onBack) { Text("不同意", color = c.secondary) }
        }
    }
}

@Composable
private fun FloatingStep(number: Int, title: String, note: String) {
    val c = LocalSayItColors.current
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(26.dp).background(c.ink, CircleShape), contentAlignment = Alignment.Center) {
            Text("$number", color = c.inverse, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
        Column {
            Text(title, color = c.ink, fontSize = 16.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
            Text(note, color = c.secondary, fontSize = 13.5.sp, lineHeight = 19.sp)
        }
    }
}

/** 系統設定頁的示意，不能按。 */
@Composable
private fun FloatingSwitch(title: String, note: String, on: Boolean) {
    val c = LocalSayItColors.current
    Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = if (on) c.ink else c.secondary, fontSize = 15.sp)
            Text(note, color = if (on) c.good else c.secondary, fontSize = 13.5.sp,
                fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
        }
        Switch(checked = on, onCheckedChange = null)
    }
}

@Composable
fun KeyboardSettingsScreen(
    focusTrial: Boolean,
    state: AppUiState,
    controller: AppController,
    onOpenFloating: () -> Unit,
    onBack: () -> Unit,
) {
    val c = LocalSayItColors.current
    val context = LocalContext.current
    var testText by remember { mutableStateOf("") }
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        controller.refresh()
    }

    SettingsPageShell(title = "鍵盤", onBack = onBack) {
        AppPanel {
            AppRow(
                title = "系統鍵盤啟用狀態",
                icon = Icons.Rounded.Keyboard,
                subtitle = if (state.keyboardEnabled) "已在系統設定啟用 SayIt 語音鍵盤" else "尚未啟用，前往系統設定",
                chevron = true,
                warning = !state.keyboardEnabled,
                onClick = { ImeEnvironmentHelper.openImeSettings(context) },
            )
            HorizontalDivider(Modifier.padding(start = 52.dp), color = c.line)
            AppRow(
                title = "切換目前輸入法",
                icon = Icons.Rounded.Tune,
                subtitle = if (state.keyboardSelected) "目前作用中鍵盤為 SayIt" else "選擇 SayIt 語音鍵盤",
                chevron = true,
                onClick = { ImeEnvironmentHelper.showInputMethodPicker(context) },
            )
            HorizontalDivider(Modifier.padding(start = 52.dp), color = c.line)
            AppRow(
                title = "麥克風權限",
                icon = Icons.Rounded.Mic,
                subtitle = if (state.hasMicPermission) "已允許" else "未允許，點此授權",
                chevron = !state.hasMicPermission,
                warning = !state.hasMicPermission,
                onClick = { if (!state.hasMicPermission) micLauncher.launch(Manifest.permission.RECORD_AUDIO) },
            )
            HorizontalDivider(Modifier.padding(start = 52.dp), color = c.line)
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                AppRow(
                    title = "浮動麥克風",
                    icon = Icons.Rounded.Mic,
                    subtitle = if (state.floatingEnabled) "已開啟" else "未開啟",
                    chevron = true,
                    onClick = onOpenFloating,
                )
                HorizontalDivider(Modifier.padding(start = 52.dp), color = c.line)
            }
            AppRow(
                title = "觸覺回饋",
                icon = Icons.Rounded.Vibration,
                subtitle = "按鍵與錄音時輕震",
                trailing = { Switch(checked = state.hapticFeedback, onCheckedChange = controller::setHapticFeedback) },
            )
        }

        val trial = remember { FocusRequester() }
        SectionHeader("鍵盤測試區")
        OutlinedTextField(
            shape = AppFieldShape,
            colors = appFieldColors(),
            value = testText,
            onValueChange = { testText = it },
            placeholder = { Text("點這裡試說或打字") },
            minLines = 5,
            modifier = Modifier.fillMaxWidth().focusRequester(trial),
        )
        LaunchedEffect(focusTrial) {
            if (focusTrial) trial.requestFocus()
        }
    }
}

@Composable
fun PrivacySettingsScreen(
    state: AppUiState,
    controller: AppController,
    onBack: () -> Unit,
) {
    val c = LocalSayItColors.current
    val context = LocalContext.current
    var confirmDeleteAll by remember { mutableStateOf(false) }

    SettingsPageShell(title = "隱私", onBack = onBack) {
        SectionHeader("傳送同意")
        Text("按「送出」或錄滿 10 分鐘才傳送錄音。", color = c.secondary, fontSize = 14.sp, lineHeight = 20.sp)
        Spacer(Modifier.height(10.dp))
        AppPanel {
            AppRow(
                title = "錄音 → Groq 轉文字",
                subtitle = if (state.groqAudioConsent) "已同意" else "未同意／已撤回",
                warning = !state.groqAudioConsent,
                trailing = {
                    TextButton(onClick = { controller.setGroqAudioConsent(!state.groqAudioConsent) }) {
                        Text(if (state.groqAudioConsent) "撤回" else "同意")
                    }
                },
            )
            HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
            val enhAgreed = state.enhancementConsent == true
            AppRow(
                title = "文字 → AI 整理（${state.enhancementProvider.displayName}）",
                subtitle = when {
                    !enhAgreed -> "未同意：目前只轉文字不整理。同意後，會收到逐字稿、整理指示（含自訂指示），以及你選來修改的文字"
                    state.editConsent == true -> "已同意傳送逐字稿、整理指示（含自訂指示），以及你選來修改的文字"
                    else -> "已同意傳送轉錄文字進行整理"
                },
                trailing = {
                    TextButton(onClick = { controller.setEnhancementConsent(!enhAgreed) }) {
                        Text(if (enhAgreed) "撤回全部" else "同意")
                    }
                },
            )
            if (!enhAgreed && state.hasAnyEnhancementConsent) {
                HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
                AppRow(
                    title = "撤回所有整理服務的同意",
                    destructive = true,
                    onClick = { controller.revokeAllEnhancementConsents() },
                )
            }
        }

        SectionHeader("本機保存（已排除系統雲端備份）")
        AppPanel {
            AppRow(
                title = "保存口述記錄",
                subtitle = "僅存於本機，不上傳或同步",
                trailing = { Switch(checked = state.savesRecords, onCheckedChange = controller::setSavesRecords) },
            )
        }
        SectionHeader("保留期間")
        AppPanel {
            RecordRetention.entries.forEachIndexed { index, option ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
                AppRow(
                    title = option.title,
                    onClick = { controller.setRetention(option) },
                    trailing = { RadioButton(selected = state.retention == option, onClick = { controller.setRetention(option) }) },
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        AppPanel {
            AppRow(
                title = "刪除全部記錄與待重送錄音",
                subtitle = "無法復原",
                destructive = true,
                chevron = true,
                onClick = { confirmDeleteAll = true },
            )
        }

        Spacer(Modifier.height(14.dp))
        AppPanel {
            AppRow(
                title = "隱私權政策",
                trailing = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = c.secondary) },
                onClick = { openUrl(context, SayItUrls.PRIVACY) },
            )
        }
    }

    if (confirmDeleteAll) {
        AlertDialog(
            onDismissRequest = { confirmDeleteAll = false },
            title = { Text("刪除全部記錄？") },
            text = { Text("將清除這支手機上的所有口述記錄與未送出錄音檔，無法復原。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDeleteAll = false
                    controller.deleteAllRecords()
                }) { Text("刪除全部", color = c.danger) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteAll = false }) { Text("取消") }
            },
        )
    }
}

@Composable
fun GeneralSettingsScreen(
    state: AppUiState,
    controller: AppController,
    onBack: () -> Unit,
) {
    val c = LocalSayItColors.current
    SettingsPageShell(title = "一般", onBack = onBack) {
        SectionHeader("外觀")
        AppPanel {
            AppearanceMode.entries.forEachIndexed { idx, mode ->
                if (idx > 0) HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
                AppRow(
                    title = mode.title,
                    onClick = { controller.setAppearance(mode) },
                    trailing = {
                        Row(Modifier.size(46.dp, 30.dp).background(c.secondary, RoundedCornerShape(6.dp)).padding(1.dp)) {
                            val paper = Color(0xFFF3F0E8)
                            val ink = Color(0xFF1B1A18)
                            Box(Modifier.size(22.dp, 28.dp).background(if (mode == AppearanceMode.DARK) ink else paper,
                                RoundedCornerShape(topStart = 5.dp, bottomStart = 5.dp)))
                            Box(Modifier.size(22.dp, 28.dp).background(if (mode == AppearanceMode.LIGHT) paper else ink,
                                RoundedCornerShape(topEnd = 5.dp, bottomEnd = 5.dp)))
                        }
                        RadioButton(selected = state.appearance == mode, onClick = { controller.setAppearance(mode) })
                    },
                )
            }
        }
    }
}

@Composable
fun AboutSettingsScreen(onBack: () -> Unit) {
    val c = LocalSayItColors.current
    val context = LocalContext.current
    SettingsPageShell(title = "關於", onBack = onBack) {
        Column(Modifier.fillMaxWidth().padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            AppSeal(76.dp)
            Spacer(Modifier.height(12.dp))
            AppTitle("SayIt")
            Text("版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）", color = c.secondary, fontSize = 14.sp)
        }
        AppPanel {
            AppRow(
                title = "開源專案（GitHub）",
                trailing = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = c.secondary) },
                onClick = { openUrl(context, SayItUrls.GITHUB) },
            )
            HorizontalDivider(Modifier.padding(start = 16.dp), color = c.line)
            AppRow(
                title = "回報問題",
                trailing = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, tint = c.secondary) },
                onClick = { openUrl(context, SayItUrls.ISSUES) },
            )
        }
    }
}
