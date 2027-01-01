package org.foggyden.pluralware.mobile.sharing

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.foggyden.pluralware.mobile.Routes
import org.foggyden.pluralware.mobile.ui.SettingsViewModel
import org.foggyden.pluralware.mobile.ui.theme.PluralWareTheme
import org.foggyden.pluralware.mobile.watch.WatchState
import org.foggyden.pluralware.shared.api.PluralKitToken
import org.foggyden.pluralware.shared.notify.Friend
import org.foggyden.pluralware.shared.notify.InMemorySharingStore
import org.foggyden.pluralware.shared.notify.SendOutcome
import org.foggyden.pluralware.shared.notify.SharingConfig
import org.foggyden.pluralware.shared.notify.SharingStore
import org.foggyden.pluralware.shared.repository.InMemoryTokenStore
import org.foggyden.pluralware.shared.repository.PluralKitRepository
import org.foggyden.pluralware.shared.settings.InMemorySettingsStore
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsRoutesTest {
    @get:Rule val compose = createComposeRule()

    private val inner = InMemorySharingStore(SharingConfig(friends = listOf(Friend.Simple("s1", "Kit", "pw_kit"))))
    private val writing = CompletableDeferred<Unit>()

    /** A store whose writes take until [writing] completes. */
    private val store = object : SharingStore by inner {
        override suspend fun set(config: SharingConfig) {
            writing.await()
            inner.set(config)
        }
    }

    private val owner = object : ViewModelStoreOwner {
        override val viewModelStore = ViewModelStore()
    }

    private fun settings() = compose.setContent {
        val nav = rememberNavController()
        PluralWareTheme {
            NavHost(nav, startDestination = Routes.SETTINGS) {
                settingsRoutes(
                    nav = nav,
                    owner = owner,
                    sharingFactory = viewModelFactory {
                        initializer {
                            SharingViewModel(
                                tokenStore = InMemoryTokenStore(PluralKitToken("token")),
                                sharingStore = store,
                                appContext = mockk<Context>(relaxed = true),
                                loadSystem = { error("offline") },
                                pushToWatch = {},
                                readWatchStatus = { emptySet() },
                                testFriend = { SendOutcome.Delivered },
                            )
                        }
                    },
                    settingsFactory = viewModelFactory {
                        initializer {
                            SettingsViewModel(
                                repository = PluralKitRepository(mockk(relaxed = true)),
                                settingsStore = InMemorySettingsStore(),
                                tokenStore = InMemoryTokenStore(PluralKitToken("token")),
                                watchLink = mockk(relaxed = true) {
                                    every { state } returns MutableStateFlow(WatchState.Unsupported)
                                },
                                signOut = {},
                                signingOut = MutableStateFlow(false),
                            )
                        }
                    },
                )
            }
        }
    }

    private fun tap(text: String) {
        compose.onNodeWithText(text).performScrollTo().performClick()
        compose.waitForIdle()
    }

    private fun back() {
        compose.onNodeWithContentDescription("Back").performClick()
        compose.waitForIdle()
    }

    @Test
    fun `an edit is saved though its screen has been left`() {
        settings()
        tap("Friends")
        tap("Kit")
        tap("Remove")
        compose.onNode(hasText("Remove") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle()
        back()
        back()
        assertEquals("still being written", 1, inner.configFlow.value.friends.size)

        writing.complete(Unit)
        compose.waitForIdle()

        assertEquals(emptyList<Friend>(), inner.configFlow.value.friends)
    }

    @Test
    fun `a second tap on Back as a screen fades closes only that screen`() {
        settings()
        tap("Friends")
        compose.mainClock.autoAdvance = false

        repeat(2) { compose.onAllNodesWithContentDescription("Back").onLast().performClick() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        compose.onNodeWithText("Your system").assertIsDisplayed()
    }

    @Test
    fun `a friend given a new id by a test stays on screen, until they're removed`() {
        writing.complete(Unit)
        kotlinx.coroutines.runBlocking { inner.setPeerGone(mapOf("s1" to 1L)) }
        settings()
        tap("Friends")
        tap("Kit")

        tap("Send a test")
        compose.onNodeWithText("Sent. Ask them if it arrived.").assertExists()
        assertEquals(false, inner.configFlow.value.friends.single().id == "s1")

        tap("Remove")
        compose.onNode(hasText("Remove") and hasClickAction() and hasAnyAncestor(isDialog())).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Add a friend").assertIsDisplayed()
    }

    @Test
    fun `adding and entering a code aren't taken for a friend's screen`() {
        settings()
        tap("Friends")

        tap("Add a friend")
        compose.onNodeWithText("How they'll hear").assertIsDisplayed()
        back()
        tap("Enter a follow code")
        compose.onNodeWithText("Their follow code").assertIsDisplayed()
    }
}
