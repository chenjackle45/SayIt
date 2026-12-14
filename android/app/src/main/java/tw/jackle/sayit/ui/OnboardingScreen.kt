package tw.jackle.sayit.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tw.jackle.sayit.core.api.KeyValidationResult
import tw.jackle.sayit.core.storage.ImeEnvironmentHelper
import tw.jackle.sayit.core.sync.DesktopKeyQr
import tw.jackle.sayit.core.sync.ScanOutcome
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.ui.theme.AppPanel
import tw.jackle.sayit.ui.theme.AppPrimaryButton
import tw.jackle.sayit.ui.theme.AppRow
import tw.jackle.sayit.ui.theme.AppSeal
import tw.jackle.sayit.ui.theme.AppTitle
import tw.jackle.sayit.ui.theme.LocalSayItColors
import tw.jackle.sayit.ui.theme.SayItUrls

@Composable
fun OnboardingScreen(
    state: AppUiState,
    controller: AppController,
) {
    val c = LocalSayItColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var step by remember { mutableIntStateOf(0) }
    var apiKey by remember { mutableStateOf("") }
    var savingKey by remember { mutableStateOf(false) }
    var keyError by remember { mutableStateOf("") }
    var keyResult by remember { mutableStateOf<KeyValidationResult?>(null) }
    var testText by remember { mutableStateOf("") }
    var baselineInsertionId by remember { mutableStateOf(state.lastVoiceInsertionId) }
    var trialSucceeded by remember { mutableStateOf(false) }
    val keyScanner = remember { controller.createKeyQrScanner(context) }
    val canScanKeys = remember { keyScanner.isSupported() }
    // 掃碼結果放在掃碼按鈕正下方：放在貼上欄下面會在畫面外，使用者看不到
    var scanNote by remember { mutableStateOf("") }
    var scanNoteIsError by remember { mutableStateOf(false) }
    var othersNote by remember { mutableStateOf("") }
    var importedFromDesktop by remember { mutableStateOf(false) }

    LaunchedEffect(step) {
        if (step == 3) keyScanner.prepare()
    }

    // 手動輸入與「從剪貼簿貼上」共用：換了金鑰，上一輪驗證與掃碼結果都不再適用
    fun setManualKey(value: String) {
        apiKey = value
        keyError = ""
        keyResult = null
        importedFromDesktop = false
        scanNote = ""
        othersNote = ""
    }

    fun scanDesktopKeys() {
        keyError = ""
        scanNote = ""
        // othersNote 不在這裡清：取消或掃錯時保留上一輪已存成功的清單，新一輪匯入完成才替換
        fun fail(reason: String) {
            scanNote = reason
            scanNoteIsError = true
        }
        keyScanner.scan { outcome ->
            when (outcome) {
                is ScanOutcome.Scanned -> when (val parsed = DesktopKeyQr.parse(outcome.raw)) {
                    is DesktopKeyQr.Parsed.Invalid -> fail(parsed.reason)
                    is DesktopKeyQr.Parsed.Keys -> {
                        keyResult = null
                        savingKey = true
                        scope.launch {
                            val result = controller.importDesktopKeys(parsed.keys)
                            keyResult = result.groq
                            savingKey = false
                            importedFromDesktop = result.groq !is KeyValidationResult.Failed
                            othersNote = buildList {
                                if (result.savedOthers.isNotEmpty()) add("另外帶入：" + result.savedOthers.joinToString("、") { it.displayName })
                                if (result.failedOthers.isNotEmpty()) add("沒存成功：" + result.failedOthers.joinToString("、") { it.displayName } + "，可到設定頁手動貼上")
                            }.joinToString("\n")
                            when (val groq = result.groq) {
                                KeyValidationResult.Verified -> {
                                    baselineInsertionId = state.lastVoiceInsertionId
                                    step = 4
                                }
                                is KeyValidationResult.Failed -> fail(groq.reason)
                                is KeyValidationResult.SavedUnverified -> {
                                    scanNote = groq.message
                                    scanNoteIsError = false
                                }
                            }
                        }
                    }
                }
                ScanOutcome.Canceled -> {
                    scanNote = "已取消掃碼。可以再掃一次，或在下方手動貼上。"
                    scanNoteIsError = false
                }
                is ScanOutcome.Unavailable -> fail(outcome.reason)
            }
        }
    }

    val micLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        controller.refresh()
    }

    LaunchedEffect(step) {
        if (step == 1 || step == 4) {
            while (true) {
                controller.refresh()
                delay(600L)
            }
        }
    }

    LaunchedEffect(state.lastVoiceInsertionId, testText) {
        if (step == 4 && testText.isNotBlank() && state.lastVoiceInsertionId != null && state.lastVoiceInsertionId != baselineInsertionId) {
            trialSucceeded = true
        }
    }

    val titles = listOf(
        "說好話，打好字",
        "啟用 SayIt 語音鍵盤",
        "允許使用麥克風",
        "貼上 Groq 金鑰",
        "試著說一句話",
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = if (step == 0) 28.dp else 22.dp, vertical = 14.dp),
    ) {
        Column(
            horizontalAlignment = if (step == 0) Alignment.CenterHorizontally else Alignment.Start,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            if (step == 0) {
                Spacer(Modifier.height(72.dp))
                AppSeal(size = 120.dp)
                Spacer(Modifier.height(22.dp))
            } else if (step in 1..3) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(vertical = 10.dp),
                ) {
                    for (i in 1..3) {
                        Box(
                            modifier = Modifier
                                .width(24.dp)
                                .height(5.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(if (i <= step) c.ink else c.line),
                        )
                    }
                    Text("步驟 $step／3", color = c.secondary, fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp))
                }
            }

            AppTitle(
                text = titles[step],
                sizeSp = if (step == 0) 36f else 28f,
                align = if (step == 0) TextAlign.Center else TextAlign.Start,
            )
            Spacer(Modifier.height(14.dp))

            when (step) {
                0 -> {
                    Text(
                        text = "SayIt 是語音鍵盤：在任何 App 點一下說話，整理好的文字直接打進去。錄音直接送到你自己的 Groq 帳號，SayIt 沒有伺服器。",
                        color = c.secondary,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                        textAlign = TextAlign.Center,
                    )
                }

                1 -> {
                    Text(
                        text = "開啟系統的「螢幕鍵盤」設定，把「SayIt 語音鍵盤」打開，再切到 SayIt 即可使用。",
                        color = c.secondary,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                    )
                    Spacer(Modifier.height(14.dp))
                    AppPanel {
                        AppRow(
                            title = "系統已啟用 SayIt 鍵盤",
                            subtitle = if (state.keyboardEnabled) "已偵測到啟用" else "尚未開啟——點下方按鈕前往設定",
                            icon = if (state.keyboardEnabled) Icons.Default.CheckCircle else Icons.Default.Keyboard,
                            warning = !state.keyboardEnabled,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    if (state.keyboardEnabled) {
                        OutlinedButton(
                            onClick = { ImeEnvironmentHelper.showInputMethodPicker(context) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (state.keyboardSelected) "目前已是 SayIt 鍵盤 ✓" else "切換為 SayIt 鍵盤")
                        }
                    }
                }

                2 -> {
                    Text(
                        text = "點一下麥克風才會開始錄音；再點一下就停止。SayIt 不會在背景偷聽。",
                        color = c.secondary,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                    )
                    Spacer(Modifier.height(28.dp))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(120.dp)
                            .align(Alignment.CenterHorizontally)
                            .clip(CircleShape)
                            .background(if (state.hasMicPermission) c.goodBackground else c.card),
                    ) {
                        Icon(
                            imageVector = if (state.hasMicPermission) Icons.Default.CheckCircle else Icons.Default.Mic,
                            contentDescription = null,
                            tint = if (state.hasMicPermission) c.good else c.ink,
                            modifier = Modifier.size(54.dp),
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = if (state.hasMicPermission) "已允許使用麥克風" else "請允許麥克風權限以使用語音輸入",
                        color = if (state.hasMicPermission) c.good else c.secondary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                }

                3 -> {
                    Text(
                        text = "SayIt 使用你自己的 Groq 帳號轉文字（有每日免費額度，申請約 3 分鐘）。",
                        color = c.secondary,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    if (canScanKeys) {
                        OutlinedButton(
                            onClick = { scanDesktopKeys() },
                            enabled = !savingKey,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("從電腦掃碼帶入") }
                        Text(
                            "已在電腦用 SayIt：在電腦的設定頁按「帶到 Android 手機」，再掃畫面上的 QR 碼。沒有電腦版就照下面申請、貼上。",
                            color = c.secondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        if (scanNote.isNotEmpty()) {
                            Text(scanNote, color = if (scanNoteIsError) c.warning else c.secondary, fontSize = 14.sp, modifier = Modifier.padding(top = 6.dp))
                        }
                        if (othersNote.isNotEmpty()) {
                            Text(othersNote, color = c.secondary, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                    Text("① 到 Groq 用 Google 登入\n② 按 Create API Key\n③ 複製 gsk_ 開頭那串金鑰", color = c.ink, fontSize = 14.5.sp, lineHeight = 22.sp)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { openUrl(context, SayItUrls.GROQ_KEYS) },
                            modifier = Modifier.weight(1f),
                        ) { Text("到 Groq 申請 ↗") }
                        OutlinedButton(
                            onClick = { openUrl(context, SayItUrls.GROQ_TUTORIAL) },
                            modifier = Modifier.weight(1f),
                        ) { Text("看圖文教學") }
                    }
                    Spacer(Modifier.height(14.dp))
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = { setManualKey(it) },
                        label = { Text("Groq 金鑰（gsk_…）") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        enabled = !savingKey,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            enabled = !savingKey,
                            onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                                if (clip.isNotBlank()) setManualKey(clip.trim())
                            },
                        ) { Text("從剪貼簿貼上") }
                    }
                    if (keyError.isNotEmpty()) {
                        Text(keyError, color = c.warning, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                    if (keyResult is KeyValidationResult.SavedUnverified && !importedFromDesktop) {
                        Text((keyResult as KeyValidationResult.SavedUnverified).message, color = c.warning, fontSize = 14.sp)
                    }
                    if (state.keyStatuses[EnhancementProvider.GROQ] == "已設定") {
                        Text("目前已有已儲存的 Groq 金鑰。", color = c.good, fontSize = 14.sp)
                    }
                }

                4 -> {
                    Text(
                        text = "點下方輸入框 → 切換到 SayIt 鍵盤（點 🌐）→ 點中間麥克風說話！",
                        color = c.secondary,
                        fontSize = 14.5.sp,
                        lineHeight = 21.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = { ImeEnvironmentHelper.showInputMethodPicker(context) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("開啟鍵盤切換器（選 SayIt）") }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = testText,
                        onValueChange = { testText = it },
                        placeholder = { Text("在這裡點一下並用語音說一句話…") },
                        minLines = 5,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (trialSucceeded) {
                        Spacer(Modifier.height(10.dp))
                        Text("✓ 成功收到 SayIt 語音文字！", color = c.good, fontWeight = FontWeight.SemiBold)
                    }
                    if (importedFromDesktop && othersNote.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(othersNote, color = c.secondary, fontSize = 13.sp, lineHeight = 19.sp)
                    }
                    if (importedFromDesktop) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "要把電腦上的詞庫也帶過來：在電腦 SayIt 的字典頁按「匯出」，把檔案傳到手機，再到這裡的詞庫頁按「匯入桌面版 JSON」。",
                            color = c.secondary,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            when (step) {
                0 -> {
                    AppPrimaryButton("開始設定（約 1 分鐘）") { step = 1 }
                    TextButton(onClick = { openUrl(context, SayItUrls.PRIVACY) }) {
                        Text("隱私政策", color = c.secondary)
                    }
                }
                1 -> {
                    if (state.keyboardEnabled) {
                        AppPrimaryButton("下一步") { step = 2 }
                        TextButton(onClick = { ImeEnvironmentHelper.openImeSettings(context) }) {
                            Text("再開啟一次設定", color = c.secondary)
                        }
                    } else {
                        AppPrimaryButton("前往系統鍵盤設定") { ImeEnvironmentHelper.openImeSettings(context) }
                        TextButton(onClick = { step = 2 }) {
                            Text("先略過", color = c.secondary)
                        }
                    }
                }
                2 -> {
                    AppPrimaryButton(if (state.hasMicPermission) "下一步" else "允許麥克風") {
                        if (state.hasMicPermission) step = 3
                        else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                    if (!state.hasMicPermission) {
                        TextButton(onClick = { step = 3 }) { Text("先略過", color = c.secondary) }
                    }
                }
                3 -> {
                    if (state.keyStatuses[EnhancementProvider.GROQ] == "已設定" && apiKey.isBlank()) {
                        // 重掃驗證中不能跳頁：驗證結果要留在這一頁顯示
                        AppPrimaryButton("下一步", enabled = !savingKey) {
                            baselineInsertionId = state.lastVoiceInsertionId
                            step = 4
                        }
                    } else if (keyResult is KeyValidationResult.SavedUnverified) {
                        AppPrimaryButton("下一步") {
                            baselineInsertionId = state.lastVoiceInsertionId
                            step = 4
                        }
                    } else {
                        AppPrimaryButton(
                            title = if (savingKey) "驗證中…" else "驗證並儲存",
                            enabled = !savingKey && apiKey.trim().isNotEmpty(),
                        ) {
                            savingKey = true
                            keyError = ""
                            scope.launch {
                                val res = controller.validateAndSaveGroqKey(apiKey)
                                keyResult = res
                                savingKey = false
                                when (res) {
                                    KeyValidationResult.Verified -> {
                                        baselineInsertionId = state.lastVoiceInsertionId
                                        step = 4
                                    }
                                    is KeyValidationResult.Failed -> keyError = res.reason
                                    is KeyValidationResult.SavedUnverified -> Unit
                                }
                            }
                        }
                    }
                    TextButton(enabled = !savingKey, onClick = {
                        baselineInsertionId = state.lastVoiceInsertionId
                        step = 4
                    }) { Text("稍後再設", color = c.secondary) }
                }
                4 -> {
                    AppPrimaryButton("完成", enabled = trialSucceeded || testText.isNotBlank()) {
                        controller.completeOnboarding()
                    }
                    TextButton(onClick = { controller.completeOnboarding() }) {
                        Text("略過，直接進入主畫面", color = c.secondary)
                    }
                }
            }
        }
    }
}

fun openUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
