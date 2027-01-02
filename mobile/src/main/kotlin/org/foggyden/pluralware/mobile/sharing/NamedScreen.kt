package org.foggyden.pluralware.mobile.sharing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import org.foggyden.pluralware.mobile.ui.components.BackTopBar
import org.foggyden.pluralware.mobile.ui.components.LoadingView
import org.foggyden.pluralware.mobile.ui.components.MemberLine
import org.foggyden.pluralware.mobile.ui.components.SEARCH_FROM
import org.foggyden.pluralware.mobile.ui.components.matches
import org.foggyden.pluralware.shared.model.Member

/** Who friends may be told about by name. */
@Composable
internal fun NamedContent(
    loading: Boolean,
    loadError: String?,
    members: List<Member>,
    shared: Set<String>,
    onBack: () -> Unit,
    onToggle: (String) -> Unit,
    onRetry: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val searchable = members.size > SEARCH_FROM
    // Or its filter would hide members with nothing on screen to clear it.
    LaunchedEffect(searchable) { if (!searchable) query = "" }
    val shown = if (query.isBlank()) members else members.filter { it.matches(query.trim()) }
    Scaffold(topBar = { BackTopBar("Who may be named", onBack = onBack) }) { padding ->
        if (loading) {
            LoadingView(Modifier.padding(padding))
            return@Scaffold
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Hint("Only members you choose are named; anyone else in front shows as \"someone\".") }
            if (loadError != null) {
                item { ErrorText(loadError) }
                item { OutlinedButton(onClick = onRetry) { Text("Retry") } }
                return@LazyColumn
            }
            if (searchable) {
                item {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Search members") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    )
                }
            }
            items(shown, key = { it.uuid }) { member ->
                val checked = member.uuid in shared
                MemberLine(
                    member = member,
                    secondary = "Private in PluralKit".takeIf { member.isPrivate },
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle(member.uuid) })
                        .heightIn(min = 56.dp),
                ) {
                    Checkbox(checked = checked, onCheckedChange = null)
                }
            }
        }
    }
}
