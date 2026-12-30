package com.sammykins.player.feature.details

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.sammykins.player.core.designsystem.ButtonAction
import com.sammykins.player.core.designsystem.CatalogMessage
import com.sammykins.player.core.designsystem.CatalogQueryField
import com.sammykins.player.core.designsystem.ChoiceRow
import com.sammykins.player.core.designsystem.Cue
import com.sammykins.player.core.designsystem.DialogPanel
import com.sammykins.player.core.designsystem.DialogPreview
import com.sammykins.player.core.designsystem.Loading
import com.sammykins.player.core.designsystem.MenuPanel
import com.sammykins.player.core.designsystem.PanelLevel
import com.sammykins.player.core.designsystem.PlayerButton
import com.sammykins.player.core.designsystem.PlayerDialog
import com.sammykins.player.core.designsystem.PlayerIcons
import com.sammykins.player.core.designsystem.PlayerText
import com.sammykins.player.core.designsystem.PlayerTheme
import com.sammykins.player.core.designsystem.focusRoom
import com.sammykins.player.core.designsystem.frostedEdges
import com.sammykins.player.core.designsystem.popoverListWidth
import com.sammykins.player.core.designsystem.showsFocus
import com.sammykins.player.core.designsystem.touch
import com.sammykins.player.model.GroupChoices
import com.sammykins.player.model.GroupEditor
import com.sammykins.player.model.Title
import com.sammykins.player.model.TitleKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal sealed interface AddState {
    data object Loading : AddState

    data object Failed : AddState

    data class Choosing(
        val choices: GroupChoices,
        /** Those the title has joined since the dialog opened. */
        val added: Set<String> = emptySet(),
        val refused: Boolean = false,
    ) : AddState

    /** Naming a new playlist or collection. */
    data class Naming(
        val from: Choosing,
        val playlist: Boolean,
        val refused: Boolean = false,
    ) : AddState
}

