package tw.jackle.sayit

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import tw.jackle.sayit.ui.AboutSettingsScreen
import tw.jackle.sayit.ui.ReportScreen
import tw.jackle.sayit.ui.AppController
import tw.jackle.sayit.ui.FloatingMicScreen
import tw.jackle.sayit.ui.GeneralSettingsScreen
import tw.jackle.sayit.ui.HomeScreen
import tw.jackle.sayit.ui.KeyboardSettingsScreen
import tw.jackle.sayit.ui.OnboardingScreen
import tw.jackle.sayit.ui.PrivacySettingsScreen
import tw.jackle.sayit.ui.RecordDetailScreen
import tw.jackle.sayit.ui.SettingsOverviewScreen
import tw.jackle.sayit.ui.SyncSession
import tw.jackle.sayit.ui.TranscriptionSettingsScreen
import tw.jackle.sayit.ui.newSyncScan
import tw.jackle.sayit.ui.theme.SayItTheme

internal fun requestsSync(action: String?, flags: Int): Boolean =
    action == MainActivity.ACTION_SYNC && flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0

class MainActivity : ComponentActivity() {
    private lateinit var controller: AppController

    private var homeRequested by mutableStateOf(false)

    private var syncRequested by mutableStateOf(false)

    private var settingsRoute by mutableStateOf<String?>(null)

    private fun settingsDestination(action: String?) = when (action) {
        ACTION_GROQ_SETTINGS -> "settings/transcription?rejected=true"
        ACTION_FLOATING_MIC -> if (android.os.Build.VERSION.SDK_INT >= 33) "settings/floating" else null
        else -> null
    }

    companion object {
        const val ACTION_FLOATING_MIC = "tw.jackle.sayit.FLOATING_MIC"
        const val ACTION_HOME = "tw.jackle.sayit.HOME"
        const val ACTION_GROQ_SETTINGS = "tw.jackle.sayit.GROQ_SETTINGS"
        const val ACTION_SYNC = "tw.jackle.sayit.SYNC"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 只保留最新的導覽請求，尚未處理的舊請求不能把使用者再帶離首頁。
        homeRequested = intent.action == ACTION_HOME
        syncRequested = requestsSync(intent.action, intent.flags)
        settingsRoute = settingsDestination(intent.action)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        syncRequested = savedInstanceState == null && requestsSync(intent.action, intent.flags)
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            settingsRoute = settingsDestination(intent.action)
        }
        enableEdgeToEdge()
        val app = application as SayItApplication
        controller = app.controller

        setContent {
            val state by controller.state.collectAsState()
            val nav = rememberNavController()
            val session = viewModel { SyncSession(app.controller.sync, app::newSyncScan) }
            LaunchedEffect(homeRequested) {
                if (homeRequested) {
                    // 驗證寫入期間 close 不會執行回呼，畫面留在同步頁。
                    session.close { nav.popBackStack("home", inclusive = false) }
                    homeRequested = false
                }
            }

            LaunchedEffect(syncRequested) {
                if (syncRequested) {
                    if (state.onboardingCompleted) nav.navigate("settings") { launchSingleTop = true }
                    session.start()
                    syncRequested = false
                }
            }

            LaunchedEffect(settingsRoute) {
                settingsRoute?.let {
                    nav.navigate(it) { launchSingleTop = true }
                    settingsRoute = null
                }
            }

            SayItTheme(appearance = state.appearance) {
                NavHost(navController = nav, startDestination = "home") {
                    composable("home") {
                        if (!state.onboardingCompleted) {
                            OnboardingScreen(state = state, controller = controller, session = session,
                                onSetUpFloating = { nav.navigate("settings/floating") })
                        } else {
                            HomeScreen(
                                state = state,
                                controller = controller,
                                onOpenSettings = { nav.navigate("settings") },
                                onSync = { syncRequested = true },
                                onOpenKeyboardSettings = { trial -> nav.navigate("settings/keyboard?trial=$trial") },
                                onOpenTranscriptionSettings = { nav.navigate("settings/transcription") },
                                onOpenPrivacySettings = { nav.navigate("settings/privacy") },
                                onOpenRecord = { id -> nav.navigate("record/$id") },
                                onOpenFloating = { nav.navigate("settings/floating") },
                            )
                        }
                    }
                    composable(
                        route = "record/{id}",
                        arguments = listOf(navArgument("id") { type = NavType.StringType }),
                    ) { entry ->
                        val id = entry.arguments?.getString("id").orEmpty()
                        val record by produceState(state.records.firstOrNull { it.id == id }, id, state.records, state.reprocessing) {
                            value = controller.findRecord(id)
                        }
                        record?.let { record ->
                            RecordDetailScreen(
                                record = record,
                                state = state,
                                controller = controller,
                                onBack = { nav.popBackStack() },
                                onDelete = {
                                    controller.deleteRecord(record.id)
                                    nav.popBackStack()
                                },
                            )
                        }
                    }
                    composable("settings") {
                        SettingsOverviewScreen(
                            session = session,
                            controller = controller,
                            state = state,
                            onBack = { nav.popBackStack() },
                            onOpenTranscription = { nav.navigate("settings/transcription") },
                            onOpenKeyboard = { nav.navigate("settings/keyboard") },
                            onOpenPrivacy = { nav.navigate("settings/privacy") },
                            onOpenGeneral = { nav.navigate("settings/general") },
                            onOpenAbout = { nav.navigate("settings/about") },
                        )
                    }
                    composable(
                        route = "settings/transcription?rejected={rejected}",
                        arguments = listOf(navArgument("rejected") {
                            type = NavType.BoolType
                            defaultValue = false
                        }),
                    ) { entry ->
                        TranscriptionSettingsScreen(
                            groqRejected = entry.arguments!!.getBoolean("rejected"),
                            state = state,
                            controller = controller,
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable(
                        route = "settings/keyboard?trial={trial}",
                        arguments = listOf(navArgument("trial") {
                            type = NavType.BoolType
                            defaultValue = false
                        }),
                    ) { entry ->
                        KeyboardSettingsScreen(
                            onOpenFloating = { nav.navigate("settings/floating") },
                            focusTrial = entry.arguments!!.getBoolean("trial"),
                            state = state,
                            controller = controller,
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable("settings/floating") {
                        FloatingMicScreen(state, controller,
                            onOpenKey = { nav.navigate("settings/transcription") },
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable("settings/privacy") {
                        PrivacySettingsScreen(
                            state = state,
                            controller = controller,
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable("settings/general") {
                        GeneralSettingsScreen(
                            state = state,
                            controller = controller,
                            onBack = { nav.popBackStack() },
                        )
                    }
                    composable("settings/about") {
                        AboutSettingsScreen(onReport = { nav.navigate("settings/report") }, onBack = { nav.popBackStack() })
                    }
                    composable("settings/report") {
                        ReportScreen(state = state, onBack = { nav.popBackStack() })
                    }
                }

                state.message?.let { msg ->
                    AlertDialog(
                        onDismissRequest = { controller.clearMessage() },
                        title = { Text("SayIt") },
                        text = { Text(msg) },
                        confirmButton = {
                            TextButton(onClick = { controller.clearMessage() }) { Text("好") }
                        },
                    )
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 沒開就自己回來了，之後再開服務不用跳回說明頁
        (application as SayItApplication).floating.returnAfterEnabling = false
        if (::controller.isInitialized) {
            controller.refresh()
        }
    }
}
