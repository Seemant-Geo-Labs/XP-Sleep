package com.seemantgeolabs.xpsleep.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.seemantgeolabs.xpsleep.SleepModel
import com.seemantgeolabs.xpsleep.core.*
import com.seemantgeolabs.xpsleep.data.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ManageTags(vm: SleepModel, data: Library) {
    val favorites = data.prefs.favoriteTags
    val index by key(data.revision, favorites) {
        produceState<List<JournalTag>?>(null) {
            value = withContext(Dispatchers.Default) {
                journalTags(favorites, data.history).sortedWith(
                    compareByDescending<JournalTag> { it.favorite }.thenByDescending { it.entries }.thenBy { it.name.lowercase() }
                )
            }
        }
    }
    val tags = index
    if (tags == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val canEdit = data.active == null && vm.operation == null
    TagList(tags, query, data.active != null, { query = it }, if (canEdit) ({ selected = it }) else null)
    val item = tags.firstOrNull { it.name == selected } ?: return
    if (canEdit) TagEditor(item, tags, data, { selected = null }) { before, change ->
        selected = null
        vm.work("Updating tags", { vm.store.changeTag(before, change) }) {
            query = ""
            vm.show(if (change.replacement == null) "Tag removed" else "Tag updated")
        }
    }
}

@Composable
private fun TagList(
    tags: List<JournalTag>, query: String, tracking: Boolean, search: (String) -> Unit, select: ((String) -> Unit)?,
) {
    val matches = remember(query, tags) {
        val term = query.trim().removePrefix("#")
        if (term.isEmpty()) tags else tags.filter { it.name.contains(term, true) }
    }
    LazyColumn(contentPadding = PaddingValues(start = Side, end = Side, top = 4.dp, bottom = 32.dp)) {
        item {
            Hint("Rename, merge or remove a tag across the entire journal. Counts include naps and entries left out of Trends.")
            Gap()
            if (tracking) Banner("Finish tracking before changing tags.")
            TagSearch(query, search)
            Gap()
            if (tags.isEmpty()) Hint("Add a tag to a sleep entry or a favorite in Sleep schedule.")
            else if (matches.isEmpty()) Hint("No matching tags.")
        }
        items(matches, key = { it.name }) { tag ->
            val count = quantity(tag.entries, "entry", "entries")
            val detail = if (tag.favorite) "Favorite · $count" else count
            val icon = if (tag.favorite) Icons.Rounded.Star else Icons.Rounded.Sell
            ListRow(icon, tag.name, detail, onClick = select?.let { choose -> { choose(tag.name) } })
            HorizontalDivider(color = palette.outlineVariant)
        }
    }
}

@Composable
private fun TagSearch(query: String, search: (String) -> Unit) {
    OutlinedTextField(query, { search(it.limitedTo(41)) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Find a tag") }, leadingIcon = { Icon(Icons.Rounded.Search, null) },
        trailingIcon = { if (query.isNotEmpty()) PaddedIcon(Icons.Rounded.Close, "Clear search") { search("") } })
}

private data class PendingTag(val data: Library, val tag: JournalTag, val change: TagChange, val merge: Boolean)

@Composable
private fun TagEditor(
    tag: JournalTag, tags: List<JournalTag>, data: Library, close: () -> Unit, commit: (Library, TagChange) -> Unit,
) {
    var draft by rememberSaveable(tag.name) { mutableStateOf(tag.name) }
    var pending by remember { mutableStateOf<PendingTag?>(null) }
    val review = pending
    if (review != null) {
        TagConfirmation(review, { pending = null }) { commit(review.data, review.change) }
        return
    }
    val name = draft.trim().removePrefix("#").trim()
    val valid = name.validTagName()
    val other = remember(tags, name) { tags.firstOrNull { it != tag && it.name.lowercase() == name.lowercase() } }
    AlertDialog(onDismissRequest = close, title = { Text("Edit tag") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("“${tag.name}” · ${quantity(tag.entries, "entry", "entries")}", style = face.titleMedium)
                Gap()
                OutlinedTextField(draft, { draft = it.limitedTo(42) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("New tag name") }, isError = !valid,
                    supportingText = {
                        if (!valid) Text("Use one name of 1–40 characters without commas or extra # signs.")
                        else if (other != null) Text("“${other.name}” already exists. You can merge the two tags.")
                        else Text("${name.length} / 40")
                    })
                Gap()
                TextButton({ pending = PendingTag(data, tag, TagChange(tag.name, null), false) }) {
                    Text("Remove tag", color = palette.error)
                }
            }
        },
        confirmButton = {
            TextButton({
                val change = TagChange(tag.name, other?.name ?: name)
                pending = PendingTag(data, tag, change, other != null)
            }, enabled = valid && name != tag.name) { Text(if (other != null) "Review merge" else "Review rename") }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}

@Composable
private fun TagConfirmation(review: PendingTag, cancel: () -> Unit, commit: () -> Unit) {
    val target = review.change.replacement
    val action = when {
        target == null -> "Remove"
        review.merge -> "Merge"
        else -> "Rename"
    }
    val description = buildString {
        append("$action “${review.tag.name}”")
        if (target != null) append(if (review.merge) " into “$target”" else " to “$target”")
        if (review.tag.entries == 0) append(" in your favorites.")
        else {
            append(" across ${quantity(review.tag.entries, "entry", "entries")}.")
            if (review.tag.favorite) append(" This also updates your favorites.")
        }
        if (review.merge) append(" Entries with both tags keep one copy.")
        append(" Notes, dreams and automatic tag rules stay the same.")
    }
    Confirm("$action tag?", description, action, cancel, target == null || review.merge, onConfirm = commit)
}
