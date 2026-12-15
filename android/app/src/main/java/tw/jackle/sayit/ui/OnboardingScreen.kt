package tw.jackle.sayit.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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

    val titles = listOf(
        "說好話，\n打好字",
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
            .padding(horizontal = if (step == 0) 28.dp else 24.dp, vertical = 16.dp),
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
                Spacer(Modifier.height(24.dp))
                AppSeal(size = 132.dp)
                Spacer(Modifier.height(34.dp))
            } else if (step in 1..3) {
                OnboardingSteps(step)
            }

            AppTitle(
                text = titles[step],
                sizeSp = if (step == 0) 38f else 29f,
                align = if (step == 0) TextAlign.Center else TextAlign.Start,
            )
            Spacer(Modifier.height(14.dp))

            when (step) {
                0 -> {
                    Text(
                        text = "在任何 App 點一下說話，SayIt 就把文字打進去。",
                        color = c.secondary,
                        fontSize = 17.sp,
                        lineHeight = 26.sp,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = "錄音直送你的 Groq 帳號，\nSayIt 沒有伺服器。",
                        color = c.secondary,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                }

                1 -> {
                    Text(
                        text = "在「螢幕鍵盤」打開 SayIt，再回到這裡。",
                        color = c.secondary,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                    )
                    Spacer(Modifier.height(14.dp))
                    AppPanel {
                        AppRow(
                            title = "SayIt 語音鍵盤",
                            subtitle = if (state.keyboardEnabled) "已啟用" else "尚未啟用",
                            icon = if (state.keyboardEnabled) Icons.Default.CheckCircle else Icons.Default.Keyboard,
                            warning = !state.keyboardEnabled,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    if (state.keyboardEnabled) {
                        TextButton(
                            onClick = { ImeEnvironmentHelper.showInputMethodPicker(context) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (state.keyboardSelected) "目前已是 SayIt 鍵盤 ✓" else "切換為 SayIt 鍵盤")
                        }
                    }
                }

                2 -> {
                    Text(
                        text = "點一下開始錄音，再點一下停止。",
                        color = c.secondary,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                    )
                    Spacer(Modifier.height(28.dp))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(132.dp)
                            .align(Alignment.CenterHorizontally)
                            .clip(CircleShape)
                            .background(if (state.hasMicPermission) c.goodBackground else c.card),
                    ) {
                        Icon(
                            imageVector = if (state.hasMicPermission) Icons.Default.CheckCircle else Icons.Default.Mic,
                            contentDescription = null,
                            tint = if (state.hasMicPermission) c.good else c.ink,
                            modifier = Modifier.size(56.dp),
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    Text(
                        text = if (state.hasMicPermission) "已允許使用麥克風" else "語音輸入需要麥克風",
                        color = if (state.hasMicPermission) c.good else c.secondary,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                }

                3 -> {
                    Text(
                        text = "錄音直接送到你的 Groq 帳號轉文字。",
                        color = c.secondary,
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                    )
                    Spacer(Modifier.height(16.dp))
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
                    if (state.keyStatuses[EnhancementProvider.GROQ] == "已設定") {
                        Text("已儲存 Groq 金鑰。", color = c.good, fontSize = 14.sp)
                    }
                    TextButton(
                        enabled = !savingKey,
                        onClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            val clip = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            if (clip.isNotBlank()) setManualKey(clip.trim())
                        },
                    ) { Text("從剪貼簿貼上") }
                    Spacer(Modifier.height(12.dp))
                    AppPanel {
                        Column(Modifier.padding(16.dp)) {
                            Text("還沒有金鑰？", color = c.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "用 Google 登入 Groq，按 Create API Key，複製 gsk_ 開頭的金鑰。",
                                color = c.secondary, fontSize = 14.sp, lineHeight = 21.sp,
                            )
                            Spacer(Modifier.height(12.dp))
                            GroqLinks()
                        }
                    }
                    TextButton(enabled = !savingKey, onClick = { manual = false }) {
                        Text("返回從電腦同步")
                    }
                }

                4 -> {
                    Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        listOf("點輸入框", "切到 SayIt", "點中間麥克風說話").forEach { instruction ->
                            Box(
                                modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 52.dp)
                                    .background(c.card, RoundedCornerShape(10.dp)).padding(8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    instruction, color = c.ink, fontSize = 13.5.sp, lineHeight = 18.sp,
                                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        shape = AppFieldShape,
                        colors = appFieldColors(),
                        value = testText,
                        onValueChange = { testText = it },
                        placeholder = { Text("在這裡點一下並用語音說一句話…") },
                        minLines = 5,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp),
                    )
                    TextButton(
                        onClick = { ImeEnvironmentHelper.showInputMethodPicker(context) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("開啟鍵盤切換器（選 SayIt）") }
                    if (trialSucceeded) {
                        Spacer(Modifier.height(10.dp))
                        Text("✓ 成功收到 SayIt 語音文字！", color = c.good, fontWeight = FontWeight.SemiBold)
                    }
                    if (othersNote.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(othersNote, color = c.secondary, fontSize = 13.sp, lineHeight = 19.sp)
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

@Composable
internal fun OnboardingSteps(step: Int) {
    val c = LocalSayItColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.heightIn(min = 44.dp),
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
    TextButton(
        onClick = { openUrl(context, SayItUrls.GROQ_KEYS) },
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, c.line),
        colors = ButtonDefaults.textButtonColors(containerColor = c.secondaryBackground),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            "到 Groq 申請 ↗",
            modifier = Modifier.fillMaxWidth(),
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    TextButton(
        onClick = { openUrl(context, SayItUrls.GROQ_TUTORIAL) },
        modifier = Modifier.fillMaxWidth(),
    ) { Text("看圖文教學", color = c.secondary) }
}

fun openUrl(context: Context, url: String) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    runCatching { context.startActivity(intent) }
}
