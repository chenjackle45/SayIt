package tw.jackle.sayit.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewModelScope
import tw.jackle.sayit.core.api.INVALID_KEY_MESSAGE
import tw.jackle.sayit.core.api.KeyValidationResult
import tw.jackle.sayit.core.sync.SaveState
import tw.jackle.sayit.core.sync.SyncResult
import tw.jackle.sayit.core.sync.SyncRunState
import tw.jackle.sayit.core.sync.SyncStep
import tw.jackle.sayit.core.text.EnhancementProvider
import tw.jackle.sayit.ui.theme.AppPanel
import tw.jackle.sayit.ui.theme.AppPrimaryButton
import tw.jackle.sayit.ui.theme.AppTitle
import tw.jackle.sayit.ui.theme.LocalSayItColors

internal fun SyncScan.withReceipt(message: String, separator: String): String =
    if (receipt.isEmpty()) message else receipt + separator + message

internal fun SyncResult.otherServicesNote(): String {
    val others = keyStates.filter { (provider, status) ->
        provider != EnhancementProvider.GROQ && status == SaveState.Saved
    }
    return if (others.isEmpty()) "" else "另外帶入：" + others.keys.joinToString("、") { it.displayName }
}

internal fun SyncResult.completionMessage(fromSettings: Boolean): String {
    fun SaveState.label() = when (this) {
        SaveState.Saved -> "已保存"
        SaveState.Uncertain -> "結果不確定"
        SaveState.NotRun -> "沒執行"
    }
    val summary = when {
        failedStep == SyncStep.KeyFormat -> INVALID_KEY_MESSAGE
        groq is KeyValidationResult.Failed ->
            "${groq.reason}\n這次沒有儲存任何資料。" +
                if (groq.isConnectionBlocked) "換好網路後，再重新掃碼。" else "請在電腦確認金鑰後，再重新掃碼。"
        failedStep != null ->
            "同步沒有完成：金鑰${keys.label()}；設定${settings.label()}；詞庫${vocabulary.label()}。請重新掃碼同步一次。"
        isLegacy -> "已匯入 $keyCount 把金鑰。舊版碼只帶入金鑰，設定與詞庫沒有變更。"
        fromSettings -> "已更新：設定 $settingsCount 項、詞庫 $vocabularyCount 筆"
        else -> "已同步：金鑰 $keyCount 把、設定 $settingsCount 項、詞庫 $vocabularyCount 筆"
    }
    return buildString {
        append(summary)
        if (incompatible.isNotEmpty()) append("\n${incompatible.joinToString("、")}不相容，保留手機原本的設定")
        if (keyStates[EnhancementProvider.GROQ] == SaveState.Saved) {
            when (groq) {
                is KeyValidationResult.SavedUnverified -> append("\nGroq 暫時無法驗證（429）。金鑰已儲存但未驗證。")
                KeyValidationResult.Verified -> append("\nGroq 金鑰已通過驗證。")
                else -> Unit
            }
        }
    }
}

@Composable
private fun SyncLayout(
    actions: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = LocalSayItColors.current
    Column(
        Modifier.fillMaxSize().background(c.background).systemBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
                content = content,
            )
        }
        Spacer(Modifier.height(12.dp))
        actions()
    }
}

@Composable
private fun SyncPanel(
    title: String,
    description: String,
    onBack: (() -> Unit)? = null,
    actions: @Composable () -> Unit,
    illustration: @Composable () -> Unit = {},
) {
    val c = LocalSayItColors.current
    SyncLayout(actions) {
        if (onBack != null) {
            SettingsBack("返回", onBack)
        }
        AppTitle(title, 29f)
        Spacer(Modifier.height(12.dp))
        Text(description, color = c.secondary, fontSize = 15.sp, lineHeight = 25.sp)
        Spacer(Modifier.weight(1f))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            illustration()
        }
        Spacer(Modifier.weight(1f))
    }
}

internal fun syncReminderText(pending: Set<EnhancementProvider>?): String? {
    if (pending != null && pending.isEmpty()) return null
    val names = pending?.joinToString("、") { it.displayName } ?: "無法讀取未完成的服務清單"
    return "上次同步沒有完成，請重新掃碼\n$names"
}

@Composable
internal fun SyncReminder(controller: AppController, onRescan: () -> Unit) {
    val pending by controller.pendingServices.collectAsState()
    val message = syncReminderText(pending) ?: return
    val c = LocalSayItColors.current
    var expanded by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().padding(bottom = 12.dp)
            .background(c.warningBackground, RoundedCornerShape(16.dp)).padding(horizontal = 14.dp),
    ) {
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Rounded.ErrorOutline, null, tint = c.warning)
            Text(message, color = c.warning, fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onRescan) { Text("重新掃碼", color = c.warning, fontWeight = FontWeight.Bold) }
            Box {
                TextButton(onClick = { expanded = true }) { Text("保留手機上的金鑰") }
                DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                    (pending ?: EnhancementProvider.entries).forEach { provider ->
                        DropdownMenuItem(text = { Text(provider.displayName) }, onClick = {
                            expanded = false
                            controller.keepPhoneKey(provider)
                        })
                    }
                }
            }
        }
    }
}

