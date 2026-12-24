package com.nuvio.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.filled.Home
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.annotation.ExperimentalCoilApi
import com.nuvio.app.controller.ControllerManager
import com.nuvio.app.controller.LocalIsControllerNavigationActive
import com.nuvio.app.core.ui.CardDepthStyleRepository
import com.nuvio.app.core.ui.LocalCardDepthStyleUiState
import com.nuvio.app.core.ui.LocalPosterCardStyleUiState
import com.nuvio.app.core.ui.NativeProfileSwitcherController
import com.nuvio.app.core.ui.configureAppImageLoader
import com.nuvio.app.core.ui.NuvioTheme
import com.nuvio.app.core.ui.PosterCardStyleRepository
import com.nuvio.app.core.ui.nuvioTrackFocusPresence
import com.nuvio.app.core.ui.PlatformKeyboardNavigationHost
import com.nuvio.app.core.ui.desktopUiScaleForWindow
import com.nuvio.app.core.ui.rememberFocusBringIntoViewSpec
import com.nuvio.app.features.settings.ThemeSettingsRepository
import com.nuvio.app.navigation.AppRoute
import com.nuvio.app.navigation.TabsRoute
import com.nuvio.app.navigation.WatchPartyLobbyRoute
import com.nuvio.app.features.watchparty.WatchPartyRouteExitGuard

/** Called only when SwiftUI proposes an unguarded native removal of the lobby. */
fun requestNativeRouteExit(route: WatchPartyLobbyRoute): Boolean = WatchPartyRouteExitGuard.shouldBlockRemoval(route)

fun disposeRoute(route: AppRoute) {
    disposeRouteResources(route)
}

@OptIn(ExperimentalCoilApi::class)
@Composable
@Preview
fun App(
    initialTab: AppScreenTab = AppScreenTab.Home,
    initialRoute: AppRoute = TabsRoute,
    useNativeNavigation: Boolean = false,
    useNativeTabBar: Boolean = false,
    useTabletFloatingTabBar: Boolean = false,
    ownsAppRuntime: Boolean = true,
    bypassAppGate: Boolean = false,
    onNavigate: ((AppRoute, launchSingleTop: Boolean) -> Unit)? = null,
    onGoBack: (() -> Unit)? = null,
    onReplace: ((AppRoute) -> Unit)? = null,
    onActivate: ((AppScreenTab) -> Unit)? = null,
    onAppReady: ((Boolean) -> Unit)? = null,
    onTabTitles: ((home: String, search: String, library: String, downloads: String, profile: String, switchProfile: String, addProfile: String) -> Unit)? = null,
    nativeProfileSwitcherController: NativeProfileSwitcherController? = null,
    appGateController: AppGateController? = null,
) {
    AppEnvironment {
        AppGate(
            initialTab = initialTab,
            initialRoute = initialRoute,
            useNativeNavigation = useNativeNavigation,
            useNativeTabBar = useNativeTabBar,
            useTabletFloatingTabBar = useTabletFloatingTabBar,
            ownsAppRuntime = ownsAppRuntime,
            bypassAppGate = bypassAppGate,
            renderMainContent = true,
            onNavigate = onNavigate,
            onGoBack = onGoBack,
            onReplace = onReplace,
            onActivate = onActivate,
            onAppReady = onAppReady,
            onMainContentMountChanged = null,
            onMainContentVisibleChanged = null,
            onTabTitles = onTabTitles,
            nativeProfileSwitcherController = nativeProfileSwitcherController,
            appGateController = appGateController,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AppEnvironment(content: @Composable () -> Unit) {
    configureAppImageLoader()
    val selectedTheme by remember {
        ThemeSettingsRepository.ensureLoaded()
        ThemeSettingsRepository.selectedTheme
    }.collectAsStateWithLifecycle()
    val amoledEnabled by remember {
        ThemeSettingsRepository.amoledEnabled
    }.collectAsStateWithLifecycle()
    val desktopUiZoom by remember {
        ThemeSettingsRepository.desktopUiZoom
    }.collectAsStateWithLifecycle()

    val customThemeColors by ThemeSettingsRepository.customThemeColors.collectAsStateWithLifecycle()
    val posterCardStyleUiState by remember {
        PosterCardStyleRepository.ensureLoaded()
        PosterCardStyleRepository.uiState
    }.collectAsState()
    val cardDepthStyleUiState by remember {
        CardDepthStyleRepository.ensureLoaded()
        CardDepthStyleRepository.uiState
    }.collectAsState()
    val isControllerNavigationActive by ControllerManager.isNavigationActive.collectAsState()

    BoxWithConstraints(modifier = Modifier.fillMaxSize().nuvioTrackFocusPresence()) {
        NuvioTheme(
            appTheme = selectedTheme,
            amoled = amoledEnabled,
            desktopUiScale = desktopUiScaleForWindow(maxWidth.value, maxHeight.value) * desktopUiZoom.factor,
            customThemeColors = customThemeColors,
        ) {
            CompositionLocalProvider(
                LocalPosterCardStyleUiState provides posterCardStyleUiState,
                LocalCardDepthStyleUiState provides cardDepthStyleUiState,
                LocalIsControllerNavigationActive provides isControllerNavigationActive,
                LocalBringIntoViewSpec provides rememberFocusBringIntoViewSpec(),
            ) {
                PlatformKeyboardNavigationHost()
                content()
            }
        }
    }
}
