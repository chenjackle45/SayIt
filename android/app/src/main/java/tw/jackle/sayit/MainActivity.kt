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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import tw.jackle.sayit.ui.AboutSettingsScreen
import tw.jackle.sayit.ui.AppController
import tw.jackle.sayit.ui.GeneralSettingsScreen
import tw.jackle.sayit.ui.HomeScreen
import tw.jackle.sayit.ui.KeyboardSettingsScreen
import tw.jackle.sayit.ui.OnboardingScreen
import tw.jackle.sayit.ui.PrivacySettingsScreen
import tw.jackle.sayit.ui.RecordDetailScreen
import tw.jackle.sayit.ui.SettingsOverviewScreen
import tw.jackle.sayit.ui.TranscriptionSettingsScreen
import tw.jackle.sayit.ui.theme.SayItTheme

class MainActivity : ComponentActivity() {
    private lateinit var controller: AppController

    private var syncRequested by mutableStateOf(false)
    private var syncGeneration by mutableIntStateOf(0)

    companion object {
        const val ACTION_SYNC = "tw.jackle.sayit.SYNC"
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_SYNC) syncRequested = true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        syncRequested = savedInstanceState == null && intent.action == ACTION_SYNC
        enableEdgeToEdge()
        controller = (application as SayItApplication).controller

        setContent {
            val state by controller.state.collectAsState()
            val nav = rememberNavController()
            val syncing = rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(syncRequested) {
                if (syncRequested) {
                    if (state.onboardingCompleted) nav.navigate("settings") { launchSingleTop = true }
                    syncGeneration++
                    controller.sync.clearResult()
                    syncing.value = true
                    syncRequested = false
                }
            }

            SayItTheme(appearance = state.appearance) {
                if (!state.onboardingCompleted) {
                    OnboardingScreen(
                        state = state,
                        controller = controller,
                        syncingState = syncing,
                        syncGeneration = syncGeneration,
                    )
                } else {
                    NavHost(navController = nav, startDestination = "home") {
                        composable("home") {
                            HomeScreen(
                                state = state,
                                controller = controller,
                                onOpenSettings = { nav.navigate("settings") },
                                onSync = { syncRequested = true },
                                onOpenKeyboardSettings = { nav.navigate("settings/keyboard") },
                                onOpenTranscriptionSettings = { nav.navigate("settings/transcription") },
                                onOpenPrivacySettings = { nav.navigate("settings/privacy") },
                                onOpenRecord = { id -> nav.navigate("record/$id") },
                            )
                        }
                        composable(
                            route = "record/{id}",
                            arguments = listOf(navArgument("id") { type = NavType.StringType }),
                        ) { entry ->
                            val id = entry.arguments?.getString("id")
                            val record = state.records.firstOrNull { it.id == id }
                            if (record != null) {
                                RecordDetailScreen(
                                    record = record,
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
                                syncingState = syncing,
                                syncGeneration = syncGeneration,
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
                        composable("settings/transcription") {
                            TranscriptionSettingsScreen(
                                state = state,
                                controller = controller,
                                onBack = { nav.popBackStack() },
                            )
                        }
                        composable("settings/keyboard") {
                            KeyboardSettingsScreen(
                                state = state,
                                controller = controller,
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
                            AboutSettingsScreen(onBack = { nav.popBackStack() })
                        }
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
        if (::controller.isInitialized) {
            controller.refresh()
        }
    }
}
