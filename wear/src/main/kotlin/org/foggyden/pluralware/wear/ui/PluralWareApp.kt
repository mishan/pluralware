package org.foggyden.pluralware.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import org.foggyden.pluralware.shared.repository.PluralKitRepository
import org.foggyden.pluralware.shared.settings.SettingsStore
import org.foggyden.pluralware.wear.ui.screens.FrontersScreen
import org.foggyden.pluralware.wear.ui.screens.HistoryScreen
import org.foggyden.pluralware.wear.ui.screens.MemberPickerScreen
import org.foggyden.pluralware.wear.ui.theme.PluralWareTheme

object Routes {
    const val FRONTERS = "fronters"
    const val PICK_MEMBERS = "pick"
    const val HISTORY = "history"
}

@Composable
fun PluralWareApp(
    repository: PluralKitRepository,
    settingsStore: SettingsStore,
    onSignOut: () -> Unit,
    /** Something outside the app, such as the tile, asked for the picker: go there from wherever this is. */
    pickerAsked: Boolean = false,
    onPickerOpened: () -> Unit = {},
) {
    PluralWareTheme {
        val navController = rememberSwipeDismissableNavController()
        // The host keeps an open screen's content as first given: it has to read this, not capture it.
        val askedAgain by rememberUpdatedState(pickerAsked)
        val openPicker = {
            navController.navigate(Routes.PICK_MEMBERS) { popUpTo(Routes.FRONTERS) }
            onPickerOpened()
        }
        SwipeDismissableNavHost(
            navController = navController,
            startDestination = Routes.FRONTERS,
        ) {
            composable(Routes.FRONTERS) {
                FrontersScreen(
                    repository = repository,
                    settingsStore = settingsStore,
                    onChangeFronter = { navController.navigate(Routes.PICK_MEMBERS) },
                    onOpenHistory = { navController.navigate(Routes.HISTORY) },
                    onSignOut = onSignOut,
                )
            }
            composable(Routes.PICK_MEMBERS) { entry ->
                // Left before it could start over: still set, the next request would be no change.
                DisposableEffect(Unit) { onDispose(onPickerOpened) }
                MemberPickerScreen(
                    repository = repository,
                    // Not if a newer picker has taken its place.
                    onDone = { if (navController.currentBackStackEntry == entry) navController.popBackStack() },
                    askedAgain = askedAgain,
                    onStartOver = openPicker,
                    onKept = onPickerOpened,
                    onSignOut = onSignOut,
                )
            }
            composable(Routes.HISTORY) {
                HistoryScreen(
                    repository = repository,
                    onSignOut = onSignOut,
                )
            }
        }
        // After the host, which sets up the routes.
        LaunchedEffect(pickerAsked) {
            // A picker already open may have a switch to finish first.
            if (pickerAsked && navController.currentDestination?.route != Routes.PICK_MEMBERS) openPicker()
        }
    }
}