private class Adding(
    private val title: Title,
    private val editor: GroupEditor,
    private val scope: CoroutineScope,
) {
    var state by mutableStateOf<AddState>(AddState.Loading)
    private val sending = Mutex()

    /** The lists, also while the viewer names a new one over them. */
    private val lists get() =
        when (val now = state) {
            is AddState.Choosing -> now
            is AddState.Naming -> now.from
            else -> null
        }

    /** One request at a time. A later tap waits, then looks at what the earlier one left. */
    private fun ask(request: suspend () -> Unit) {
        scope.launch { sending.withLock { request() } }
    }

    private suspend fun <T : Any> attempt(request: () -> T): T? =
        try {
            withContext(Dispatchers.IO) { request() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    fun load() {
        state = AddState.Loading
        ask { state = attempt { editor.choices(title) }?.let(AddState::Choosing) ?: AddState.Failed }
    }

    fun add(group: Title) =
        ask {
            if (group.id in (lists ?: return@ask).added) return@ask
            val sent = attempt { editor.add(title, group) } != null
            val now = lists ?: return@ask
            val next = if (sent) now.copy(added = now.added + group.id, refused = false) else now.copy(refused = true)
            state = (state as? AddState.Naming)?.copy(from = next) ?: next
        }

    fun create(name: String) =
        ask {
            val now = state as? AddState.Naming ?: return@ask
            val made = attempt { editor.create(name.trim(), title, now.playlist) }
            val (playlists, collections) = now.from.choices
            state =
                when {
                    made == null -> {
                        now.copy(refused = true)
                    }

                    now.playlist -> {
                        now.from.with(made, GroupChoices(listOf(made) + playlists, collections))
                    }

                    else -> {
                        now.from.with(made, GroupChoices(playlists, listOf(made) + collections.orEmpty()))
                    }
                }
        }

    private fun AddState.Choosing.with(
        made: Title,
        choices: GroupChoices,
    ) = copy(choices = choices, added = added + made.id, refused = false)
}

/** Puts [title] in playlists and collections, or in a new one. It stays open, so one visit can fill several. */
@Composable
internal fun AddToGroup(
    title: Title,
    editor: GroupEditor,
    close: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val adding = remember { Adding(title, editor, scope).apply { load() } }
    val state = adding.state
    val naming = state is AddState.Naming
    PlayerDialog({ if (state is AddState.Naming) adding.state = state.from else close() }, centred = naming) {
        AddPanel(
            title,
            state,
            adding::load,
            adding::add,
            { adding.state = AddState.Naming(state as AddState.Choosing, it) },
            adding::create,
            { adding.state = (state as AddState.Naming).from },
        )
    }
}

@Composable
private fun AddPanel(
    title: Title,
    state: AddState,
    retry: () -> Unit,
    add: (Title) -> Unit,
    start: (playlist: Boolean) -> Unit,
    create: (String) -> Unit,
    cancel: () -> Unit,
) {
    when (state) {
        AddState.Loading -> {
            MenuPanel("Add to") { Loading() }
        }

        AddState.Failed -> {
            val focus = remember { FocusRequester() }
            MenuPanel("Add to") {
                CatalogMessage("Can’t load your playlists.", Modifier.focusRequester(focus), retry)
            }
            val remote = showsFocus()
            LaunchedEffect(Unit) { if (remote) focus.requestFocus() }
        }

        is AddState.Choosing -> {
            Groups(state, add, start)
        }

        is AddState.Naming -> {
            NameGroup(title, state, create, cancel)
        }
    }
}

@Composable
private fun Groups(
    state: AddState.Choosing,
    add: (Title) -> Unit,
    start: (playlist: Boolean) -> Unit,
) {
    val list = rememberLazyListState()
    val focus = remember { FocusRequester() }
    val collections = state.choices.collections
    val names = (state.choices.playlists + collections.orEmpty()).map { it.name }

    fun LazyListScope.section(
        heading: String?,
        new: String,
        groups: List<Title>,
        playlist: Boolean,
    ) {
        if (heading != null) {
            item(heading) {
                PlayerText(
                    heading,
                    Modifier.padding(start = 16.dp, top = if (playlist) 0.dp else 12.dp),
                    PlayerTheme.type.label,
                    color = PlayerTheme.colors.onSurfaceVariant,
                )
            }
        }
        item(new) {
            val first = if (playlist) Modifier.focusRequester(focus) else Modifier
            ChoiceRow(new, null, false, { start(playlist) }, first, PlayerIcons.Add)
        }
        items(groups, { it.id }) { ChoiceRow(it.name, null, it.id in state.added, { add(it) }) }
    }
    MenuPanel("Add to", Modifier.popoverListWidth(names + "New collection")) {
        if (state.refused) PlayerText("Couldn’t save that change.", Modifier.padding(horizontal = 12.dp))
        LazyColumn(
            Modifier.frostedEdges(list, vertical = true),
            state = list,
            contentPadding = PaddingValues(vertical = focusRoom),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            section("Playlists".takeIf { collections != null }, "New playlist", state.choices.playlists, true)
            if (collections != null) section("Collections", "New collection", collections, false)
        }
        val remote = showsFocus()
        LaunchedEffect(Unit) { if (remote) focus.requestFocus() }
    }
}

/** Left empty, it takes the title's own name, which the field shows. A remote needs no typing. */
@Composable
private fun NameGroup(
    title: Title,
    state: AddState.Naming,
    create: (String) -> Unit,
    cancel: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    val touch = touch()
    var editing by remember { mutableStateOf(touch) }
    val field = remember { FocusRequester() }
    val save = { create(name.ifBlank { title.name }) }
    DialogPanel(if (state.playlist) "New playlist" else "New collection") {
        if (state.refused) PlayerText("Couldn’t save that change.")
        CatalogQueryField(
            name,
            { name = it },
            editing,
            { editing = true },
            { editing = false },
            field,
            title.name,
            onSearch = save,
            action = ImeAction.Done,
            level = PanelLevel.High,
        )
        LaunchedEffect(editing) { field.requestFocus() }
        val first = remember { FocusRequester() }
        // Down from the wide field would otherwise land on whichever button sits below its middle.
        Row(Modifier.focusRestorer(first).focusGroup(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PlayerButton(ButtonAction("Create", save, primary = true), Modifier.focusRequester(first))
            PlayerButton(ButtonAction("Cancel", cancel, cue = Cue.Back))
        }
    }
}

private val film = Title("f", "Night Current", 0, 0, TitleKind.Movie(2020))
private val choosing =
    AddState.Choosing(
        GroupChoices(
            listOf("Rainy Sunday", "Film club").map { Title(it, it, 0, 0, TitleKind.Playlist(3)) },
            listOf("The Transit Saga", "Slow Horror").map { Title(it, it, 0, 0, TitleKind.Collection(5)) },
        ),
        added = setOf("Rainy Sunday"),
    )

@Composable
private fun Example(state: AddState) = DialogPreview { AddPanel(film, state, {}, {}, {}, {}, {}) }

@Preview(widthDp = 480, heightDp = 560)
@Composable
private fun AddToBoth() = Example(choosing)

@Preview(widthDp = 480, heightDp = 340)
@Composable
private fun AddToPlaylists() =
    Example(choosing.copy(choices = choosing.choices.copy(collections = null), refused = true))

@Preview(widthDp = 480, heightDp = 300)
@Composable
private fun NewPlaylist() = Example(AddState.Naming(choosing, playlist = true))

@Preview(widthDp = 480, heightDp = 240)
@Composable
private fun AddFailed() = Example(AddState.Failed)
