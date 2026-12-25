package com.gajjartejas.expenses.feature.common

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.RemoveCircleOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.toRoute
import coil3.compose.AsyncImage
import com.gajjartejas.expenses.LocalAppContainer
import com.gajjartejas.expenses.core.model.RecordIcon
import com.gajjartejas.expenses.core.ui.LedgerIcons
import com.gajjartejas.expenses.core.ui.components.BottomActionBar
import com.gajjartejas.expenses.core.ui.components.EmptyState
import com.gajjartejas.expenses.core.ui.components.IconBadge
import com.gajjartejas.expenses.core.ui.components.LedgerRow
import com.gajjartejas.expenses.core.ui.components.LedgerScaffold
import com.gajjartejas.expenses.core.ui.components.LedgerTextField
import com.gajjartejas.expenses.core.ui.components.PrimaryButton
import com.gajjartejas.expenses.core.ui.components.RowGroup
import com.gajjartejas.expenses.core.ui.components.SectionHeader
import com.gajjartejas.expenses.data.LedgerSnapshot
import com.gajjartejas.expenses.feature.library.Chevron
import com.gajjartejas.expenses.feature.purchase.SavedAttachment
import com.gajjartejas.expenses.ledger.IconDraft
import com.gajjartejas.expenses.navigation.ChooseIconRoute
import java.text.BreakIterator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Showing an icon ------------------------------------------------------------------------------------------------------------

/** What a record has for an icon, in a circle: its picture, emoji or icon, or else the [fallback]. */
@Composable
fun RecordBadge(icon: RecordIcon?, fallback: ImageVector, snapshot: LedgerSnapshot?, modifier: Modifier = Modifier, size: Dp = 40.dp) {
    val picture = icon?.attachmentId?.let { snapshot?.attachmentById?.get(it) }
    Badge(icon?.name, picture?.let { it.thumbnailPath ?: it.localPath }, fallback, modifier, size)
}

