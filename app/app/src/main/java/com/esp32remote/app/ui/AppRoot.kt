package com.esp32remote.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.esp32remote.app.data.AppContainer
import com.esp32remote.app.ui.auth.AuthScreen
import com.esp32remote.app.ui.device.DeviceScreen
import com.esp32remote.app.ui.home.HomeScreen
import com.esp32remote.app.ui.provision.ProvisionScreen
import com.esp32remote.app.ui.provision.QrScanScreen

/** Route of every screen, plus the key the QR scanner uses to hand its result back. */
object Routes {
    const val AUTH = "auth"
    const val HOME = "home"
    const val PROVISION = "provision"
    const val QR_SCAN = "qr_scan"
    const val QR_RESULT = "qr_result"

    const val DEVICE = "device/{nodeId}"
    fun device(nodeId: String): String = "device/$nodeId"
}

/** Navigation graph of the app. The sign in screen is shown whenever there is no session. */
@Composable
fun AppRoot(container: AppContainer) {
    val navController = rememberNavController()
    val session by container.session.session.collectAsStateWithLifecycle()
    val signedIn = session != null

    // Fixed once at start-up. Changing the start destination later would make the navigation
    // graph rebuild itself, which recreates the visible screen and its view model.
    val startDestination = remember { if (signedIn) Routes.HOME else Routes.AUTH }

    NavHost(
        navController = navController,
        startDestination = startDestination,
    ) {
        composable(Routes.AUTH) {
            AuthScreen(
                api = container.api,
                onSignedIn = {
                    navController.navigate(Routes.HOME) {
                        popUpTo(Routes.AUTH) { inclusive = true }
                    }
                },
            )
        }
        composable(Routes.HOME) {
            HomeScreen(
                api = container.api,
                pending = container.pending,
                onOpenDevice = { nodeId -> navController.navigate(Routes.device(nodeId)) },
                onAddDevice = { navController.navigate(Routes.PROVISION) },
            )
        }
        composable(
            Routes.DEVICE,
            arguments = listOf(navArgument("nodeId") { type = NavType.StringType }),
        ) { entry ->
            DeviceScreen(
                api = container.api,
                nodeId = entry.arguments?.getString("nodeId").orEmpty(),
                pending = container.pending,
                onBack = { navController.popBackStack() },
            )
        }
        composable(Routes.PROVISION) { entry ->
            // The QR scanner hands its text back through the saved state of this entry.
            val qrText by entry.savedStateHandle
                .getStateFlow(Routes.QR_RESULT, null)
                .collectAsStateWithLifecycle()
            ProvisionScreen(
                ble = container.provisioner,
                onboarding = container.onboarding,
                api = container.api,
                userId = session?.userId.orEmpty(),
                qrText = qrText,
                onQrHandled = { entry.savedStateHandle[Routes.QR_RESULT] = null },
                onScanQr = { navController.navigate(Routes.QR_SCAN) },
                onDone = { navController.popBackStack() },
            )
        }
        composable(Routes.QR_SCAN) {
            QrScanScreen(
                onResult = { text ->
                    navController.previousBackStackEntry?.savedStateHandle?.set(Routes.QR_RESULT, text)
                    navController.popBackStack()
                },
                onCancel = { navController.popBackStack() },
            )
        }
    }

    // The session ended (sign out, or rejected by the cloud): drop every screen and sign in again.
    LaunchedEffect(signedIn) {
        if (!signedIn && navController.currentDestination?.route != Routes.AUTH) {
            navController.navigate(Routes.AUTH) {
                popUpTo(0) { inclusive = true }
            }
        }
    }
}
