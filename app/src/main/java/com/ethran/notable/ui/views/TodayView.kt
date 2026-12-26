package com.ethran.notable.ui.views

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.material.Icon
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import compose.icons.FeatherIcons
import compose.icons.feathericons.Calendar
import compose.icons.feathericons.MoreHorizontal
import compose.icons.feathericons.ChevronRight
import com.ethran.notable.ui.noRippleClickable
import com.ethran.notable.ui.components.rememberNotebookTitle
import compose.icons.feathericons.Edit2
import compose.icons.feathericons.BookOpen

import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Checkbox
import androidx.compose.material.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.ethran.notable.data.AppRepository
import com.ethran.notable.data.JournalEntry
import com.ethran.notable.data.JournalRepository
import com.ethran.notable.data.asciiLower
import com.ethran.notable.data.topicName
import com.ethran.notable.data.AutomaticTagPreferences
import com.ethran.notable.ui.components.TagManagerDialog
import com.ethran.notable.ui.components.ActionMenu
import com.ethran.notable.ui.components.MenuAction
import com.ethran.notable.data.db.Notebook
import com.ethran.notable.editor.utils.autoEInkAnimationOnScroll
import com.ethran.notable.navigation.NavigationDestination
import com.ethran.notable.ui.components.NotebookContentPreview
import com.ethran.notable.ui.components.BrowserLayoutPicker
import com.ethran.notable.ui.components.rememberBrowserLayout
import com.ethran.notable.ui.components.journalDays
import com.ethran.notable.ui.components.JournalCalendar
import com.ethran.notable.ui.components.RowRule
import com.ethran.notable.ui.components.TextAction
import com.ethran.notable.ui.dialogs.ActionButton
import com.ethran.notable.ui.dialogs.NamePromptDialog
import com.ethran.notable.ui.dialogs.ShowConfirmationDialog
import com.ethran.notable.ui.dialogs.NoteRenameDialog
import com.ethran.notable.ui.theme.Kaleido
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import javax.inject.Inject

object TodayDestination : NavigationDestination { override val route = "today" }

data class JournalNote(val entry: JournalEntry, val notebook: Notebook)
internal data class RecentNote(val book: Notebook, val edited: Date)


