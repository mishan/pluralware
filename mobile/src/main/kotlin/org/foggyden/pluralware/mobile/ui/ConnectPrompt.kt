package org.foggyden.pluralware.mobile.ui

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether Home's offer to connect a PluralKit account was put away with
 * **Not now**. Someone here only to follow others needn't see it each time.
 */
class ConnectPrompt(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences("pluralware_home", Context.MODE_PRIVATE))

    private val _dismissed = MutableStateFlow(prefs.getBoolean(KEY, false))
    val dismissed: StateFlow<Boolean> = _dismissed.asStateFlow()

    fun setDismissed(dismissed: Boolean) {
        prefs.edit().putBoolean(KEY, dismissed).apply()
        _dismissed.value = dismissed
    }

    private companion object {
        const val KEY = "connect_dismissed"
    }
}
