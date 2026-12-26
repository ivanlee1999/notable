package com.ethran.notable.ui

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import java.io.File
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.core.app.ApplicationProvider
import com.ethran.notable.data.AppRepository
import com.ethran.notable.data.JournalEntry
import com.ethran.notable.data.JournalRepository
import com.ethran.notable.data.db.Folder
import com.ethran.notable.data.db.Notebook
import com.ethran.notable.data.db.NotebookLastEdited
import com.ethran.notable.testing.ComposeUiSupportRule
import com.ethran.notable.ui.theme.InkaTheme
import com.ethran.notable.ui.views.TodayView
import com.ethran.notable.ui.views.TodayViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.Date

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class TodayViewTest {
    private val compose = createComposeRule()
    @get:Rule val composeGate = ComposeUiSupportRule(compose)
    private val journal = mockk<JournalRepository>()
    private val app = mockk<AppRepository>(relaxed = true)
    private val entries = MutableStateFlow<List<JournalEntry>>(emptyList())
    private val books = MutableStateFlow<List<Notebook>>(emptyList())
    private val edits = MutableStateFlow<List<NotebookLastEdited>>(emptyList())
    private val folders = MutableStateFlow<List<Folder>>(emptyList())
    private var opened: Pair<String, String>? = null
    private var trashOpened = false

    @Before
    @After
    fun resetBrowserLayout() {
        ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("note_browser", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun show() {
        every { journal.entries } returns entries
        every { app.bookRepository.getAllFlow() } returns books
        every { app.folderRepository.getAllFlow() } returns folders
        every { app.pageRepository.lastEditedByNotebookFlow() } returns edits
        content(TodayViewModel(journal, app, mockk(relaxed = true)))
    }

    private fun content(model: TodayViewModel) {
        compose.setContent {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                InkaTheme {
                    TodayView(onOpen = { page, book -> opened = page to book },
                        onLibrary = {}, onPages = {}, onTrash = { trashOpened = true }, viewModel = model)
                }
            }
        }
    }

    @Test
    fun selectedPreviewPageSurvivesLazyRowExpansionAndDensityChanges() {
        val today = LocalDate.now().toString()
        entries.value = listOf(JournalEntry("first", today, 1), JournalEntry("second", today, 2))
        books.value = entries.value.map { Notebook(id = it.notebookId, title = it.notebookId,
            pageIds = listOf("${it.notebookId}-p1", "${it.notebookId}-p2")) }
        show()
        fun layout(label: String) {
            compose.onNodeWithContentDescription("Preview size").performClick()
            compose.onNode(hasText(label, substring = true) and hasAnyAncestor(isPopup())).performClick()
        }
        layout("2 × 2 · Large")
        compose.onNodeWithContentDescription("Preview pages of first").performClick()
        compose.onNodeWithText("Next page").performClick()
        compose.onNodeWithText("2/2 ▾").assertExists()
        compose.onNodeWithContentDescription("Expand first in place").performClick()
        compose.onNodeWithContentDescription("Collapse first").assertExists()
        layout("Reading feed")
        layout("2 × 3 · Medium")
        compose.onNodeWithContentDescription("Collapse first").performScrollTo().performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("first"))
        compose.onNodeWithText("2/2 ▾").assertExists()
        assertEquals(null, opened)
        compose.onNodeWithContentDescription("Edit first").performScrollTo().performClick()
        assertEquals("first-p2" to "first", opened)
    }

    @Test
    fun browsingAndExpandingDoesNotOpenTheEditorUntilEditIsTapped() {
        val today = LocalDate.now().toString()
        entries.value = (0..11).map { JournalEntry("entry-$it", today, it.toLong()) }
        books.value = entries.value.map { Notebook(id = it.notebookId, title = it.notebookId,
            pageIds = listOf("${it.notebookId}-page")) }
        show()
        compose.onNodeWithContentDescription("Preview size").performClick()
        compose.onNode(hasText("Reading feed", substring = true) and hasAnyAncestor(isPopup())).performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("entry-0"))
        assertEquals(null, opened)
        compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription("Expand entry-0 in place"))
        compose.onNodeWithContentDescription("Expand entry-0 in place").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription("Collapse entry-0"))
        compose.onNodeWithContentDescription("Collapse entry-0").assertIsDisplayed()
        compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription("Edit entry-0"))
        compose.waitForIdle()
        assertEquals(null, opened)
        compose.onNodeWithContentDescription("Edit entry-0").assertIsDisplayed().performClick()
        assertEquals("entry-0-page" to "entry-0", opened)
        coVerify(exactly = 0) { journal.createEntry(any()) }
    }

    @Test
    fun syncedTopicSpellingsShareOneTopicAcrossNotes() {
        val today = LocalDate.now().toString()
        entries.value = listOf(
            JournalEntry("first", today, 1, listOf("Product")),
            JournalEntry("second", today, 2, listOf("product")),
        )
        books.value = entries.value.map { Notebook(id = it.notebookId, title = it.notebookId,
            pageIds = listOf("${it.notebookId}-page")) }
        show()
        compose.onNodeWithText("Browse").performClick()
        compose.onNodeWithText("Tags").performClick()
        compose.onAllNodesWithText("#Product").assertCountEquals(1)
        compose.onNodeWithText("#product").assertDoesNotExist()
        compose.onNodeWithText("#Product").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("first"))
        compose.onNodeWithText("first").assertIsDisplayed()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("second"))
        compose.onNodeWithText("second").assertIsDisplayed()
    }

    @Test
    fun successfulCreationRetryClearsThePreviousError() {
        var attempts = 0
        coEvery { journal.createEntry(any()) } answers {
            if (attempts++ == 0) error("Save failed")
            "new-book" to "new-page"
        }
        show()
        compose.onNodeWithText("Write").performClick()
        compose.onNodeWithText("Could not create note. Try again.").assertExists()
        compose.onNodeWithText("Write").performClick()
        compose.waitUntil { opened != null }
        compose.onNodeWithText("Could not create note. Try again.").assertDoesNotExist()
    }

    @Test
    fun recentEntriesUseUpdatedTimeAndResumeTheStoredPageWithoutWriting() {
        val today = LocalDate.now().toString()
        entries.value = (1..5).map { JournalEntry("book-$it", today, it.toLong()) }
        books.value = (1..5).map {
            Notebook(id = "book-$it", title = "Note $it", updatedAt = Date((6L - it) * 1000),
                openPageId = if (it == 2) "deleted" else "second-$it", pageIds = listOf("first-$it", "second-$it"))
        }
        edits.value = listOf(NotebookLastEdited("book-5", Date(9000)))
        show()
        compose.onNodeWithText("Browse").performClick()
        compose.onNodeWithContentDescription("Resume Note 4").assertDoesNotExist()
        compose.onNodeWithContentDescription("Resume Note 3").assertDoesNotExist()
        compose.onNodeWithContentDescription("Resume Note 5").assertExists()
        compose.onNodeWithContentDescription("Resume Note 2").performClick()
        assertEquals("first-2" to "book-2", opened)
        compose.onNodeWithText("Browse").performClick()
        compose.onNodeWithContentDescription("Resume Note 1").performClick()
        assertEquals("second-1" to "book-1", opened)
        coVerify(exactly = 0) { journal.createEntry(any(), any()) }
    }

    @Test
    fun singlePageOffersRenameAndTagsWithoutPager() {
        entries.value = listOf(JournalEntry("book", LocalDate.now().toString(), 1))
        books.value = listOf(Notebook(id = "book", title = "Solo", openPageId = "deleted",
            pageIds = listOf("kept")))
        show()
        compose.onNodeWithText("1/1 ▾").assertDoesNotExist()
        compose.onNodeWithText("+ Tag").assertDoesNotExist()
        compose.onNodeWithContentDescription("Note actions for Solo").performClick()
        compose.onNodeWithText("Rename page").assertIsDisplayed()
        compose.onNodeWithText("Edit tags").assertIsDisplayed()
    }

    @Test
    fun openingTodayCreatesNothingAndNewNoteOpensItsEditor() {
        coEvery { journal.createEntry(any()) } returns ("new-book" to "new-page")
        show()
        compose.onNodeWithText("Write").assertIsEnabled()
        coVerify(exactly = 0) { journal.createEntry(any()) }
        compose.onNodeWithText("Write").performClick()
        compose.waitUntil { opened != null }
        assertEquals("new-page" to "new-book", opened)
        coVerify(exactly = 1) { journal.createEntry(emptyList()) }
    }

    @Test
    fun dayContainsIndependentNotesAndTopicShowsNotesAcrossDays() {
        val today = LocalDate.now().toString()
        entries.value = listOf(
            JournalEntry("first", today, 1, listOf("Product")),
            JournalEntry("second", today, 2),
            JournalEntry("old", LocalDate.now().minusDays(1).toString(), 0, listOf("Product")),
        )
        books.value = entries.value.map { Notebook(id = it.notebookId, title = it.notebookId,
            pageIds = listOf("${it.notebookId}-page")) }
        coEvery { journal.createEntry(any()) } returns ("new" to "new-page")
        show()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("first"))
        compose.onNodeWithText("first").assertIsDisplayed()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("second"))
        compose.onNodeWithText("second").assertIsDisplayed()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("old"))
        compose.onNodeWithText("old").assertIsDisplayed()
        compose.onNodeWithText("Browse").performClick()
        compose.onNodeWithText("Tags").performClick()
        compose.onNodeWithText("#Product").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("old"))
        compose.onNodeWithText("old").assertIsDisplayed()
        compose.onNodeWithText("second").assertDoesNotExist()
        compose.onNodeWithText("Write").performClick()
        compose.waitUntil { opened != null }
        coVerify(exactly = 1) { journal.createEntry(listOf("Product")) }
    }

    @Test
    fun failedMetadataLoadBlocksCreationUntilSuccessfulRetry() {
        var fail = true
        every { journal.entries } returns flow {
            if (fail) error("Unreadable metadata")
            emit(emptyList())
        }
        every { app.bookRepository.getAllFlow() } returns books
        every { app.folderRepository.getAllFlow() } returns folders
        content(TodayViewModel(journal, app, mockk(relaxed = true)))
        compose.onNodeWithText("Could not load notes.").assertExists()
        compose.onNodeWithText("Write").assertIsNotEnabled()
        compose.onNodeWithText("Dismiss").assertDoesNotExist()
        compose.runOnIdle { fail = false }
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("Write").assertIsEnabled()
        compose.onNodeWithText("Could not load notes.").assertDoesNotExist()
    }

    @Test
    fun topicPickerRemovesOnlyTheSelectedMembership() {
        val entry = JournalEntry("book", LocalDate.now().toString(), 1, listOf("Product", "Alex"))
        entries.value = listOf(entry)
        books.value = listOf(Notebook(id = "book", title = "Meeting", pageIds = listOf("page")))
        coEvery { journal.removeTopic("book", "Product") } coAnswers {
            entries.value = listOf(entry.copy(topics = listOf("Alex")))
        }
        show()
        compose.onNodeWithText("+ Tag").assertDoesNotExist()
        compose.onNodeWithContentDescription("Note actions for Meeting").performClick()
        compose.onNodeWithText("Edit tags").performClick()
        compose.onNodeWithText("Product").performClick()
        coVerify(exactly = 1) { journal.removeTopic("book", "Product") }
        compose.onNodeWithText("Done").performClick()
        compose.onNodeWithText("#Product").assertDoesNotExist()
        compose.onNodeWithText("#Alex").assertExists()
    }

    @Test
    fun calendarJumpsWithinTheStreamAndKeepsNeighboringDays() {
        val today = LocalDate.now().toString()
        entries.value = listOf(JournalEntry("today", today, 2),
            JournalEntry("older", LocalDate.now().minusDays(1).toString(), 1))
        books.value = entries.value.map { Notebook(id = it.notebookId, title = it.notebookId,
            pageIds = listOf("${it.notebookId}-page")) }
        show()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("older"))
        compose.onNodeWithText("older").assertIsDisplayed()
        compose.onNodeWithContentDescription("Journal calendar").performClick()
        compose.onNodeWithContentDescription("${LocalDate.now().minusDays(1)}, 1 entry").assertExists()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val proof = File(context.getExternalFilesDir(null), "ui-review/journal-calendar.png")
        proof.parentFile?.mkdirs()
        proof.outputStream().use { compose.onNode(isDialog()).captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
        compose.onNode(hasText("Today") and hasAnyAncestor(isDialog())).performClick()
        compose.onNodeWithText("today").assertIsDisplayed()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("older"))
        compose.onNodeWithText("older").assertIsDisplayed()
        coVerify(exactly = 0) { journal.createEntry(any(), any()) }
    }

    @Test fun choosingAnEmptyCalendarDayCreatesNoEntryAndDoesNotHideExistingNotes() {
        val date = LocalDate.now()
        entries.value = listOf(JournalEntry("today", date.toString(), 1))
        books.value = listOf(Notebook(id = "today", title = "Existing note", pageIds = listOf("page")))
        show()
        compose.onNodeWithContentDescription("Journal calendar").performClick()
        val empty = date.withDayOfMonth(if (date.dayOfMonth == 1) 2 else 1)
        compose.onNodeWithContentDescription("$empty, 0 entries").performClick()
        compose.onNodeWithText("No entries").assertIsDisplayed()
        compose.onNode(hasText("Today") and hasClickAction()).performClick()
        compose.onNodeWithText("Existing note").assertIsDisplayed()
        coVerify(exactly = 0) { journal.createEntry(any(), any()) }
    }

    @Test
    fun folderTrashHidesNotesButMissingParentsDoNotHideInk() {
        val today = LocalDate.now().toString()
        entries.value = listOf(JournalEntry("trashed", today, 1), JournalEntry("orphan", today, 2))
        books.value = listOf(
            Notebook(id = "trashed", title = "Trashed entry", parentFolderId = "child"),
            Notebook(id = "orphan", title = "Orphan entry", parentFolderId = "missing"),
        )
        folders.value = listOf(
            Folder(id = "child", parentFolderId = "trash"),
            Folder(id = "trash", deletedAt = Date()),
        )
        show()
        compose.onNodeWithText("Trashed entry").assertDoesNotExist()
        compose.onNodeWithText("Orphan entry").assertExists()
        compose.runOnIdle { folders.value = folders.value.map { it.copy(deletedAt = null) } }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Trashed entry"))
        compose.onNodeWithText("Trashed entry").assertIsDisplayed()
    }

    @Test
    fun noteMenuConfirmsRecoverableTrashAndExposesTheRestorationRoute() {
        entries.value = listOf(JournalEntry("trash-me", LocalDate.now().toString(), 1, listOf("Work")))
        books.value = listOf(Notebook(id = "trash-me", title = "Trash me", pageIds = listOf("page")))
        coEvery { app.trashRepository.trashNotebook("trash-me") } answers {
            books.value = emptyList(); listOf("notebook:trash-me")
        }
        show()
        compose.onNodeWithContentDescription("Note actions for Trash me").performClick()
        compose.onNodeWithText("Edit tags").assertExists()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val directory = File(context.getExternalFilesDir(null), "ui-review").apply { mkdirs() }
        compose.onNode(isPopup()).captureToImage().asAndroidBitmap().let { bitmap ->
            File(directory, "timeline-note-menu.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
        compose.onNodeWithText("Move to Trash").performClick()
        compose.onNodeWithText("Trash me can be restored from Trash.").assertExists()
        coVerify(exactly = 0) { app.trashRepository.trashNotebook(any()) }
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Trash me").assertExists()
        compose.onNodeWithContentDescription("Note actions for Trash me").performClick()
        compose.onNodeWithText("Move to Trash").performClick()
        compose.onNodeWithText("Move to Trash", substring = false).performClick()
        compose.waitUntil(5_000) { books.value.isEmpty() }
        compose.onNodeWithText("Trash me").assertDoesNotExist()
        coVerify(exactly = 1) { app.trashRepository.trashNotebook("trash-me") }
        compose.onNodeWithText("Browse").performClick()
        compose.onNodeWithText("Trash", substring = false).performClick()
        compose.runOnIdle { assertEquals(true, trashOpened) }
    }

    @Test
    fun failedTrashKeepsTheNoteAndCanBeRetriedFromTheConfirmation() {
        entries.value = listOf(JournalEntry("kept", LocalDate.now().toString(), 1))
        books.value = listOf(Notebook(id = "kept", title = "Keep me", pageIds = listOf("page")))
        coEvery { app.trashRepository.trashNotebook("kept") } throws java.io.IOException("disk unavailable")
        show()
        compose.onNodeWithContentDescription("Note actions for Keep me").performClick()
        compose.onNodeWithText("Move to Trash").performClick()
        compose.onNodeWithText("Move to Trash", substring = false).performClick()
        compose.waitUntil(5_000) { runCatching {
            compose.onAllNodesWithText("Could not move this note to Trash. Try again.").assertCountEquals(2); true
        }.getOrDefault(false) }
        assertEquals(1, books.value.size)
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Keep me").assertExists()
    }
}