@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModel @Inject constructor(
    private val journal: JournalRepository,
    private val app: AppRepository,
    private val contentTagger: com.ethran.notable.data.ContentTagger,
) : ViewModel() {
    val error = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val dataReady = MutableStateFlow(false)
    private val reload = MutableStateFlow(0)
    private val tagsReload = MutableStateFlow(0)
    val tagsReady = MutableStateFlow(false)
    val tagCatalog by lazy { tagsReload.flatMapLatest {
        journal.tagCatalog.onEach { tagsReady.value = true }
            .catch { tagsReady.value = false; error.value = "Could not load tags. Try again." }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList()) }
    private fun visibleBooks() = combine(app.bookRepository.getAllFlow(),
        app.folderRepository.getAllFlow()) { books, folders ->
        val folderMap = folders.associateBy { it.id }
        books.filter { book ->
            if (book.deletedAt != null) return@filter false
            var parent = book.parentFolderId
            val seen = mutableSetOf<String>()
            var found = true
            while (parent != null && seen.add(parent)) {
                val folder = folderMap[parent] ?: break
                if (folder.deletedAt != null) { found = false; break }
                parent = folder.parentFolderId
            }
            found
        }.associateBy { it.id }
    }

    // Pen strokes advance page clocks independently of notebook metadata. Read them only
    // while Browse is visible. Never modify either clock to track recent documents.
    internal val recent by lazy {
        combine(visibleBooks(), app.pageRepository.lastEditedByNotebookFlow()) { books, rows ->
            val edits = rows.associate { it.notebookId to it.lastEdited }
            books.values.filter { it.pageIds.isNotEmpty() }.map { book ->
                RecentNote(book, maxOf(book.updatedAt, edits[book.id] ?: book.updatedAt))
            }.sortedWith(compareByDescending<RecentNote> { it.edited }.thenBy { it.book.id }).take(3)
        }.catch { emit(emptyList()) }
    }

    val notes = reload.flatMapLatest { combine(journal.entries, visibleBooks()) { entries, visible ->
        entries.mapNotNull { entry -> visible[entry.notebookId]?.let { JournalNote(entry, it) } }
            .sortedWith(compareByDescending<JournalNote> { it.entry.createdAt }.thenBy { it.entry.notebookId })
    }.onEach { dataReady.value = true }
        .catch { dataReady.value = false; error.value = "Could not load notes." } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun retry() { dataReady.value = false; error.value = null; reload.value++ }
    fun retryTags() { tagsReady.value = false; error.value = null; tagsReload.value++ }
    fun invalidateAutomaticTags() = contentTagger.invalidatePending()

    suspend fun renameTag(source: String, destination: String): Boolean = tagOperation { journal.renameTopic(source, destination) }
    suspend fun removeTag(source: String): Boolean = tagOperation { journal.removeTopicEverywhere(source) }
    private suspend fun tagOperation(operation: suspend () -> Unit): Boolean {
        if (busy.value || !tagsReady.value) return false
        busy.value = true; error.value = null
        contentTagger.invalidatePending()
        return try { withContext(Dispatchers.IO) { operation() }; true }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error.value = "Could not save tags. Your notes are kept. Try again."; false }
        finally { contentTagger.invalidatePending(); busy.value = false }
    }

    suspend fun moveToTrash(notebookId: String): Boolean {
        if (busy.value || !dataReady.value) return false
        busy.value = true; error.value = null
        return try {
            withContext(Dispatchers.IO) { check(app.trashRepository.trashNotebook(notebookId).isNotEmpty()) { "Note is missing" } }
            true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error.value = "Could not move this note to Trash. Try again."; false }
        finally { busy.value = false }
    }

    suspend fun create(topics: List<String> = emptyList()): Pair<String, String>? {
        if (busy.value || !dataReady.value) return null
        busy.value = true
        error.value = null
        return try { journal.createEntry(topics) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error.value = "Could not create note. Try again."; null }
        finally { busy.value = false }
    }

    fun topic(note: JournalNote, name: String, selected: Boolean) {
        if (busy.value || !dataReady.value) return
        busy.value = true
        error.value = null
        viewModelScope.launch {
            try {
                if (selected) journal.addTopic(note.entry.notebookId, name)
                else journal.removeTopic(note.entry.notebookId, name)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { error.value = "Could not save topics. Try again." }
            finally { busy.value = false }
        }
    }
}

@Composable
fun TodayView(
    onOpen: (String, String) -> Unit,
    onLibrary: () -> Unit,
    onPages: (String) -> Unit,
    onTrash: () -> Unit = {},
    viewModel: TodayViewModel = hiltViewModel(),
) {
    val notes by viewModel.notes.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val busy by viewModel.busy.collectAsStateWithLifecycle()
    val dataReady by viewModel.dataReady.collectAsStateWithLifecycle()
    var today by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    var selectedDate by rememberSaveable { mutableStateOf<String?>(null) }
    var topicsView by rememberSaveable { mutableStateOf(false) }
    var selectedTopic by rememberSaveable { mutableStateOf<String?>(null) }
    var editingTopics by rememberSaveable { mutableStateOf<String?>(null) }
    var managingTags by rememberSaveable { mutableStateOf(false) }
    var noteMenu by rememberSaveable { mutableStateOf<String?>(null) }
    var trashTarget by rememberSaveable { mutableStateOf<String?>(null) }
    var renamingNotebook by rememberSaveable { mutableStateOf<String?>(null) }
    var renamingPage by rememberSaveable { mutableStateOf<String?>(null) }
    var expandedNote by rememberSaveable { mutableStateOf<String?>(null) }
    var dateMenu by remember { mutableStateOf(false) }
    var browseMenu by remember { mutableStateOf(false) }
    val previewPages = remember { mutableStateMapOf<String, String>() }
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val automaticTagPreferences = remember(context) { AutomaticTagPreferences(context) }
    val automaticTags by automaticTagPreferences.enabled.collectAsStateWithLifecycle()
    LaunchedEffect(notes, dataReady) {
        if (dataReady) {
            if (notes.none { it.entry.notebookId == trashTarget }) trashTarget = null
            if (notes.none { it.entry.notebookId == noteMenu }) noteMenu = null
        }
    }
    val listState = rememberLazyListState()
    val owner = LocalLifecycleOwner.current
    fun refreshDate() {
        val now = LocalDate.now().toString()
        if (selectedDate == today) selectedDate = now
        today = now
    }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { refreshDate(); delay(60_000) }
        }
    }

    val topics = notes.flatMap { it.entry.topics }.sorted().distinctBy(::asciiLower)
        .sortedWith(String.CASE_INSENSITIVE_ORDER)
    val selectedKey = selectedTopic?.let(::asciiLower)
    val shown = when {
        topicsView && selectedKey != null -> notes.filter { note -> note.entry.topics.any { asciiLower(it) == selectedKey } }
        topicsView -> emptyList()
        else -> notes.filter { it.entry.date != null }
    }.sortedWith(compareByDescending<JournalNote> { it.entry.date }.thenByDescending { it.entry.createdAt })
    var pendingDateJump by remember { mutableStateOf<String?>(null) }
    fun jumpToDate(date: String) {
        selectedDate = date
        pendingDateJump = date
        topicsView = false
    }
    fun createNote() {
        val inherited = selectedTopic?.takeIf { topicsView }?.let(::listOf).orEmpty()
        scope.launch {
            viewModel.create(inherited)?.let { (book, page) ->
                selectedDate = null
                pendingDateJump = null
                topicsView = false
                onOpen(page, book)
            }
        }
    }
    fun open(book: Notebook, selectedPage: String?) {
        val page = selectedPage?.takeIf { it in book.pageIds }
            ?: book.openPageId?.takeIf { it in book.pageIds } ?: book.pageIds.firstOrNull()
        if (page == null) onPages(book.id)
        else onOpen(page, book.id)
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 600.dp
        val (layout, chooseLayout) = rememberBrowserLayout(compact)
        val columns = layout.columnsFor(maxWidth)
        val previewHeight = layout.previewHeight(maxHeight - 150.dp)
        val days = journalDays(shown, columns, expandedNote, { it.entry.date }, { it.entry.notebookId },
            selectedDate.takeUnless { topicsView })
        val datesByKey = days.flatMap { day ->
            listOf(day.key to day.date) + day.rows.map { "row:${it.first().entry.notebookId}" to day.date }
        }.toMap()
        val visibleDate by remember(days, listState) { derivedStateOf {
            listState.layoutInfo.visibleItemsInfo.firstOrNull()?.key?.let { datesByKey[it] }
        } }
        LaunchedEffect(pendingDateJump, days, topicsView) {
            if (topicsView) { pendingDateJump = null; return@LaunchedEffect }
            val target = pendingDateJump ?: return@LaunchedEffect
            val index = days.firstOrNull { it.date == target }?.index ?: return@LaunchedEffect
            listState.scrollToItem(index)
            pendingDateJump = null
        }
        val fontScale = LocalDensity.current.fontScale
        val showIcons = maxWidth >= 376.dp * fontScale
        val short = maxHeight < 480.dp
        Column(Modifier.fillMaxSize().background(Kaleido.Paper)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (topicsView) {
                    Text(selectedTopic?.let { "#$it" } ?: "Tags", modifier = Modifier.weight(1f),
                        fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold, fontSize = 26.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = Kaleido.Ink)
                    TextAction("Manage tags", { managingTags = true })
                } else {
                    val date = LocalDate.parse(visibleDate ?: selectedDate ?: today)
                    val format = if (compact && fontScale > 1.25f) FormatStyle.SHORT else FormatStyle.MEDIUM
                    Row(
                        Modifier.weight(1f).heightIn(min = 48.dp)
                            .semantics(mergeDescendants = true) { contentDescription = "Journal calendar" }
                            .noRippleClickable { dateMenu = true },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (showIcons) Icon(FeatherIcons.Calendar, null, tint = Kaleido.Ink, modifier = Modifier.size(24.dp))
                        Column(Modifier.weight(1f)) {
                            Text("Journal", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold,
                                fontSize = 25.sp, color = Kaleido.Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(date.format(DateTimeFormatter.ofLocalizedDate(format)) + " ▾",
                                color = Kaleido.Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                    if (dateMenu) JournalCalendar(date, LocalDate.parse(today),
                        notes.mapNotNull { it.entry.date }.groupingBy { it }.eachCount(),
                        { chosen -> dateMenu = false; jumpToDate(chosen.toString()) }, { dateMenu = false })
                    BrowserLayoutPicker(layout, chooseLayout, compact)
                }
            }
            if (topicsView && selectedTopic != null) {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextAction("All tags", { selectedTopic = null }, Modifier.weight(1f))
                    BrowserLayoutPicker(layout, chooseLayout, compact)
                }
            }
            error?.let { message -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(message, Modifier.weight(1f), color = Kaleido.Ink)
                if (!dataReady) TextAction("Retry", viewModel::retry)
                else TextAction("Dismiss", { viewModel.error.value = null })
            } }
        }
        RowRule()
        LazyColumn(Modifier.weight(1f).autoEInkAnimationOnScroll(), state = listState, contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (topicsView && selectedTopic == null) {
                items(topics, key = { it }) { topic ->
                    TextAction("#$topic", { selectedTopic = topic; scope.launch { listState.scrollToItem(0) } }, Modifier.fillMaxWidth())
                }
                if (topics.isEmpty()) item { Text("No tags yet", color = Kaleido.Muted) }
            } else {
                days.forEach { day ->
                val date = day.date
                item(key = day.key) {
                    Text(when (date) {
                        today -> "Today"
                        LocalDate.parse(today).minusDays(1).toString() -> "Yesterday"
                        null -> "Library"
                        else -> LocalDate.parse(date).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
                    }, color = Kaleido.Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 6.dp, bottom = 4.dp))
                }
                if (day.rows.isEmpty()) item(key = "empty:$date") { Text("No entries", color = Kaleido.Muted) }
                items(day.rows, key = { row -> "row:${row.first().entry.notebookId}" }) { row ->
                    val rowColumns = if (row.any { it.entry.notebookId == expandedNote }) 1 else columns
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        row.forEach { note ->
                            val title = rememberNotebookTitle(note.notebook)
                            Box(Modifier.weight(1f)) {
                                    Column {
                                        NotebookContentPreview(notebook = note.notebook, previewHeight = previewHeight,
                                            expanded = expandedNote == note.entry.notebookId,
                                            onExpand = { expandedNote = if (expandedNote == note.entry.notebookId) null else note.entry.notebookId },
                                            onEdit = { page -> open(note.notebook, page) },
                                            selectedPageId = previewPages[note.entry.notebookId],
                                            onPageChange = { previewPages[note.entry.notebookId] = it },
                                            onRename = { renamingPage = null; renamingNotebook = note.entry.notebookId },
                                            onRenamePage = { renamingPage = it; renamingNotebook = note.entry.notebookId },
                                            actions = { Box {
                                                Box(Modifier.size(48.dp).then(
                                                    if (busy) Modifier else Modifier.noRippleClickable { noteMenu = note.entry.notebookId }
                                                ), contentAlignment = Alignment.Center) {
                                                    Icon(FeatherIcons.MoreHorizontal, "Note actions for $title", tint = Kaleido.Ink)
                                                }
                                                if (noteMenu == note.entry.notebookId) ActionMenu({ noteMenu = null }) {
                                                    note.notebook.pageIds.singleOrNull()?.let { page ->
                                                        MenuAction("Rename page", {
                                                            noteMenu = null
                                                            renamingPage = page
                                                            renamingNotebook = note.entry.notebookId
                                                        })
                                                    }
                                                    MenuAction("Edit tags", { noteMenu = null; editingTopics = note.entry.notebookId })
                                                    MenuAction("Move to Trash", { noteMenu = null; trashTarget = note.entry.notebookId })
                                                }
                                            } })
                                        if (note.entry.topics.isNotEmpty()) {
                                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                note.entry.topics.forEach { topic ->
                                                    Text("#$topic", color = Kaleido.Ink, fontSize = 15.sp,
                                                        fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.heightIn(min = 48.dp).noRippleClickable {
                                                            topicsView = true
                                                            selectedTopic = topic
                                                            scope.launch { listState.scrollToItem(0) }
                                                        }.padding(horizontal = 6.dp, vertical = 13.dp))
                                                }
                                            }
                                        }
                                    }
                            }
                        }
                        repeat(rowColumns - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
                }
                if (days.isEmpty() && dataReady && error == null) item {
                    Column(Modifier.fillParentMaxWidth().fillParentMaxHeight(.90f).padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        if (!short && !topicsView) JournalIllustration()
                        Text(if (topicsView) "No notes with this tag" else "A fresh page",
                            color = Kaleido.Ink, fontFamily = FontFamily.Serif, fontSize = 24.sp,
                            fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                        if (!short && topicsView) Text("Write a note to add it here.",
                            color = Kaleido.Muted, fontSize = 16.sp, textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }
        RowRule()
        Row(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 680.dp).fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val button = Modifier.weight(1f).heightIn(min = 52.dp)
            TextAction("Today", { jumpToDate(today) }, button, icon = if (showIcons) FeatherIcons.Calendar else null)
            TextAction(if (busy) "…" else "Write", ::createNote, button, filled = true, enabled = !busy && dataReady,
                icon = if (showIcons && !busy) FeatherIcons.Edit2 else null)
            TextAction("Browse", { browseMenu = true }, button, icon = if (showIcons) FeatherIcons.BookOpen else null)
        }
        }
    }
    if (browseMenu) Dialog(onDismissRequest = { browseMenu = false }) {
        Column(Modifier.background(Kaleido.Paper).verticalScroll(rememberScrollState()).padding(18.dp)) {
            val recent by viewModel.recent.collectAsStateWithLifecycle(initialValue = emptyList())
            if (recent.isNotEmpty()) {
                Text("Recently updated", fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Bold, fontSize = 21.sp, color = Kaleido.Ink)
                recent.forEach { (book, edited) ->
                    val title = rememberNotebookTitle(book)
                    val pages = book.pageIds
                    val position = pages.indexOf(book.openPageId).coerceAtLeast(0)
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
                        .semantics(mergeDescendants = true) { contentDescription = "Resume $title" }
                        .noRippleClickable { browseMenu = false; open(book, null) }
                        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(title, color = Kaleido.Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val date = edited.toInstant().atZone(ZoneId.systemDefault())
                                .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))
                            Text(if (pages.size == 1) date else "$date · Page ${position + 1} of ${pages.size}",
                                color = Kaleido.Muted, fontSize = 14.sp)
                        }
                        Icon(FeatherIcons.ChevronRight, null, tint = Kaleido.Ink)
                    }
                }
                RowRule(Modifier.padding(vertical = 8.dp))
            }
            Text("Browse", fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold,
                fontSize = 21.sp, color = Kaleido.Ink)
            MenuAction("Library", { browseMenu = false; onLibrary() })
            MenuAction("Tags", { browseMenu = false; topicsView = true; selectedTopic = null
                scope.launch { listState.scrollToItem(0) } })
            MenuAction("Manage tags", { browseMenu = false; managingTags = true })
            MenuAction("Trash", { browseMenu = false; onTrash() })
            TextAction("Close", { browseMenu = false }, Modifier.fillMaxWidth())
        }
    }
    notes.firstOrNull { it.entry.notebookId == editingTopics }?.let { note ->
        TopicsDialog(note, topics, busy, { name, selected -> viewModel.topic(note, name, selected) },
            { editingTopics = null })
    }
    renamingNotebook?.let { id -> NoteRenameDialog(id, renamingPage, { renamingNotebook = null }) }
    if (managingTags) {
        val catalog by viewModel.tagCatalog.collectAsStateWithLifecycle()
        val ready by viewModel.tagsReady.collectAsStateWithLifecycle()
        TagManagerDialog(catalog, busy, error, automaticTags, {
            viewModel.invalidateAutomaticTags(); automaticTagPreferences.setEnabled(it)
        },
            onRename = { source, destination ->
                viewModel.renameTag(source, destination).also { success ->
                    if (success && selectedTopic?.let(::asciiLower) == asciiLower(source)) selectedTopic = topicName(destination)
                }
            }, onRemove = { source -> viewModel.removeTag(source).also { success ->
                if (success && selectedTopic?.let(::asciiLower) == asciiLower(source)) selectedTopic = null
            } }, onOpen = { topic ->
                managingTags = false; topicsView = true; selectedTopic = topic; scope.launch { listState.scrollToItem(0) }
            }, onDismiss = {
                if (ready && selectedTopic != null && catalog.none { asciiLower(it.name) == asciiLower(selectedTopic!!) }) selectedTopic = null
                managingTags = false
            }, ready = ready, onRetry = viewModel::retryTags)
    }
    notes.firstOrNull { it.entry.notebookId == trashTarget }?.let { note ->
        ShowConfirmationDialog("Move to Trash?", content = {
            Text(com.ethran.notable.ui.components.rememberNotebookTitle(note.notebook) +
                (if (note.notebook.pageIds.size > 1) " and all ${note.notebook.pageIds.size} pages" else "") +
                " can be restored from Trash.")
            error?.let { Text(it) }
        }, onConfirm = { scope.launch { if (viewModel.moveToTrash(note.notebook.id)) trashTarget = null } },
            onCancel = { if (!busy) trashTarget = null }, confirmButtonText = "Move to Trash", confirmEnabled = !busy)
    }
}

