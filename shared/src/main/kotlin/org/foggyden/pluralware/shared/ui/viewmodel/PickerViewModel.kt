package org.foggyden.pluralware.shared.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.foggyden.pluralware.shared.api.PluralKitHttpException
import org.foggyden.pluralware.shared.model.Member
import org.foggyden.pluralware.shared.repository.PkResult
import org.foggyden.pluralware.shared.repository.PluralKitRepository
import org.foggyden.pluralware.shared.ui.state.PickerState
import org.foggyden.pluralware.shared.ui.state.UiState
import org.foggyden.pluralware.shared.ui.state.toUiError

/** How many people who fronted lately are listed ahead of the rest, and how many switches back they're looked for. */
private const val RECENT_MEMBERS = 5
private const val RECENT_SWITCHES = 20

/** How long the list waits for them, once it has everything else. */
private const val RECENT_WAIT_MILLIS = 1_000L

class PickerViewModel(
    private val repository: PluralKitRepository,
    /** Briefly shown after a successful switch before nav-back. Tuned for "felt" but not annoying. */
    private val confirmationLingerMillis: Long = 1_500L,
    private val editing: Editing? = null,
) : ViewModel() {

    /** A switch whose members are being changed, rather than a new one. */
    data class Editing(val switchUuid: String, val memberUuids: List<String>)

    private val _state = MutableStateFlow(
        editing?.let { PickerState(selectedUuids = it.memberUuids, seeded = true, fronting = it.memberUuids) } ?: PickerState(),
    )
    val state: StateFlow<PickerState> = _state.asStateFlow()

    // The switch's members as PluralKit has them, for saving nothing when they're unchanged;
    // null once a save that may have landed leaves that unknown.
    private var unchangedFrom: List<String>? = editing?.memberUuids

    // The list to show while a failed save is sent again; null when there's none worth sending again.
    private var resendFrom: UiState<List<Member>>? = null

    // Rows keep their order once shown.
    private var ordered = false

    // Only the newest member list may show: an older one may lack members added since.
    private var memberFetches = 0

    /** Emits when submission finished successfully so the screen can dismiss itself. */
    private val _doneEvents = MutableSharedFlow<Unit>()
    val doneEvents: SharedFlow<Unit> = _doneEvents.asSharedFlow()

    /** Whether each save got through, for telling someone who may have looked away. */
    private val _outcomes = MutableSharedFlow<Boolean>()
    val outcomes: SharedFlow<Boolean> = _outcomes.asSharedFlow()

    // A confirmed switch that can still be undone, and the wait to send it.
    private var pending: Pair<List<String>, Job>? = null

    init {
        loadMembers()
        // A member edited while the picker is open (on the other device, say):
        // show them as they are now, keeping the list and the selection.
        repository.membersChanged.drop(1).onEach { fetchMembers() }.launchIn(viewModelScope)
    }

    private fun loadMembers() {
        _state.update { it.copy(members = UiState.Loading) }
        viewModelScope.launch { fetchMembers() }
    }

    /** After an error: sends a failed save again, or loads the list if that's what failed. */
    fun retry() {
        if (_state.value.submitting) return
        val list = resendFrom ?: return loadMembers()
        _state.update { it.copy(members = list, unsent = null) }
        send(_state.value.selectedUuids)
    }

    /**
     * Fetches the members and, until they're known, the current fronters: the list shows only with
     * the fronters already picked, or a tap would replace them rather than add to them.
     */
    private suspend fun fetchMembers() = coroutineScope {
        val fetch = ++memberFetches
        val fronters = if (_state.value.seeded) null else async {
            // Or the front it's about to replace would be the one picked here.
            repository.awaitSwitch()
            repository.refreshFronters()
        }
        // force=true on every picker open: this screen is the user's
        // chance to react to members they just added in PluralKit, so a
        // cached list defeats the purpose of opening it.
        val r = repository.refreshMembers(force = true)
        val front = fronters?.await()
        // Only the order depends on it, which isn't worth a long wait. Asked for after the members,
        // which it's resolved from: before, the client would fetch them a second time.
        val recent = if (ordered || r is PkResult.Failure || front is PkResult.Failure) null else {
            withTimeoutOrNull(RECENT_WAIT_MILLIS) { repository.recentSwitches(RECENT_SWITCHES) }
        }
        // A failed save stays on screen until it's retried.
        if (fetch != memberFetches || resendFrom != null) return@coroutineScope
        when {
            // A list already showing stays; with none, the error offers a retry.
            r is PkResult.Failure -> if (_state.value.members !is UiState.Content) {
                _state.update { it.copy(members = r.toUiError("Couldn't load members")) }
            }
            front is PkResult.Failure ->
                _state.update { it.copy(members = front.toUiError("Couldn't load who's fronting")) }
            r is PkResult.Success -> {
                if (front is PkResult.Success) {
                    // In PluralKit's order: index 0 is the existing proxy fronter.
                    val fronting = front.value?.members?.map { it.uuid }.orEmpty()
                    _state.update { it.copy(selectedUuids = fronting, seeded = true, fronting = fronting) }
                }
                if (!ordered) {
                    ordered = true
                    val lately = (recent as? PkResult.Success)?.value.orEmpty().flatMap { it.members }.map { it.uuid }
                    _state.update { it.copy(recent = (lately.distinct() - it.fronting.toSet()).take(RECENT_MEMBERS)) }
                }
                showMembers(r.value)
            }
        }
    }

    private fun showMembers(members: List<Member>) {
        // A member deleted since they were selected: there's no row to deselect them with, and
        // PluralKit would refuse a switch with them (or, fixing one, has dropped them from it).
        val known = members.mapTo(HashSet()) { it.uuid }
        _state.update { it.copy(members = UiState.Content(members), selectedUuids = it.selectedUuids.filter { uuid -> uuid in known }) }
        unchangedFrom = unchangedFrom?.filter { it in known }
        if (pending?.first?.all { it in known } == false) undo()
    }

    /**
     * Toggle a member in/out of the selection. Adding appends to the end so the
     * first member tapped stays the primary (proxy) fronter; removing preserves
     * the order of the remaining members.
     */
    fun toggle(memberUuid: String) {
        // What's being saved is what a retry would send.
        if (_state.value.submitting || pending != null) return
        _state.update { current ->
            val next = if (memberUuid in current.selectedUuids) {
                current.selectedUuids - memberUuid
            } else {
                current.selectedUuids + memberUuid
            }
            current.copy(selectedUuids = next)
        }
    }

    fun deselectAll() {
        if (_state.value.submitting || pending != null) return
        _state.update { it.copy(selectedUuids = emptyList()) }
    }

    /** Saves the selection: at once, or after [undoMillis] in which [undo] can still stop it. */
    fun submitSelection(undoMillis: Long = 0) = submit(_state.value.selectedUuids, undoMillis)

    /** Back to the picker, as it was. Nothing was sent. */
    fun undo() {
        pending?.second?.cancel() ?: return
        pending = null
        _state.update { it.copy(canUndo = false) }
    }

    /** Sends what could still be undone without waiting: the app may not be running when the time is up. */
    fun sendPending() {
        val (uuids) = pending ?: return
        undo()
        submit(uuids, undoMillis = 0)
    }

    private fun submit(uuids: List<String>, undoMillis: Long) {
        if (_state.value.submitting || _state.value.confirmed || pending != null || !_state.value.seeded) return
        val currentFronterUuids = if (editing != null) {
            unchangedFrom
        } else {
            repository.currentFronters.value?.members?.map { it.uuid }.orEmpty()
        }
        // PluralKit returns HTTP 400 if you POST a switch identical to the current
        // fronters. The user's intent is already satisfied, so just finish, without
        // claiming a switch was logged. The comparison is order-sensitive: re-ordering the same
        // members (e.g. to change the proxy fronter) is a real change, not a no-op.
        // Unless it's that switch whose answer was lost: sent again, friends are told.
        if (uuids == currentFronterUuids && (editing != null || !repository.isUnsettled(uuids))) {
            viewModelScope.launch { _doneEvents.emit(Unit) }
            return
        }
        if (undoMillis <= 0) return send(uuids)
        _state.update { it.copy(canUndo = true) }
        pending = uuids to viewModelScope.launch {
            delay(undoMillis)
            pending = null
            _state.update { it.copy(canUndo = false) }
            // Checked again: the same switch may have come from another device meanwhile.
            submit(uuids, undoMillis = 0)
        }
    }

    private fun send(uuids: List<String>) {
        resendFrom = null
        _state.update { it.copy(submitting = true) }
        viewModelScope.launch {
            val r = if (editing != null) repository.setSwitchMembers(editing.switchUuid, uuids) else repository.registerSwitch(uuids)
            // Already those members (an earlier save that never reached PluralKit left them): what was asked for.
            val alreadyHad = editing != null && (r as? PkResult.Failure)?.error.let {
                it is PluralKitHttpException && it.code == PluralKitRepository.SAME_MEMBERS
            }
            when {
                r is PkResult.Success || alreadyHad -> {
                    _state.update { it.copy(submitting = false, confirmed = true) }
                    _outcomes.emit(true)
                    delay(confirmationLingerMillis)
                    _doneEvents.emit(Unit)
                }
                r is PkResult.Failure -> {
                    val http = r.error as? PluralKitHttpException
                    // Sending what PluralKit refused again can't help: back to the list to change it.
                    val resend = http == null || http.isRateLimited || http.statusCode >= 500
                    if (resend) {
                        resendFrom = _state.value.members
                        unchangedFrom = null
                    }
                    _state.update {
                        it.copy(
                            submitting = false,
                            unsent = if (resend) it.selected else null,
                            members = r.toUiError(if (editing != null) "Couldn't change its members" else "Couldn't register switch"),
                        )
                    }
                    _outcomes.emit(false)
                }
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    class Factory(
        private val repository: PluralKitRepository,
        private val editing: Editing? = null,
        private val confirmationLingerMillis: Long = 1_500L,
    ) : ViewModelProvider.Factory {
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            PickerViewModel(repository, confirmationLingerMillis, editing) as T
    }
}
