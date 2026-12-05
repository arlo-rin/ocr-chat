package app.sidereply

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import app.sidereply.ai.AiClient
import app.sidereply.ai.AiConfig
import app.sidereply.ai.AiErrorMessages
import app.sidereply.data.AppPreferences
import app.sidereply.root.RootManager
import app.sidereply.service.FloatingAssistantService
import app.sidereply.ui.main.MainTab
import app.sidereply.ui.main.MainUiState
import app.sidereply.ui.main.SideReplyApp
import app.sidereply.ui.theme.SideReplyTheme
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    private lateinit var prefs: AppPreferences
    private val worker = Executors.newSingleThreadExecutor()
    private val snackbarHostState = SnackbarHostState()
    private var uiState by mutableStateOf(MainUiState())
    private var overlayStartInFlight = false
    private var settingsSession = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val openUi = intent?.getBooleanExtra(EXTRA_OPEN_UI, false) == true
        if (!openUi && hasNotificationPermission()) {
            launchHiddenServiceAndFinish()
            return
        }
        settingsSession = true
        prefs = AppPreferences(this)
        loadInitialState()
        maybeAutoStartOverlay()

        setContent {
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (uiState.themeMode) {
                AppPreferences.ThemeMode.SYSTEM -> systemDark
                AppPreferences.ThemeMode.LIGHT -> false
                AppPreferences.ThemeMode.DARK -> true
            }

            LaunchedEffect(darkTheme) {
                val barStyle = if (darkTheme) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
            }

            val host = remember { snackbarHostState }
            SideReplyTheme(
                themeMode = uiState.themeMode,
                dynamicColor = uiState.dynamicColor,
            ) {
                SideReplyApp(
                    state = uiState,
                    snackbarHostState = host,
                    onSelectTab = { tab ->
                        if (uiState.selectedTab == MainTab.MODEL && tab != MainTab.MODEL) {
                            persistTypedApiKey()
                        }
                        uiState = uiState.copy(selectedTab = tab)
                    },
                    onToggleService = {
                        if (FloatingAssistantService.isRunning) {
                            stopRootOverlay()
                        } else {
                            stoppedUntilNextOpen = false
                            autoStartSuppressed = false
                            startRootOverlay(announceSuccess = true)
                        }
                    },
                    onCopySampleReply = { text ->
                        val clipboard = getSystemService(ClipboardManager::class.java)
                        clipboard.setPrimaryClip(ClipData.newPlainText("侧答示例回复", text))
                        showSnackbar(getString(R.string.home_preview_copied))
                    },
                    onModelChange = { value ->
                        uiState = uiState.copy(model = value, modelError = null)
                    },
                    onApiKeyChange = { value ->
                        uiState = uiState.copy(apiKeyInput = value)
                    },
                    onToggleKeyVisibility = { toggleKeyVisibility() },
                    onRequestClearKey = {
                        uiState = uiState.copy(showClearKeyDialog = true)
                    },
                    onConfirmClearKey = { clearSavedKey() },
                    onDismissClearKey = {
                        uiState = uiState.copy(showClearKeyDialog = false)
                    },
                    onSaveSettings = { saveSettings() },
                    onTestConnection = { testConnection() },
                    onThemeModeChange = { mode ->
                        prefs.themeMode = mode
                        uiState = uiState.copy(themeMode = mode)
                        notifyServiceThemeChanged()
                    },
                    onDynamicColorChange = { enabled ->
                        prefs.dynamicColor = enabled
                        uiState = uiState.copy(dynamicColor = enabled)
                        notifyServiceThemeChanged()
                    },
                    onOpenRootCommands = {
                        uiState = uiState.copy(showRootCommandsSheet = true)
                    },
                    onDismissRootCommands = {
                        uiState = uiState.copy(showRootCommandsSheet = false)
                    },
                    onDismissRootError = {
                        uiState = uiState.copy(rootErrorMessage = null)
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!settingsSession) return
        isForeground = true
        refreshRootServiceStatus()
        refreshSavedKeyState()
        maybeAutoStartOverlay()
        notifyAssistantVisibility(visible = true)
    }

    override fun onPause() {
        if (!settingsSession) {
            super.onPause()
            return
        }
        isForeground = false
        persistTypedApiKey()
        notifyAssistantVisibility(visible = false)
        if (uiState.keyVisible) {
            uiState = uiState.copy(keyVisible = false)
        }
        super.onPause()
    }

    override fun onStop() {
        if (settingsSession && !uiState.rootStarting && !isChangingConfigurations) {
            stoppedUntilNextOpen = false
            autoStartSuppressed = false
        }
        super.onStop()
    }

    override fun onDestroy() {
        isForeground = false
        if (settingsSession) worker.shutdownNow()
        super.onDestroy()
    }

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    /** Icon taps keep the assistant in the background. Settings open from the notification. */
    private fun launchHiddenServiceAndFinish() {
        val appContext = applicationContext
        thread(name = "sidereply-start") {
            runCatching {
                if (!RootManager.isReady(appContext)) {
                    RootManager.grantPermissionsViaRoot(appContext)
                }
                if (RootManager.canDrawOverlays(appContext)) {
                    appContext.startForegroundService(
                        Intent(appContext, FloatingAssistantService::class.java),
                    )
                }
            }
        }
        Toast.makeText(this, getString(R.string.toast_open_from_notification), Toast.LENGTH_LONG).show()
        finish()
    }

    private fun notifyAssistantVisibility(visible: Boolean) {
        val action = if (visible) {
            FloatingAssistantService.ACTION_UI_VISIBLE
        } else {
            FloatingAssistantService.ACTION_UI_HIDDEN
        }
        runCatching {
            startService(
                Intent(this, FloatingAssistantService::class.java).setAction(action),
            )
        }
    }

    private fun loadInitialState() {
        prefs.migrateToDeepSeek()
        val storedKey = readSavedKey()
        val hasKey = storedKey.isNotBlank()
        uiState = MainUiState(
            selectedTab = MainTab.HOME,
            serviceRunning = FloatingAssistantService.isRunning,
            overlayGranted = RootManager.canDrawOverlays(this),
            usageGranted = RootManager.hasUsageAccess(this),
            endpoint = prefs.endpoint,
            model = prefs.model,
            apiKeyInput = "",
            keyVisible = false,
            hasSavedKey = hasKey,
            savedKeyTail = if (hasKey) keyTail(storedKey) else "",
            wechatOnly = !prefs.showInAllApps,
            dualAppSupport = prefs.dualAppSupport,
            themeMode = prefs.themeMode,
            dynamicColor = prefs.dynamicColor,
        )
    }

    private fun refreshRootServiceStatus() {
        uiState = uiState.copy(
            serviceRunning = FloatingAssistantService.isRunning,
            overlayGranted = RootManager.canDrawOverlays(this),
            usageGranted = RootManager.hasUsageAccess(this),
        )
    }

    private fun refreshSavedKeyState() {
        val storedKey = readSavedKey()
        val hasKey = storedKey.isNotBlank()
        uiState = uiState.copy(
            hasSavedKey = hasKey,
            savedKeyTail = if (hasKey) keyTail(storedKey) else "",
        )
    }

    /** Keeps a typed key if the activity is left before the save button is pressed. */
    private fun persistTypedApiKey() {
        val typed = uiState.apiKeyInput.trim()
        if (typed.isEmpty() || typed == readSavedKey()) return
        try {
            prefs.saveApiKey(typed)
            uiState = uiState.copy(
                hasSavedKey = true,
                savedKeyTail = keyTail(typed),
            )
        } catch (_: Exception) {
            // The explicit save button still reports this failure.
        }
    }

    private fun shouldAutoStartOverlay(): Boolean = OverlayAutoStart.shouldStart(
        serviceRunning = FloatingAssistantService.isRunning,
        startInFlight = overlayStartInFlight,
        stoppedUntilNextOpen = stoppedUntilNextOpen,
        suppressedAfterFailure = autoStartSuppressed,
    )

    private fun maybeAutoStartOverlay() {
        if (!shouldAutoStartOverlay()) return
        startRootOverlay(announceSuccess = false)
    }

    private fun startRootOverlay(announceSuccess: Boolean = true) {
        if (overlayStartInFlight) return
        overlayStartInFlight = true
        uiState = uiState.copy(rootStarting = true)

        val appContext = applicationContext
        worker.execute {
            val result = if (RootManager.isReady(appContext)) {
                Result.success(Unit)
            } else {
                runCatching { RootManager.grantPermissionsViaRoot(appContext) }
            }
            runOnUiThread {
                overlayStartInFlight = false
                if (isFinishing || isDestroyed) return@runOnUiThread
                uiState = uiState.copy(rootStarting = false)
                result.fold(
                    onSuccess = {
                        try {
                            startForegroundService(
                                Intent(this, FloatingAssistantService::class.java),
                            )
                            requestNotificationPermissionIfNeeded()
                            if (announceSuccess) {
                                showSnackbar(getString(R.string.toast_overlay_started))
                            }
                            window.decorView.postDelayed({
                                if (!isFinishing && !isDestroyed) refreshRootServiceStatus()
                            }, 450)
                        } catch (e: Exception) {
                            autoStartSuppressed = true
                            refreshRootServiceStatus()
                            showSnackbar(
                                getString(
                                    R.string.root_error_start,
                                    e.message ?: getString(R.string.root_error_command),
                                ),
                            )
                        }
                    },
                    onFailure = { error ->
                        autoStartSuppressed = true
                        refreshRootServiceStatus()
                        uiState = uiState.copy(rootErrorMessage = rootSetupErrorMessage(error))
                    },
                )
            }
        }
    }

    private fun stopRootOverlay() {
        stoppedUntilNextOpen = true
        try {
            stopService(Intent(this, FloatingAssistantService::class.java))
            showSnackbar(getString(R.string.toast_overlay_stopped))
            window.decorView.postDelayed({
                if (!isFinishing && !isDestroyed) refreshRootServiceStatus()
            }, 300)
        } catch (e: Exception) {
            showSnackbar(
                getString(
                    R.string.root_error_start,
                    e.message ?: getString(R.string.root_error_command),
                ),
            )
        }
    }

    private fun notifyServiceThemeChanged() {
        if (!FloatingAssistantService.isRunning) return
        runCatching {
            startService(
                Intent(this, FloatingAssistantService::class.java).apply {
                    action = FloatingAssistantService.ACTION_REFRESH_THEME
                },
            )
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_NOTIFICATIONS,
            )
        }
    }

    private fun rootSetupErrorMessage(error: Throwable): String {
        val setupError = (error as? RootManager.SetupException)?.error
        return when (setupError) {
            RootManager.SetupError.SU_NOT_FOUND -> getString(R.string.root_error_su_missing)
            RootManager.SetupError.ROOT_DENIED -> getString(R.string.root_error_denied)
            RootManager.SetupError.ROOT_TIMEOUT -> getString(R.string.root_error_timeout)
            RootManager.SetupError.OVERLAY_NOT_GRANTED -> getString(R.string.root_error_overlay)
            RootManager.SetupError.USAGE_NOT_GRANTED -> getString(R.string.root_error_usage)
            RootManager.SetupError.COMMAND_FAILED, null -> getString(R.string.root_error_command)
        }
    }

    private fun toggleKeyVisibility() {
        if (uiState.keyVisible) {
            uiState = uiState.copy(keyVisible = false)
            return
        }
        if (uiState.apiKeyInput.isNotEmpty()) {
            uiState = uiState.copy(keyVisible = true)
            return
        }
        val storedKey = readSavedKey()
        if (storedKey.isEmpty()) {
            showSnackbar(getString(R.string.key_nothing_to_show))
            return
        }
        uiState = uiState.copy(
            apiKeyInput = storedKey,
            keyVisible = true,
        )
    }

    private fun clearSavedKey() {
        prefs.clearApiKey()
        uiState = uiState.copy(
            apiKeyInput = "",
            keyVisible = false,
            hasSavedKey = false,
            savedKeyTail = "",
            showClearKeyDialog = false,
            inlineMessage = null,
        )
        showSnackbar(getString(R.string.key_cleared))
    }

    private fun saveSettings() {
        val form = validateForm() ?: return

        val typedKey = uiState.apiKeyInput.trim()
        var savedNewKey = false
        if (typedKey.isNotEmpty()) {
            try {
                prefs.saveApiKey(typedKey)
            } catch (_: Exception) {
                uiState = uiState.copy(
                    inlineMessage = getString(R.string.key_save_failed),
                    inlineMessageIsError = true,
                )
                return
            }
            savedNewKey = true
        }

        prefs.endpoint = form.first
        prefs.model = form.second

        val storedKey = readSavedKey()
        val hasKey = storedKey.isNotBlank()
        val message = if (hasKey) {
            getString(R.string.saved)
        } else {
            getString(R.string.saved_without_key)
        }
        uiState = uiState.copy(
            endpoint = form.first,
            model = form.second,
            apiKeyInput = if (savedNewKey) typedKey else uiState.apiKeyInput,
            keyVisible = false,
            hasSavedKey = hasKey,
            savedKeyTail = if (hasKey) keyTail(storedKey) else "",
            inlineMessage = message,
            inlineMessageIsError = false,
        )
        showSnackbar(
            if (savedNewKey) getString(R.string.key_saved_toast) else message,
        )
    }

    private fun testConnection() {
        if (uiState.testing) return
        val form = validateForm() ?: return

        val key = uiState.apiKeyInput.trim().ifBlank { readSavedKey() }
        val config = AiConfig(endpoint = form.first, model = form.second, apiKey = key)

        uiState = uiState.copy(
            testing = true,
            inlineMessage = getString(R.string.test_testing),
            inlineMessageIsError = false,
        )

        worker.execute {
            val result = runCatching { AiClient().testConnection(config) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                result.fold(
                    onSuccess = { raw ->
                        val summary = raw
                            .replace(Regex("\\s+"), " ")
                            .trim()
                            .take(48)
                        val message = if (summary.isBlank()) {
                            getString(R.string.test_success_empty)
                        } else {
                            getString(R.string.test_success, summary)
                        }
                        uiState = uiState.copy(
                            testing = false,
                            inlineMessage = message,
                            inlineMessageIsError = false,
                        )
                    },
                    onFailure = { error ->
                        uiState = uiState.copy(
                            testing = false,
                            inlineMessage = AiErrorMessages.forThrowable(this, error),
                            inlineMessageIsError = true,
                        )
                    },
                )
            }
        }
    }

    private fun validateForm(): Pair<String, String>? {
        val endpoint = AppPreferences.DEFAULT_ENDPOINT
        val model = uiState.model.trim()

        if (model.isEmpty()) {
            val msg = getString(R.string.model_required)
            uiState = uiState.copy(
                endpoint = endpoint,
                modelError = msg,
                inlineMessage = msg,
                inlineMessageIsError = true,
            )
            return null
        }

        uiState = uiState.copy(
            endpoint = endpoint,
            model = model,
            endpointError = null,
            modelError = null,
        )
        return endpoint to model
    }

    private fun readSavedKey(): String =
        runCatching { prefs.apiKey() }.getOrNull().orEmpty()

    private fun keyTail(key: String): String =
        if (key.length >= 8) key.takeLast(4) else "••••"

    private fun showSnackbar(message: String) {
        lifecycleScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message)
        }
    }

    companion object {
        const val EXTRA_OPEN_UI = "open_ui"
        private const val REQUEST_NOTIFICATIONS = 2001

        /**
         * Survives rotation, and resets when the process dies. Cleared in [onStop] once the
         * user leaves, so the next time they open the app the bubble starts again.
         */
        @Volatile
        private var stoppedUntilNextOpen = false

        /** A failed start is not retried until the next time the app is opened. */
        @Volatile
        private var autoStartSuppressed = false

        @Volatile
        var isForeground: Boolean = false
            private set
    }
}

/**
 * Opening the app starts the floating bubble. Stopping it, or a failed start, holds
 * only until the user leaves and opens the app again. The start button can still retry.
 */
internal object OverlayAutoStart {
    fun shouldStart(
        serviceRunning: Boolean,
        startInFlight: Boolean,
        stoppedUntilNextOpen: Boolean,
        suppressedAfterFailure: Boolean,
    ): Boolean =
        !serviceRunning &&
            !startInFlight &&
            !stoppedUntilNextOpen &&
            !suppressedAfterFailure
}