@Composable
internal fun SyncIntro(controller: AppController, onStart: () -> Unit, onManual: () -> Unit) {
    val c = LocalSayItColors.current
    SyncLayout(actions = {
        AppPrimaryButton("從電腦同步（推薦）", onClick = onStart)
        TextButton(onClick = onManual) { Text("手動輸入金鑰", color = c.secondary) }
    }) {
        SyncReminder(controller, onStart)
        OnboardingSteps(3)
        AppTitle("從電腦帶入設定", 29f)
        Spacer(Modifier.height(12.dp))
        Text("掃碼帶入金鑰、設定與詞庫。", color = c.secondary, fontSize = 16.sp)
        Spacer(Modifier.height(12.dp))
        Text("先在電腦按「顯示同步碼」", color = c.ink, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.weight(1f))
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            SyncDrawing(lesson = false, reduced = syncMotionReduced())
        }
        Spacer(Modifier.weight(1f))
    }
}

@Composable
internal fun SyncScreen(
    controller: AppController,
    session: SyncSession,
    onManual: () -> Unit,
    onComplete: (SyncResult) -> Unit,
) {
    val c = LocalSayItColors.current
    val context = LocalContext.current
    val scan = checkNotNull(session.scan)
    val onBack = { session.close() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        scan.permissionResult(allowed, (context as Activity).shouldShowRequestPermissionRationale(Manifest.permission.CAMERA))
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val allowed = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        scan.permissionResult(allowed, shouldShowRationale = false)
    }
    val runState by controller.sync.runState.collectAsState()
    BackHandler(onBack = onBack)

    fun receive(text: String) {
        session.receive(scan, text)
    }

    when (scan.pageFor(runState)) {
        ScanPage.NoPlayServices -> SyncPanel("無法掃碼", scan.hint, onBack, actions = {
            AppPrimaryButton("手動貼上金鑰", onClick = onManual)
        })
        ScanPage.UpdatePlayServices -> SyncPanel("Google Play 服務", scan.hint, onBack, actions = {
            AppPrimaryButton("重新檢查", onClick = session::start)
            TextButton(onClick = onManual) { Text("手動貼上金鑰") }
        })
        ScanPage.Tutorial -> {
            val reduced = syncMotionReduced()
            var replay by remember { mutableIntStateOf(0) }
            SyncPanel("用手機對準同步碼", "允許使用相機後，對準電腦上的碼，保持不動。", onBack, actions = {
                AppPrimaryButton("開始掃碼") {
                    controller.markSyncTutorialSeen()
                    scan.page = scan.startPage
                }
                if (!reduced) {
                    TextButton(onClick = { replay++ }) { Text("重播教學", color = c.secondary) }
                }
            }) { key(replay) { SyncDrawing(lesson = true, reduced = reduced) } }
        }
        ScanPage.Permission -> SyncPanel("允許使用相機", "相機只用來掃碼，掃完就關閉，不保存照片。", onBack, actions = {
            AppPrimaryButton("允許使用相機") { permission.launch(Manifest.permission.CAMERA) }
            TextButton(onClick = { scan.page = ScanPage.Denied }) { Text("不允許", color = c.secondary) }
        }) {
            Icon(Icons.Rounded.CameraAlt, null, Modifier.size(112.dp).background(c.card, CircleShape).padding(25.dp), tint = c.ink)
        }
        ScanPage.Denied -> SyncPanel("沒有相機權限，無法掃碼", "你可以重新允許相機，或只貼上 Groq 金鑰。", onBack, actions = {
            AppPrimaryButton("重新允許") { permission.launch(Manifest.permission.CAMERA) }
            TextButton(onClick = onManual) { Text("手動貼上金鑰", color = c.secondary) }
        })
        ScanPage.PermanentlyDenied -> SyncPanel("沒有相機權限，無法掃碼", "請到系統設定允許相機，或手動貼上金鑰。", onBack, actions = {
            AppPrimaryButton("前往系統設定") {
                settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            }
            TextButton(onClick = onManual) { Text("手動貼上金鑰", color = c.secondary) }
        })
        ScanPage.Scanning -> Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (scan.enteringPin) {
                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { scan.resumePin(session.viewModelScope) }
                var pin by remember(scan.round) { mutableStateOf("") }
                val focus = remember { FocusRequester() }
                AlertDialog(
                    onDismissRequest = onBack,
                    title = { Text(scan.hint) },
                    text = {
                        OutlinedTextField(
                            value = pin,
                            onValueChange = { value -> pin = value.filter { it in '0'..'9' }.take(4) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.focusRequester(focus),
                        )
                        LaunchedEffect(Unit) { focus.requestFocus() }
                    },
                    confirmButton = {
                        TextButton(enabled = pin.length == 4, onClick = {
                            scan.submitPin(pin, session.viewModelScope, controller.sync::importBundle)
                            pin = ""
                        }) { Text("確認") }
                    },
                    dismissButton = { TextButton(onClick = onBack) { Text("取消") } },
                )
            }
            var status by remember { mutableStateOf("") }
            val frames = controller.testScanFrames
            if (frames == null) SyncCamera(::receive) { status = it }
            else LaunchedEffect(Unit) { frames.forEach(::receive) }
            BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)).systemBarsPadding()) {
                val finderSize = minOf(226.dp, maxHeight * 0.4f, maxWidth - 44.dp)
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
                        .padding(horizontal = 22.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "掃描同步碼", color = Color.White, fontSize = 25.sp, lineHeight = 34.sp,
                        fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        "請保持對準電腦上的碼",
                        color = Color.White, fontSize = 15.sp, lineHeight = 22.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    Canvas(Modifier.size(finderSize)) {
                        val stroke = 4.dp.toPx()
                        val radius = 16.dp.toPx()
                        repeat(4) {
                            rotate(90f * it) {
                                drawArc(Color.White, 180f, 90f, false, Offset.Zero, Size(radius * 2, radius * 2), style = Stroke(stroke))
                                drawLine(Color.White, Offset(radius, 0f), Offset(40.dp.toPx(), 0f), stroke)
                                drawLine(Color.White, Offset(0f, radius), Offset(0f, 40.dp.toPx()), stroke)
                            }
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        scan.progressText?.let { progress ->
                            CircularProgressIndicator(
                                progress = { scan.received.toFloat() / scan.total },
                                modifier = Modifier.size(36.dp), color = Color.White, trackColor = Color.White.copy(alpha = 0.25f),
                            )
                            Text(progress, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                        }
                    }
                    if (scan.legacyLan) Text("此電腦版本未使用確認碼", color = Color.White)
                    if (scan.canRetryLan) {
                        Text("連不上電腦", color = Color.White, fontSize = 18.sp)
                        Text(
                            "請手機與電腦連同一個 Wi-Fi，電腦同步頁可換網路。",
                            color = Color.White, textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 8.dp),
                        )
                        AppPrimaryButton("重試連線") { scan.retryLan(session.viewModelScope, controller.sync::importBundle) }
                    } else {
                        Text(status.ifEmpty { scan.hint }, color = Color.White, textAlign = TextAlign.Center)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        TextButton(onClick = onBack) { Text("取消", color = Color.White) }
                        TextButton(onClick = onManual) { Text("手動貼上金鑰", color = Color.White) }
                    }
                }
            }
        }
        ScanPage.Verifying -> SyncPanel(MOVE_PHONE, "${scan.receipt}，正在驗證 Groq 金鑰。", actions = {}) {
            Icon(Icons.Rounded.Key, null, tint = c.secondary)
            CircularProgressIndicator()
        }
        ScanPage.Failed -> SyncPanel("同步包讀取失敗", scan.hint, onBack, actions = {
            AppPrimaryButton("重新掃碼", onClick = session::start)
            TextButton(onClick = onManual) { Text("手動貼上金鑰", color = c.secondary) }
        })
        ScanPage.Writing -> SyncPanel("正在寫入", scan.withReceipt("$MOVE_PHONE。", "，"), actions = {})
        ScanPage.Result -> {
            val outcome = (runState as SyncRunState.Done).result
            val fromSettings = controller.state.value.onboardingCompleted
            val success = outcome.failedStep == null
            val rejected = outcome.groq is KeyValidationResult.Failed
            SyncLayout(
                actions = {
                    if (success) {
                        AppPrimaryButton(if (fromSettings) "回到設定" else "繼續首次設定") { onComplete(outcome) }
                    } else {
                        AppPrimaryButton("重新掃碼", onClick = session::start)
                    }
                    if (rejected || (success && outcome.groq is KeyValidationResult.SavedUnverified)) {
                        TextButton(onClick = onManual) { Text("手動貼上金鑰", color = c.secondary) }
                    }
                },
            ) {
                if (success) {
                    Icon(
                        Icons.Rounded.Check, null,
                        Modifier.align(Alignment.CenterHorizontally).padding(top = 36.dp, bottom = 24.dp)
                            .size(108.dp).background(c.goodBackground, CircleShape).padding(26.dp),
                        tint = c.good,
                    )
                } else {
                    SettingsBack("返回", onBack)
                }
                AppTitle(
                    when {
                        success -> SYNC_SUCCESS
                        rejected && !outcome.groq.isConnectionBlocked -> "Groq 金鑰驗證失敗"
                        else -> "同步沒有完成"
                    },
                    29f,
                )
                Spacer(Modifier.height(16.dp))
                AppPanel {
                    Text(
                        scan.withReceipt(outcome.completionMessage(fromSettings), "\n") +
                            (if (!success && scan.requiresPin) "\n請在電腦按「顯示同步碼」。" else "") +
                            (if (scan.legacyLan) "\n此電腦版本未使用確認碼" else ""),
                        color = c.ink, fontSize = 15.sp, lineHeight = 25.sp, modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }
}
