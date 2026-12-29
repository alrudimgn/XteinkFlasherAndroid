package com.xteink.flasher

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.xteink.flasher.ui.screens.*
import com.xteink.flasher.ui.theme.XteinkFlasherTheme
import com.xteink.flasher.ui.viewmodel.ConnectionViewModel
import com.xteink.flasher.ui.viewmodel.FlashViewModel

private const val PREFS_NAME = "xteink_flasher_prefs"
private const val KEY_DARK_THEME = "dark_theme"

class MainActivity : ComponentActivity() {

    private val connectionViewModel: ConnectionViewModel by viewModels()
    private val flashViewModel: FlashViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        setContent {
            var isDarkTheme by remember {
                mutableStateOf(prefs.getBoolean(KEY_DARK_THEME, true))
            }

            val toggleTheme: () -> Unit = {
                isDarkTheme = !isDarkTheme
                prefs.edit().putBoolean(KEY_DARK_THEME, isDarkTheme).apply()
            }

            XteinkFlasherTheme(darkTheme = isDarkTheme) {
                val navController = rememberNavController()
                val connState by connectionViewModel.state.collectAsState()
                val flashState by flashViewModel.uiState.collectAsState()

                // When device is connected, pass CdcDevice to flash viewmodel
                LaunchedEffect(connState.cdcDevice, connState.baudRate, connState.profile) {
                    connState.cdcDevice?.let { device ->
                        connState.profile?.let { flashViewModel.setCdcDevice(device, connState.baudRate, it) }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = "connection"
                ) {
                    composable("connection") {
                        ConnectionScreen(
                            state = connState,
                            viewModel = connectionViewModel,
                            isDarkTheme = isDarkTheme,
                            onToggleTheme = toggleTheme,
                            onConnected = { navController.navigate("home") }
                        )
                    }

                    composable("home") {
                        HomeScreen(
                            chipInfo = connState.profile?.let { "${it.title} (selected; chip verified before operation)" },
                            isDarkTheme = isDarkTheme,
                            onToggleTheme = toggleTheme,
                            onNavigate = { route -> navController.navigate(route) },
                            onDisconnect = {
                                connectionViewModel.disconnect()
                                navController.popBackStack("connection", inclusive = false)
                            }
                        )
                    }

                    composable("flash") {
                        FlashScreen(
                            state = flashState,
                            viewModel = flashViewModel,
                            isFullMode = false,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable("full_flash") {
                        FlashScreen(
                            state = flashState,
                            viewModel = flashViewModel,
                            isFullMode = true,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable("slot_switch") {
                        SlotSwitchScreen(
                            state = flashState,
                            viewModel = flashViewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable("ota_status") {
                        OtaStatusScreen(
                            state = flashState,
                            viewModel = flashViewModel,
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable("backup") {
                        BackupScreen(
                            state = flashState,
                            viewModel = flashViewModel,
                            mode = "backup",
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable("restore") {
                        BackupScreen(
                            state = flashState,
                            viewModel = flashViewModel,
                            mode = "restore",
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }
}