@Composable
private fun TopicsDialog(note: JournalNote, topics: List<String>, busy: Boolean,
    onTopic: (String, Boolean) -> Unit, onDismiss: () -> Unit) {
    var adding by remember { mutableStateOf(false) }
    if (adding) NamePromptDialog("New tag", "", { name -> onTopic(name, true); adding = false }, { adding = false })
    else Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.background(Kaleido.Paper).padding(20.dp).heightIn(max = 480.dp)
            .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Tags", fontSize = 20.sp, color = Kaleido.Ink)
            topics.forEach { topic ->
                val checked = note.entry.topics.any { asciiLower(it) == asciiLower(topic) }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(value = checked, enabled = !busy, role = Role.Checkbox) { onTopic(topic, it) },
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, null, enabled = !busy)
                    Text(topic, color = Kaleido.Ink)
                }
            }
            ActionButton("New tag", enabled = !busy) { adding = true }
            ActionButton("Done", onClick = onDismiss)
        }
    }
}

/** A still, high-contrast drawing. No bitmaps or idle refreshes on the empty journal. */
@Composable
private fun JournalIllustration() {
    Canvas(Modifier.padding(bottom = 18.dp).size(166.dp, 112.dp)) {
        scale(size.width / 166f, pivot = Offset.Zero) {
            val pen = Stroke(width = 2.3f, cap = StrokeCap.Round)
            fun line(x: Float, y: Float, end: Float, ink: Boolean = false) {
                drawLine(if (ink) Kaleido.Ink else Kaleido.Edge, Offset(x, y), Offset(end, y),
                    if (ink) 2.2f else 1.35f, StrokeCap.Round)
            }
            val cover = Path().apply {
                moveTo(9f, 20f); lineTo(9f, 94f); lineTo(72f, 94f)
                quadraticTo(79f, 103f, 86f, 94f); lineTo(149f, 94f); lineTo(149f, 20f); close()
            }
            drawPath(cover, Kaleido.Ink)
            for (side in listOf(-1, 1)) {
                val sheet = Path().apply {
                    moveTo(79f, 21f)
                    quadraticTo(79f + 24 * side, 8f, 79f + 64 * side, 14f)
                    lineTo(79f + 64 * side, 87f)
                    quadraticTo(79f + 24 * side, 81f, 79f, 94f)
                    close()
                }
                drawPath(sheet, Kaleido.Canvas)
                drawPath(sheet, Kaleido.Ink, style = pen)
            }
            for (y in 39..71 step 8) { line(25f, y.toFloat(), 67f); line(91f, y.toFloat(), 133f) }
            line(25f, 30f, 52f, true)
            drawPath(Path().apply {
                moveTo(61f, 14f); lineTo(70f, 16f); lineTo(70f, 35f); lineTo(65f, 30f); lineTo(61f, 33f); close()
            }, Kaleido.Red)
            val nib = Path().apply {
                moveTo(104f, 64f); lineTo(109f, 49f); lineTo(149f, 4f)
                quadraticTo(154f, 0f, 159f, 8f); lineTo(118f, 55f); close()
            }
            drawPath(nib, Kaleido.Canvas)
            drawPath(nib, Kaleido.Ink, style = pen)
            drawLine(Kaleido.Ink, Offset(116f, 48f), Offset(153f, 6f), 6f)
            drawLine(Kaleido.Ink, Offset(105f, 63f), Offset(110f, 57f), 3f)
        }
    }
}