@Composable
private fun Badge(name: String?, picture: String?, fallback: ImageVector, modifier: Modifier, size: Dp) {
    val files = LocalAppContainer.current.files
    // A picture may not have arrived from the server yet.
    var missing by remember(picture) { mutableStateOf(false) }
    val container = MaterialTheme.colorScheme.surfaceContainerHighest
    when {
        picture != null && !missing -> AsyncImage(
            model = remember(picture) { files.file(picture) }, contentDescription = null, contentScale = ContentScale.Crop, onError = { missing = true },
            modifier = modifier.size(size).clip(CircleShape).background(container),
        )
        name != null && LedgerIcons.named(name) == null && isEmoji(name) -> Box(modifier.size(size).background(container, CircleShape), contentAlignment = Alignment.Center) {
            // As large as the circle asks for, whatever the text size of the phone is.
            Text(name, fontSize = with(LocalDensity.current) { (size * 0.5f).toSp() }, maxLines = 1, modifier = Modifier.clearAndSetSemantics { })
        }
        else -> IconBadge(LedgerIcons.named(name)?.vector ?: fallback, modifier.size(size), container = container, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** True for one emoji or other symbol, but not for letters or digits. */
internal fun isEmoji(text: String): Boolean =
    text.length in 1..MAX_EMOJI && text.codePoints().anyMatch { it > 0x2000 } && text.codePoints().noneMatch(Character::isLetter)

/** The first emoji in a text that someone typed. */
internal fun emojiIn(text: String): String? {
    val marks = BreakIterator.getCharacterInstance().apply { setText(text) }
    var start = marks.first()
    while (true) {
        val end = marks.next().takeIf { it != BreakIterator.DONE } ?: return null
        text.substring(start, end).takeIf(::isEmoji)?.let { return it }
        start = end
    }
}

private const val MAX_EMOJI = 32

// Choosing an icon on a form --------------------------------------------------------------------------------------------------

/** The icon on a form that is not saved yet. A picture that was just added is stored together with the record. */
@Serializable
data class IconChoice(val name: String? = null, val attachmentId: String? = null, val picture: SavedAttachment? = null) {
    constructor(icon: RecordIcon) : this(icon.name, icon.attachmentId)

    val isEmpty get() = name == null && attachmentId == null && picture == null

    fun toDraft() = IconDraft(name, attachmentId, picture?.toDraft())
    fun write(): String = Json.encodeToString(serializer(), this)

    companion object {
        fun read(text: String): IconChoice = Json.decodeFromString(serializer(), text)
        val Saver = Saver<IconChoice, String>({ it.write() }, ::read)
    }
}

private const val ANSWER = "icon:"

/** Shows the icon of the record on a form and opens the screen to choose another one. [none] says what is shown without one. */
@Composable
fun IconField(
    nav: NavController,
    forWhat: String,
    icon: IconChoice,
    onChange: (IconChoice) -> Unit,
    fallback: ImageVector,
    none: String = "None chosen",
    ownPicture: Boolean = true,
) {
    val key = "icon"
    val entry = LocalLifecycleOwner.current as? NavBackStackEntry
    val answer = entry?.let { remember(it, key) { it.savedStateHandle.getStateFlow<String?>(ANSWER + key, null) }.collectAsStateWithLifecycle().value }
    val latest by rememberUpdatedState(onChange)
    LaunchedEffect(answer) {
        if (answer == null) return@LaunchedEffect
        entry.savedStateHandle[ANSWER + key] = null as String?
        latest(IconChoice.read(answer))
    }
    RowGroup {
        LedgerRow(
            title = "Icon",
            subtitle = when {
                icon.picture != null || icon.attachmentId != null -> "Your picture"
                icon.name != null -> LedgerIcons.named(icon.name)?.label ?: if (isEmoji(icon.name)) "Emoji" else "From a newer version of the app"
                else -> none
            },
            leading = { ChoiceBadge(icon, fallback, 48.dp) },
            trailing = { Chevron() },
            onClick = { nav.navigate(ChooseIconRoute(key, forWhat, icon.write(), ownPicture)) { launchSingleTop = true } },
        )
    }
}

@Composable
private fun ChoiceBadge(icon: IconChoice, fallback: ImageVector, size: Dp) =
    if (icon.picture != null) Badge(null, icon.picture.localPath, fallback, Modifier, size)
    else RecordBadge(RecordIcon(icon.name, icon.attachmentId), fallback, rememberEngine()?.snapshot, size = size)

/** The app's icons with a search, any emoji, or a picture of the user's own. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChooseIconScreen(nav: NavController, entry: NavBackStackEntry) {
    val container = LocalAppContainer.current
    val route = remember(entry) { entry.toRoute<ChooseIconRoute>() }
    val now = remember(route) { IconChoice.read(route.icon) }
    val submitter = rememberSubmitter()
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var importing by remember { mutableStateOf(false) }
    fun use(icon: IconChoice) {
        nav.popBackStack()
        nav.currentBackStackEntry?.savedStateHandle?.set(ANSWER + route.key, icon.write())
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val picture = try {
                container.files.importIcon(uri)
            } catch (stopped: CancellationException) {
                throw stopped
            } catch (_: Exception) {
                null
            }
            importing = false
            if (picture == null) submitter.message("That picture could not be read. Choose another one.") else use(IconChoice(picture = SavedAttachment.of(picture)))
        }
    }
    val searched = query.trim()
    val emoji = remember(searched) { emojiIn(searched) }
    val groups = remember(searched) {
        val words = searched.lowercase().split(' ').filter(String::isNotEmpty)
        LedgerIcons.groups.map { (group, icons) ->
            group to icons.filter { icon -> "$group ${icon.label} ${icon.words}".lowercase().let { text -> words.all { it in text } } }
        }.filter { it.second.isNotEmpty() }
    }

    LedgerScaffold(
        title = "Choose an icon",
        context = route.forWhat,
        onBack = { nav.popBackStack() },
        snackbar = submitter.snackbar,
        bottomBar = if (!route.ownPicture) null else ({
            BottomActionBar {
                PrimaryButton(
                    "Use my own picture", { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                    Modifier.weight(1f), busy = importing, icon = Icons.Outlined.AddPhotoAlternate,
                )
            }
        }),
    ) {
        item(key = "search") {
            LedgerTextField(
                query, { query = it }, "Search icons or type an emoji", supporting = "For example, coffee or \uD83C\uDF55",
                trailingIcon = {
                    if (query.isEmpty()) Icon(Icons.Outlined.Search, contentDescription = null)
                    else IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, contentDescription = "Clear search") }
                },
            )
        }
        if (emoji != null) {
            item(key = "emoji") {
                RowGroup {
                    LedgerRow(
                        title = "Use this emoji", leading = { ChoiceBadge(IconChoice(emoji), Icons.Outlined.Search, 40.dp) },
                        onClick = { use(IconChoice(emoji)) }, accessibilityLabel = "Use the emoji $emoji",
                    )
                }
            }
        } else if (groups.isEmpty()) {
            item(key = "empty") { EmptyState(Icons.Outlined.Search, "No icon matches “$searched”", "Try another word, or type an emoji.") }
        }
        if (searched.isEmpty() && !now.isEmpty) {
            item(key = "none") {
                RowGroup { LedgerRow(title = "Remove the icon", icon = Icons.Outlined.RemoveCircleOutline, onClick = { use(IconChoice()) }) }
            }
        }
        if (emoji == null) groups.forEach { (group, icons) ->
            item(key = "h-$group") { SectionHeader(group) }
            item(key = "g-$group") {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    icons.forEach { icon ->
                        val chosen = icon.name == now.name
                        Box(
                            Modifier.size(52.dp)
                                .background(if (chosen) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(12.dp))
                                .selectable(selected = chosen, role = Role.RadioButton) { use(IconChoice(icon.name)) }
                                .semantics { contentDescription = icon.label },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(icon.vector, contentDescription = null, tint = if (chosen) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
