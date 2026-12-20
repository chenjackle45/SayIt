package tw.jackle.sayit.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tw.jackle.sayit.core.api.KeyValidationResult
import tw.jackle.sayit.core.storage.ImeEnvironmentHelper
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.ui.theme.AppFieldShape
import tw.jackle.sayit.ui.theme.AppPanel
import tw.jackle.sayit.ui.theme.AppPrimaryButton
import tw.jackle.sayit.ui.theme.AppRow
import tw.jackle.sayit.ui.theme.AppSeal
import tw.jackle.sayit.ui.theme.AppTitle
import tw.jackle.sayit.ui.theme.LocalSayItColors
import tw.jackle.sayit.ui.theme.SayItUrls
import tw.jackle.sayit.ui.theme.appFieldColors

@Composable
internal fun OnboardingScreen(
    session: SyncSession,
    state: AppUiState,
    controller: AppController,
    onSetUpFloating: () -> Unit,
) {
    val c = LocalSayItColors.current
    val context = LocalContext.current

    var step by rememberSaveable { mutableIntStateOf(0) }
    var testText by remember { mutableStateOf("") }
    var baselineInsertionId by remember { mutableStateOf(state.lastVoiceInsertionId) }
    var trialSucceeded by remember { mutableStateOf(false) }
    var manual by rememberSaveable { mutableStateOf(false) }
    var othersNote by remember { mutableStateOf("") }

    if (session.scan != null) {
        key(session.scan) {
            SyncScreen(
                controller = controller,
                session = session,
                onManual = {
                    session.close {
                        step = 3
                        manual = true
                    }
                },
                onComplete = { result ->
                    session.close()
                    othersNote = result.otherServicesNote()
                    baselineInsertionId = state.lastVoiceInsertionId
                    step = 4
                },
            )
        }
        return
    }
    // 進入同步時移除手動驗證的作用域與結果，鍵盤叫起也走相同路徑。
    val scope = rememberCoroutineScope()
    var apiKey by remember { mutableStateOf("") }
    var savingKey by remember { mutableStateOf(false) }
    var keyError by remember { mutableStateOf("") }
    var keyResult by remember { mutableStateOf<KeyValidationResult?>(null) }

    fun setManualKey(value: String) {
        apiKey = value
        keyError = ""
        keyResult = null
    }

    if (step == 3 && !manual) {
        SyncIntro(
            controller = controller,
            onStart = session::start,
            onManual = { manual = true },
        )
        return
    }
    BackHandler(enabled = step == 3 && !savingKey) { manual = false }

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

    val hasKey = state.keyStatuses[EnhancementProvider.GROQ] == "已設定"
    var replacingKey by rememberSaveable { mutableStateOf(false) }
    val showSavedKey = hasKey && !replacingKey && apiKey.isBlank()
    val titles = listOf(
        "說好話，\n打好字",
        "啟用 SayIt 語音鍵盤",
        if (state.hasMicPermission) "麥克風已就緒" else "允許使用麥克風",
        if (showSavedKey) "Groq 金鑰" else "貼上 Groq 金鑰",
        "試著說一句話",
        "用原本的鍵盤\n也能說話",
    )
    // 試完一句後，符合條件才多一頁推薦浮動麥克風；不符合就直接完成。
    fun finishTrial() {
        if (state.shouldSuggestFloating) step = 5 else controller.completeOnboarding()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(c.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = if (step == 0) 28.dp else 20.dp, vertical = 16.dp),
    ) {
        Column(
            horizontalAlignment = if (step == 0) Alignment.CenterHorizontally else Alignment.Start,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            SyncReminder(controller, session::start)
            if (step == 0) {
                Spacer(Modifier.height(50.dp))
                AppSeal(size = 96.dp)
                Spacer(Modifier.height(18.dp))
            } else if (step in 1..3) {
                OnboardingSteps(step)
            }

            if (step == 0) {
                // 讓字型收窄全形逗號的留白，保留標題原文與換行。
                ProvideTextStyle(TextStyle(fontFeatureSettings = "halt")) {
                    AppTitle(titles[step], 38f, TextAlign.Center)
                }
            } else {
                AppTitle(titles[step], 29f)
            }
            Spacer(Modifier.height(14.dp))

            when (step) {
                0 -> {
                    Text(
                        text = "在任何 App 開口說話，\nSayIt 就幫你打字。",
                        color = c.secondary,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                        modifier = Modifier.padding(horizontal = 16.dp),
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(16.dp))
                    Text(
                        lineHeight = 20.sp,
                        text = "你說的話不會傳給我們，\n只用來轉成文字。",
                        color = c.secondary,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                }

                1 -> {
                    Text(
                        text = if (state.keyboardEnabled) "輸入文字時，隨時可以切換鍵盤。"
                            else "在「螢幕鍵盤」打開 SayIt，再回到這裡。",
                        color = c.secondary, fontSize = 16.sp, lineHeight = 24.sp,
                    )
                    Spacer(Modifier.height(18.dp))
                    AppPanel {
                        AppRow(
                            title = "SayIt 語音鍵盤",
                            subtitle = when {
                                !state.keyboardEnabled -> "尚未啟用"
                                state.keyboardSelected -> "已啟用 · 目前使用中"
                                else -> "已啟用 · 尚未選用"
                            },
                            icon = if (state.keyboardEnabled) Icons.Rounded.CheckCircle else Icons.Rounded.Keyboard,
                            warning = !state.keyboardEnabled,
                        )
                        if (state.keyboardEnabled) {
                            SetupAction(if (state.keyboardSelected) "切換鍵盤" else "切換為 SayIt 鍵盤") {
                                ImeEnvironmentHelper.showInputMethodPicker(context)
                            }
                        }
                    }
                }

                2 -> {
                    Text(
                        text = "點麥克風開始錄音，說完按「送出」。",
                        color = c.secondary, fontSize = 16.sp, lineHeight = 24.sp,
                    )
                    Spacer(Modifier.height(18.dp))
                    AppPanel {
                        AppRow(
                            title = "麥克風權限",
                            subtitle = if (state.hasMicPermission) "已允許 · 可以開始錄音" else "語音輸入需要麥克風",
                            icon = if (state.hasMicPermission) Icons.Rounded.CheckCircle else Icons.Rounded.Mic,
                            warning = !state.hasMicPermission,
                        )
                    }
                }

                3 -> if (showSavedKey) {
                    AppPanel {
                        AppRow(title = "已儲存 Groq 金鑰", subtitle = "可以直接進入下一步", icon = Icons.Rounded.CheckCircle)
                        SetupAction("更換金鑰") { replacingKey = true }
                    }
                } else {
                    Text("你的錄音會交給 Groq 轉成文字。", color = c.secondary, fontSize = 15.sp)
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        shape = AppFieldShape,
                        colors = appFieldColors(),
                        value = apiKey,
                        isError = keyError.isNotEmpty(),
                        onValueChange = { setManualKey(it) },
                        label = { Text("Groq 金鑰（gsk_…）") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        enabled = !savingKey,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (keyError.isNotEmpty()) {
                        Text(keyError, color = c.warning, fontSize = 14.sp, modifier = Modifier.padding(top = 4.dp))
                    }
                    if (keyResult is KeyValidationResult.SavedUnverified) {
                        Text((keyResult as KeyValidationResult.SavedUnverified).message, color = c.warning, fontSize = 14.sp)
                    }
                    TextButton(
                        enabled = !savingKey,
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            if (clip.isNotBlank()) setManualKey(clip.trim())
                        },
                    ) { Text("從剪貼簿貼上") }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "還沒有金鑰？登入 Groq，按 Create API Key，複製 gsk_ 開頭的金鑰。",
                        color = c.secondary, fontSize = 14.sp, lineHeight = 20.sp,
                    )
                    Spacer(Modifier.height(8.dp))
                    GroqLinks()
                }

                4 -> {
                    listOf("點輸入框", "切到 SayIt", "點中間麥克風說話，說完按「送出」").forEachIndexed { index, instruction ->
                        Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("0${index + 1}", color = c.secondary, fontSize = 13.sp, modifier = Modifier.width(30.dp))
                            Text(instruction, color = c.ink, fontSize = 14.sp, lineHeight = 20.sp)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    OutlinedTextField(
                        shape = AppFieldShape,
                        colors = appFieldColors(),
                        value = testText,
                        onValueChange = { testText = it },
                        placeholder = { Text("點這裡，試說一句話…") },
                        minLines = 5,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    SetupAction("開啟鍵盤切換器（選 SayIt）") {
                        ImeEnvironmentHelper.showInputMethodPicker(context)
                    }
                    if (trialSucceeded) {
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Check, null, Modifier.size(20.dp), tint = c.good)
                            Spacer(Modifier.width(6.dp))
                            Text("成功收到 SayIt 語音文字！", color = c.good, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (othersNote.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(othersNote, color = c.secondary, fontSize = 13.sp, lineHeight = 19.sp)
                    }
                }
                5 -> {
                    Text(
                        "不想換鍵盤的時候，SayIt 可以在你原本的鍵盤旁邊放一個「言」按鈕。按一下開始說，再按一下，文字就寫進去。",
                        color = c.secondary,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("要到系統設定開一次。現在不設也可以，之後在「設定 → 鍵盤 → 浮動麥克風」打開。", color = c.secondary, fontSize = 14.sp, lineHeight = 21.sp)
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().heightIn(min = 104.dp)) {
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
                    if (hasKey && apiKey.isBlank()) {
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
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(enabled = !savingKey, onClick = { manual = false }) {
                            Text("返回從電腦同步", color = c.secondary)
                        }
                        TextButton(enabled = !savingKey, onClick = {
                            baselineInsertionId = state.lastVoiceInsertionId
                            step = 4
                        }) { Text("稍後再設", color = c.secondary) }
                    }
                }
                4 -> {
                    AppPrimaryButton("完成", enabled = trialSucceeded || testText.isNotBlank()) { finishTrial() }
                    TextButton(onClick = { finishTrial() }) {
                        Text(if (state.shouldSuggestFloating) "略過試說" else "略過，直接進入主畫面", color = c.secondary)
                    }
                }
                5 -> {
                    AppPrimaryButton("設定浮動麥克風") {
                        controller.dismissFloatingIntro()
                        controller.completeOnboarding()
                        onSetUpFloating()
                    }
                    TextButton(onClick = {
                        controller.dismissFloatingIntro()
                        controller.completeOnboarding()
                    }) {
                        Text("先跳過", color = c.secondary)
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupAction(title: String, onClick: () -> Unit) {
    val c = LocalSayItColors.current
    Box(Modifier.background(c.secondaryBackground, AppFieldShape)) {
        AppRow(title = title, chevron = true, onClick = onClick)
    }
}

@Composable
internal fun OnboardingSteps(step: Int) {
    val c = LocalSayItColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.padding(top = (LocalConfiguration.current.screenHeightDp / 3 - 150).coerceAtLeast(0).dp)
            .heightIn(min = 44.dp),
    ) {
        for (i in 1..3) {
            Box(
                modifier = Modifier
                    .width(22.dp)
                    .height(5.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (i <= step) c.ink else c.line),
            )
        }
        Text("步驟 $step／3", color = c.secondary, fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
internal fun GroqLinks() {
    val c = LocalSayItColors.current
    val context = LocalContext.current
    Row(
        modifier = Modifier.fillMaxWidth().background(c.secondaryBackground, AppFieldShape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = { openUrl(context, SayItUrls.GROQ_KEYS) }, modifier = Modifier.weight(1f)) {
            Text("到 Groq 申請", fontSize = 14.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.width(4.dp))
            Icon(Icons.AutoMirrored.Rounded.OpenInNew, null, Modifier.size(16.dp))
        }
        TextButton(onClick = { openUrl(context, SayItUrls.GROQ_TUTORIAL) }, modifier = Modifier.weight(1f)) {
            Text("看圖文教學", color = c.secondary)
        }
    }
}

fun openUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
