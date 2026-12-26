package com.ethran.notable.editor

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.snapshotFlow
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ethran.notable.data.AppRepository
import com.ethran.notable.data.PageDataManager
import com.ethran.notable.data.copyImageToDatabase
import com.ethran.notable.data.datastore.EditorSettingCacheManager
import com.ethran.notable.data.datastore.GlobalAppSettings
import com.ethran.notable.data.db.Notebook
import com.ethran.notable.data.db.getPageIndex
import com.ethran.notable.data.db.getParentFolder
import com.ethran.notable.data.model.BackgroundType
import com.ethran.notable.data.model.TemplatePlacement
import com.ethran.notable.di.ApplicationScope
import com.ethran.notable.editor.EditorViewModel.Companion.DEFAULT_PEN_SETTINGS
import com.ethran.notable.editor.canvas.CanvasEventBus
import com.ethran.notable.editor.canvas.TextBoxEdit
import com.ethran.notable.editor.state.ClipboardStore
import com.ethran.notable.editor.state.History
import com.ethran.notable.editor.state.Mode
import com.ethran.notable.editor.state.TextEditState
import com.ethran.notable.editor.state.SelectionState
import com.ethran.notable.editor.state.Shape
import com.ethran.notable.editor.ui.toolbar.model.NibWidth
import com.ethran.notable.editor.ui.toolbar.model.ToolbarPen
import com.ethran.notable.editor.utils.DeviceCompat
import com.ethran.notable.editor.utils.Eraser
import com.ethran.notable.editor.utils.Pen
import com.ethran.notable.editor.utils.PenSetting
import com.ethran.notable.io.ExportEngine
import com.ethran.notable.io.ExportFormat
import com.ethran.notable.io.ExportTarget
import com.ethran.notable.sync.SyncClock
import com.ethran.notable.sync.SyncOrchestrator
import com.ethran.notable.sync.couch.CouchDocId
import com.ethran.notable.sync.couch.CouchSyncHost
import com.ethran.notable.utils.AppResult
import com.ethran.notable.ui.SnackConf
import com.ethran.notable.ui.SnackDispatcher
import com.ethran.notable.sync.DEFAULT_DEVICE_ID
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import io.shipbook.shipbooksdk.Log
import io.shipbook.shipbooksdk.ShipBook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

private val log = ShipBook.getLogger("EditorViewModel")

// --------------------------------------------------------
// 1. UI STATE
// --------------------------------------------------------

/**
 * Flat toolbar/editor UI state exposed to Compose.
 * Also used as `EditorUiState` via typealias for backward compatibility.
 */
data class ToolbarUiState(
    // Document info
    // Null until the page has loaded — every page belongs to a notebook, so these are "not
    // known yet", never "there isn't one".
    val notebookId: String? = null,
    val pageId: String? = null,
    /** The open notebook's name, for the editor's title bar. */
    val notebookTitle: String? = null,
    val pageTitle: String? = null,
    val pageNumberInfo: String = "1/1",
    val currentPageNumber: Int = 0,

    // Background
    val backgroundType: String = "native",
    val backgroundPath: String = "blank",
    val backgroundPageNumber: Int = 0,

    // Toolbar visibility & menus
    // Focus is temporary. Keep the chosen dock/collapse state in the normal settings cache.
    val isToolbarOpen: Boolean = true,
    val isWritingFocus: Boolean = false,
    val isMenuOpen: Boolean = false,
    val isStrokeSelectionOpen: Boolean = false,
    val isBackgroundSelectorModalOpen: Boolean = false,
    val showResetView: Boolean = false,

    // Canvas / drawing
    val mode: Mode = Mode.Draw,
    /** Base type of the active pen preset — what strokes persist and renderers key on. */
    val pen: Pen = Pen.BALLPEN,
    /** The active [ToolbarPen] preset; identifies the pen button (two ballpen presets
     * differ only here). */
    val penPresetId: String = ToolbarPen.DEFAULT_PENS.first().id,
    val eraser: Eraser = Eraser.PEN,
    /** Which shape the SHAPE tool draws. Only read while [mode] is [Mode.Line]. */
    val shape: Shape = Shape.LINE,
    /** Color/size per pen preset, keyed by preset id — a projection of
     * AppSettings.toolbarPens kept in sync by the ViewModel (the preset is the source
     * of truth). */
    val penSettings: Map<String, PenSetting> = DEFAULT_PEN_SETTINGS,
    val isSelectionActive: Boolean = false,
    /** A text box is open and the keyboard is up. */
    val isTextEditing: Boolean = false,
    val isTopicPickerOpen: Boolean = false,
    val isFlowTextOpen: Boolean = false,
    val isToolOptionsOpen: Boolean = false,
    val hasClipboard: Boolean = false,
    val isDrawing: Boolean = true,
    val isQuickNavOpen: Boolean = false,
) {
    /** The active preset's setting — what the drawing pipeline draws with. The fallback
     * only triggers if the active preset was deleted mid-session. */
    val activePenSetting: PenSetting
        get() = penSettings[penPresetId] ?: PenSetting(5f, android.graphics.Color.BLACK)

    val showsEditorChrome: Boolean get() = isToolbarOpen && !isWritingFocus

    val isDrawingAllowed: Boolean
        get() = !isSelectionActive && !isTextEditing && !isTopicPickerOpen && !isFlowTextOpen && !isToolOptionsOpen &&
                !(isMenuOpen || isStrokeSelectionOpen || isBackgroundSelectorModalOpen)
                && !isQuickNavOpen
}


// --------------------------------------------------------
// 2. USER ACTIONS (Intents)
// --------------------------------------------------------

sealed class ToolbarAction {
    data class UpdateToolOptionsOpen(val isOpen: Boolean) : ToolbarAction()
    object ToggleToolbar : ToolbarAction()
    data class SetWritingFocus(val enabled: Boolean) : ToolbarAction()
    data class ChangeMode(val mode: Mode) : ToolbarAction()
    data class ChangePen(val presetId: String) : ToolbarAction()
    data class ChangePenSetting(val presetId: String, val setting: PenSetting) : ToolbarAction()
    data class ChangeEraser(val eraser: Eraser) : ToolbarAction()

    /** How broad the eraser is — a [NibWidth] step, persisted like a pen's size is. */
    data class ChangeEraserWidth(val width: NibWidth) : ToolbarAction()

    /** Picks the shape *and* selects the shape tool: choosing a shape means "draw that". */
    data class ChangeShape(val shape: Shape) : ToolbarAction()
    object ToggleMenu : ToolbarAction()
    data class ToggleEraserManu(val isOpen: Boolean) : ToolbarAction()
    data class ToggleBackgroundSelector(val isOpen: Boolean) : ToolbarAction()
    data class ToggleScribbleToErase(val enabled: Boolean) : ToolbarAction()

    /**
     * Pins or releases the writing surface. Lives on the menu as well as in Settings because
     * the moment it is wanted is mid-page, and walking to Settings to stop the page moving
     * costs two full refreshes of the thing you were trying to hold still.
     */
    data class ToggleCanvasLock(val locked: Boolean) : ToolbarAction()

    object Undo : ToolbarAction()
    object Redo : ToolbarAction()
    object Paste : ToolbarAction()
    object ResetView : ToolbarAction()
    object ClearAllStrokes : ToolbarAction()

    data class ImagePicked(val uri: Uri) : ToolbarAction()
    data class ExportPage(val format: ExportFormat) : ToolbarAction()
    data class ExportBook(val format: ExportFormat) : ToolbarAction()
    data class BackgroundChanged(
        val type: String,
        val path: String?,
        val placement: TemplatePlacement = TemplatePlacement.CURRENT_PAGE,
    ) : ToolbarAction()

    object NavigateToLibrary : ToolbarAction()
    object NavigateToBugReport : ToolbarAction()
    object NavigateToPages : ToolbarAction()
    object OpenQuickNav : ToolbarAction()
    object NavigateToHome : ToolbarAction()

    object CloseAllMenus : ToolbarAction()
    data class UpdateQuickNavOpen(val isOpen: Boolean) : ToolbarAction()
}


// --------------------------------------------------------
// 3. CANVAS COMMANDS (Imperative drawing actions)
// --------------------------------------------------------

sealed class CanvasCommand {
    object Undo : CanvasCommand()
    object Redo : CanvasCommand()
    object Paste : CanvasCommand()
    object ResetView : CanvasCommand()
    object ClearAllStrokes : CanvasCommand()
    object RefreshCanvas : CanvasCommand()
    data class CopyImageToCanvas(val uri: Uri) : CanvasCommand()
}

// --------------------------------------------------------
// 4. UI EVENTS (Navigation, Snackbars)
// --------------------------------------------------------

sealed class EditorUiEvent {
    data class NavigateToLibrary(val folderId: String?) : EditorUiEvent()
    data class NavigateToPages(val bookId: String) : EditorUiEvent()
    object OpenQuickNav : EditorUiEvent()
    object NavigateToBugReport : EditorUiEvent()
}

// --------------------------------------------------------
// 5. VIEW MODEL
// --------------------------------------------------------

@HiltViewModel
class EditorViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    val appRepository: AppRepository,
    private val editorSettingCacheManager: EditorSettingCacheManager,
    private val exportEngine: ExportEngine,
    val pageDataManager: PageDataManager,
    private val syncOrchestrator: SyncOrchestrator,
    private val couchSyncHost: CouchSyncHost,
    val snackDispatcher: SnackDispatcher,
    private val historyFactory: History.Factory,
    @param:ApplicationScope private val appScope: CoroutineScope
) : ViewModel() {
    // ---- Toolbar / UI State (single flat flow) ----
    private val _toolbarState = MutableStateFlow(ToolbarUiState())
    val toolbarState: StateFlow<ToolbarUiState> = _toolbarState.asStateFlow()

    init {
        viewModelScope.launch {
            ClipboardStore.content.collect { setHasClipboard(it != null) }
        }
        // The pen presets in AppSettings are the source of truth for per-pen color/size;
        // mirror them into ToolbarUiState.penSettings so the (non-Compose) drawing
        // pipeline sees changes from any writer — StrokeMenu here, or the settings
        // editor (step 6) while an editor is open. If the active preset was deleted,
        // reselect the first surviving one: without this, drawing would continue with
        // the stale base type and a hardcoded fallback setting, and no button would
        // read selected.
        viewModelScope.launch {
            snapshotFlow { GlobalAppSettings.current.toolbarPens }
                .collect { pens ->
                    _toolbarState.update { state ->
                        val active = pens.find { it.id == state.penPresetId }
                            ?: pens.firstOrNull()
                        state.copy(
                            penSettings = pens.associate { it.id to it.setting() },
                            pen = active?.pen ?: state.pen,
                            penPresetId = active?.id ?: state.penPresetId,
                        )
                    }
                }
        }
    }

    // ---- One-Time Events (Channels) ----
    private val uiEventChannel = Channel<EditorUiEvent>(Channel.BUFFERED)
    val uiEvents = uiEventChannel.receiveAsFlow()

    private val canvasCommandChannel = Channel<CanvasCommand>(Channel.BUFFERED)
    val canvasCommands = canvasCommandChannel.receiveAsFlow()

    // ---- Internal document context ----
    private var bookId: String? = null
    private val currentPageId: String get() = _toolbarState.value.pageId.orEmpty()

    // ---- Init guard ----
    private val didInitSettings = AtomicBoolean(false)

    // ---- Selection state (kept for drawing logic compatibility) ----
    val selectionState = SelectionState()

    /**
     * The open text box, if any. Beside [selectionState] and for the same reason: both are modal
     * interactions over the page that the canvas has to know about.
     */
    val textEditState = TextEditState()

    // --------------------------------------------------------
    // Initialization from persisted settings
    // --------------------------------------------------------

    /**
     * Restores editor settings from the persisted cache.
     * Idempotent: only applies settings on first call; subsequent calls are no-ops.
     */
    fun initFromPersistedSettings() {
        if (!didInitSettings.compareAndSet(false, true)) return
        val settings = editorSettingCacheManager.getEditorSettings()
        val pens = GlobalAppSettings.current.toolbarPens
        // Restore the last-used preset; fall back to the first preset if it was deleted
        // (or the cache predates presets and was discarded by its version gate).
        val preset = pens.find { it.id == settings?.penPresetId } ?: pens.firstOrNull()
        _toolbarState.update {
            it.copy(
                mode = settings?.mode ?: Mode.Draw,
                pen = preset?.pen ?: Pen.BALLPEN,
                penPresetId = preset?.id ?: it.penPresetId,
                eraser = settings?.eraser ?: Eraser.PEN,
                shape = settings?.shape ?: Shape.LINE,
                isToolbarOpen = settings?.isToolbarOpen ?: true,
                penSettings = pens.associate { p -> p.id to p.setting() }
                    .ifEmpty { DEFAULT_PEN_SETTINGS }
            )
        }
    }

    /**
     * Called when the EditorView is being disposed.
     * Performs cleanup, exports linked files, and triggers auto-sync.
     */
    fun onDispose(page: PageView) {
        // 1. Finish selection operation
        selectionState.applySelectionDisplace(page)
        bookId?.let { bookId ->
            exportEngine.exportToLinkedFileAsync(bookId)
        }

        // 3. Cleanup page resources
        page.disposeOldPage()

        // 4. Sync-on-close. syncFromPageId honors the "Sync when closing notes" setting. Run on the
        //    application scope so it survives this view's teardown. Downloading here is safe: the
        //    editor is closing, so nothing will overwrite a newer remote copy (P18).
        val closingPageId = currentPageId
        appScope.launch { syncOrchestrator.syncFromPageId(closingPageId) }
    }

    fun createHistory(page: PageView): History = historyFactory.create(page)

    // --------------------------------------------------------
    // Toolbar Action Dispatch
    // --------------------------------------------------------

    fun onToolbarAction(action: ToolbarAction) {
        log.v("onToolbarAction: $action")
        when (action) {
            is ToolbarAction.UpdateToolOptionsOpen -> {
                _toolbarState.update { it.copy(isToolOptionsOpen = action.isOpen) }
                updateDrawingState()
            }
            is ToolbarAction.SetWritingFocus -> {
                _toolbarState.update { it.copy(isWritingFocus = action.enabled, isMenuOpen = false) }
                updateDrawingState()
            }
            is ToolbarAction.ToggleToolbar -> {
                // The configured toolbar gesture also restores the tools while focused.
                if (_toolbarState.value.isWritingFocus) {
                    _toolbarState.update { it.copy(isWritingFocus = false) }
                } else {
                    _toolbarState.update { it.copy(isToolbarOpen = !it.isToolbarOpen) }
                    saveToolbarState()
                }
                updateDrawingState()
            }

            is ToolbarAction.ChangeMode -> {
                // Leaving the text tool with a box still open would leave a field floating over a
                // page the pen is about to draw on again. The commit is the control tower's — it
                // is the one holding the page — so this only asks for it.
                if (action.mode != Mode.Text && textEditState.isActive) {
                    CanvasEventBus.textBoxEditRequested.tryEmit(TextBoxEdit.CommitOpen)
                }
                if (action.mode == Mode.Text) loadTextDeviceId()
                _toolbarState.update { it.copy(mode = action.mode) }
                updateDrawingState()
                saveToolbarState()
            }

            is ToolbarAction.ChangePen -> handlePenChange(action.presetId)
            is ToolbarAction.ChangePenSetting ->
                handlePenSettingChange(action.presetId, action.setting)
            is ToolbarAction.ChangeEraser -> handleEraserChange(action.eraser)
            is ToolbarAction.ChangeEraserWidth -> handleEraserWidthChange(action.width)
            is ToolbarAction.ChangeShape -> handleShapeChange(action.shape)
            is ToolbarAction.ToggleMenu -> {
                _toolbarState.update { it.copy(isMenuOpen = !it.isMenuOpen) }
//                updateDrawingState() // on focus change is doing this
            }

            is ToolbarAction.ToggleEraserManu -> {
                _toolbarState.update { it.copy(isStrokeSelectionOpen = action.isOpen) }
//                updateDrawingState() // on focus change is doing this
            }

            is ToolbarAction.ToggleBackgroundSelector -> {
                _toolbarState.update { it.copy(isBackgroundSelectorModalOpen = action.isOpen) }
//                updateDrawingState() // on focus change is doing this
            }

            is ToolbarAction.ToggleScribbleToErase -> updateScribbleToErase(action.enabled)
            is ToolbarAction.ToggleCanvasLock -> updateCanvasLocked(action.locked)
            is ToolbarAction.ImagePicked -> handleImagePicked(action.uri)
            is ToolbarAction.ExportPage -> handleExport(
                ExportTarget.Page(currentPageId),
                action.format
            )

            is ToolbarAction.ExportBook -> {
                bookId?.let { handleExport(ExportTarget.Book(it), action.format) }
            }

            is ToolbarAction.BackgroundChanged ->
                handleBackgroundChange(action.type, action.path, action.placement)

            ToolbarAction.Undo -> sendCanvasCommand(CanvasCommand.Undo)
            ToolbarAction.Redo -> sendCanvasCommand(CanvasCommand.Redo)
            ToolbarAction.Paste -> sendCanvasCommand(CanvasCommand.Paste)
            ToolbarAction.ResetView -> sendCanvasCommand(CanvasCommand.ResetView)
            ToolbarAction.ClearAllStrokes -> sendCanvasCommand(CanvasCommand.ClearAllStrokes)

            ToolbarAction.NavigateToLibrary -> handleNavigateToLibrary()
            ToolbarAction.NavigateToBugReport -> sendUiEvent(EditorUiEvent.NavigateToBugReport)
            ToolbarAction.NavigateToPages -> handleNavigateToPages()
            ToolbarAction.OpenQuickNav -> sendUiEvent(EditorUiEvent.OpenQuickNav)
            ToolbarAction.NavigateToHome -> sendUiEvent(EditorUiEvent.NavigateToLibrary(null))

            ToolbarAction.CloseAllMenus -> handleCloseAllMenus()
            is ToolbarAction.UpdateQuickNavOpen -> {
                _toolbarState.update { it.copy(isQuickNavOpen = action.isOpen) }
                updateDrawingState()
            }
        }
    }

    // --------------------------------------------------------
    // Toolbar Action Handlers (private)
    // --------------------------------------------------------

    private fun handlePenChange(presetId: String) {
        val preset = GlobalAppSettings.current.toolbarPens.find { it.id == presetId } ?: return
        val state = _toolbarState.value
        if (state.mode == Mode.Draw && state.penPresetId == presetId) {
            _toolbarState.update { it.copy(isStrokeSelectionOpen = true) }
        } else {
            _toolbarState.update {
                it.copy(pen = preset.pen, penPresetId = presetId, mode = Mode.Draw)
            }
            saveToolbarState()
        }
        updateDrawingState()
        viewModelScope.launch {
            CanvasEventBus.refreshUi.emit(Unit)
        }
    }

    private fun handleEraserChange(eraser: Eraser) {
        _toolbarState.update { it.copy(eraser = eraser) }
        updateDrawingState()
        saveToolbarState()
    }

    /**
     * Picking a shape also picks the shape tool.
     *
     * The alternative — set the shape and leave the mode alone — means choosing "Rectangle" from a
     * menu while drawing does nothing visible, which reads as the menu being broken.
     */
    /**
     * Sets how broad the eraser is. Straight to settings, because that is where the erase path
     * reads it from — see `eraserSwathWidth`. [GlobalAppSettings] is updated synchronously so
     * the very next stroke erases at the new width; only the DB write is async.
     */
    private fun handleEraserWidthChange(width: NibWidth) {
        val updated = GlobalAppSettings.current.copy(eraserWidth = width.key)
        appRepository.kvProxy.enqueueAppSettings(updated)
        updateDrawingState()
    }

    private fun handleShapeChange(shape: Shape) {
        _toolbarState.update { it.copy(shape = shape, mode = Mode.Line) }
        updateDrawingState()
        saveToolbarState()
    }

    /**
     * The preset is the setting: write it back to AppSettings. [ToolbarUiState.penSettings]
     * is updated directly so the drawing pipeline never reads a stale value; the init-block
     * snapshotFlow re-emits the same map (deduped by StateFlow equality) and exists for
     * *other* writers (the settings editor). [GlobalAppSettings] is updated synchronously
     * so rapid StrokeMenu slider changes stay ordered; only the DB write is async.
     */
    private fun handlePenSettingChange(presetId: String, setting: PenSetting) {
        val settings = GlobalAppSettings.current
        val updated = settings.copy(
            toolbarPens = settings.toolbarPens.map {
                if (it.id == presetId) it.copy(color = setting.color, size = setting.strokeSize)
                else it
            }
        )
        appRepository.kvProxy.enqueueAppSettings(updated)
        _toolbarState.update {
            it.copy(penSettings = it.penSettings + (presetId to setting))
        }
    }

    private fun handleCloseAllMenus() {
        log.d("Closing all menus in EditorViewModel")
        _toolbarState.update {
            it.copy(
                isMenuOpen = false,
                isStrokeSelectionOpen = false,
                isBackgroundSelectorModalOpen = false
            )
        }
        updateDrawingState()
    }

    private fun updateCanvasLocked(locked: Boolean) {
        appRepository.kvProxy.enqueueAppSettings(GlobalAppSettings.current.copy(canvasLocked = locked))
    }

    private fun updateScribbleToErase(enabled: Boolean) {
        appRepository.kvProxy.enqueueAppSettings(GlobalAppSettings.current.copy(scribbleToEraseEnabled = enabled))
    }

    private fun handleImagePicked(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val copiedFile = copyImageToDatabase(context, uri)
                sendCanvasCommand(CanvasCommand.CopyImageToCanvas(copiedFile.toUri()))
            } catch (e: Exception) {
                snackDispatcher.showOrUpdateSnack(
                    SnackConf(
                        text = "Image import failed: ${e.message}",
                        duration = 3000
                    )
                )
            }
        }
    }

    private fun handleExport(target: ExportTarget, format: ExportFormat) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val result = exportEngine.export(target, format)
                snackDispatcher.showOrUpdateSnack(SnackConf(text = result, duration = 4000))
            } catch (e: Exception) {
                snackDispatcher.showOrUpdateSnack(
                    SnackConf(
                        text = "Export failed: ${e.message}",
                        duration = 3000
                    )
                )
            }
        }
    }

    private fun handleBackgroundChange(
        type: String,
        path: String?,
        placement: TemplatePlacement = TemplatePlacement.CURRENT_PAGE,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            if (placement != TemplatePlacement.CURRENT_PAGE) {
                addPageWithTemplate(type, path, placement)
                return@launch
            }
            val page = appRepository.pageRepository.getById(currentPageId) ?: return@launch
            val updatedPage = if (path == null) {
                page.copy(
                    backgroundType = type,
                    updatedAt = SyncClock.nowDate()
                )
            } else {
                page.copy(
                    background = path,
                    backgroundType = type,
                    updatedAt = SyncClock.nowDate()
                )
            }
            appRepository.pageRepository.update(updatedPage)
            rememberAsNotebookDefault(updatedPage.backgroundType, updatedPage.background)

            // Calculate background page number
            val bgPageNum = when (val bgTypeObj = BackgroundType.fromKey(type)) {
                is BackgroundType.Pdf -> bgTypeObj.page
                is BackgroundType.AutoPdf -> {
                    bookId?.let { appRepository.getPageNumber(it, currentPageId) } ?: 0
                }

                else -> 0
            }

            _toolbarState.update {
                it.copy(
                    backgroundType = updatedPage.backgroundType,
                    backgroundPath = updatedPage.background,
                    backgroundPageNumber = bgPageNum
                )
            }
            sendCanvasCommand(CanvasCommand.RefreshCanvas)
        }
    }

    /**
     * Makes a page carrying [type] either side of the open one, and goes to it.
     *
     * The template is handed to the creation rather than written over a blank page afterwards, so
     * the page is never briefly the wrong one — see [AppRepository.newPageInBook]. A loose page
     * with no notebook has no neighbours to be inserted between, so it falls back to printing the
     * template where the user already is rather than refusing.
     */
    private suspend fun addPageWithTemplate(
        type: String,
        path: String?,
        placement: TemplatePlacement,
    ) {
        val notebookId = bookId
        if (notebookId == null) {
            handleBackgroundChange(type, path)
            return
        }
        val pageIds = appRepository.bookRepository.getById(notebookId)?.pageIds.orEmpty()
        // A page the manifest does not name cannot be placed relative to; appending is the honest
        // reading of "after" for it, and matches where a new page would otherwise go.
        val index = pageIds.indexOf(currentPageId).takeIf { it >= 0 } ?: (pageIds.size - 1)
        val insertAt =
            if (placement == TemplatePlacement.NEW_PAGE_BEFORE) index else index + 1
        val newPageId = appRepository.newPageInBook(
            notebookId = notebookId,
            index = insertAt,
            background = path,
            backgroundType = type,
        )
        if (newPageId == null) {
            snackDispatcher.showOrUpdateSnack(SnackConf(text = "Could not add the page", duration = 3000))
            return
        }
        // The row and both outbox entries went in with the creation; this only starts the
        // debounce, the way every other edit here does.
        couchSyncHost.markPageDirty(newPageId)
        rememberAsNotebookDefault(type, path)
        changePage(newPageId)
    }

    /**
     * Makes the template just chosen the paper new pages in this notebook start on.
     *
     * A template used to be printed on the one page it was chosen for, so the next page came back
     * blank and the choice had to be made again — every page, forever. It is the notebook's own
     * [Notebook.defaultBackground] that decides what [Notebook.newPage] prints, and the iPad reads
     * the same field out of `manifest.json`, so recording it here is what makes one choice hold for
     * every page after it on both devices.
     *
     * Pages already written are untouched: this says what comes next, not what has already
     * happened. A loose page has no notebook to remember anything, and cover art is chosen for the
     * one page it fronts — see [BackgroundType.canBeNotebookDefault].
     *
     * [background] is null when only the type changed (repeating or not, which sheet of a PDF), and
     * the notebook keeps the file it already names.
     */
    private suspend fun rememberAsNotebookDefault(backgroundType: String, background: String?) {
        val notebookId = bookId ?: return
        if (!BackgroundType.fromKey(backgroundType).canBeNotebookDefault) return
        val book = appRepository.bookRepository.getById(notebookId) ?: return
        val updated = book.copy(
            defaultBackground = background ?: book.defaultBackground,
            defaultBackgroundType = backgroundType,
        )
        if (updated.defaultBackground == book.defaultBackground &&
            updated.defaultBackgroundType == book.defaultBackgroundType
        ) return
        // `update` stamps the envelope and queues the outbox entry in the same transaction; the
        // mark after it only starts the debounce.
        appRepository.bookRepository.update(updated)
        couchSyncHost.markDocumentDirty(CouchDocId.notebook(notebookId))
    }

    private fun handleNavigateToLibrary() {
        viewModelScope.launch(Dispatchers.IO) {
            val page = appRepository.pageRepository.getById(currentPageId)
            val parentFolder = page?.getParentFolder(appRepository.bookRepository)
            sendUiEvent(EditorUiEvent.NavigateToLibrary(parentFolder))
        }
    }

    private fun handleNavigateToPages() {
        bookId?.let { id ->
            sendUiEvent(EditorUiEvent.NavigateToPages(id))
        }
    }

    // --------------------------------------------------------
    // Drawing State
    // --------------------------------------------------------

    /**
     * Re-evaluates whether drawing should be enabled based on menu and selection states.
     */
    private var drawingStateJob: Job? = null

    fun updateDrawingState() {
        // It get called three times on canvas creation.
        val shouldBeDrawing = _toolbarState.value.isDrawingAllowed
        _toolbarState.update { it.copy(isDrawing = shouldBeDrawing) }
        log.d("updateDrawingState: Drawing state: $shouldBeDrawing")
        drawingStateJob?.cancel()
        drawingStateJob = viewModelScope.launch {
            if (shouldBeDrawing)
                DeviceCompat.delayBeforeResumingDrawing()
            if (_toolbarState.value.isDrawingAllowed == shouldBeDrawing)
                CanvasEventBus.isDrawing.emit(shouldBeDrawing)
        }
    }

    // --------------------------------------------------------
    // Book / Page Data
    // --------------------------------------------------------

    /**
     * Divides this notebook's pages that outgrew their sheet, before the editor loads any of
     * them — see [CouchSyncHost.splitOversizedPages]. A no-op after the first open.
     */
    suspend fun divideOversizedPages(bookId: String) = withContext(Dispatchers.IO) {
        val rewritten = couchSyncHost.splitOversizedPages(bookId)
        if (rewritten.isNotEmpty())
            log.i("Divided oversized pages of $bookId: ${rewritten.size} pages rewritten")
    }

    /**
     * Loads context data for the toolbar (page number, background info, etc.)
     */
    suspend fun loadToolbarState(bookId: String?, pageId: String) {
        log.v("loadBookData: bookId=$bookId, pageId=$pageId")
        this.bookId = bookId

        val page = appRepository.pageRepository.getById(pageId)

        if (page == null) {
            snackDispatcher.showOrUpdateSnack(
                SnackConf(
                    text = "Could not find page",
                    duration = 3000
                )
            )
            fixNotebook(bookId, pageId)
            return
        }
        val book = bookId?.let { appRepository.bookRepository.getById(it) }

        val pageIndex = book?.getPageIndex(pageId) ?: 0
        val totalPages = book?.pageIds?.size ?: 1

        val backgroundTypeObj = BackgroundType.fromKey(page.backgroundType)
        val bgPageNumber = when (backgroundTypeObj) {
            is BackgroundType.Pdf -> backgroundTypeObj.page
            is BackgroundType.AutoPdf -> {
                bookId?.let { appRepository.getPageNumber(it, pageId) } ?: 0
            }

            else -> 0
        }

        _toolbarState.update {
            it.copy(
                notebookId = bookId,
                isToolOptionsOpen = if (it.pageId != pageId) false else it.isToolOptionsOpen,
                pageId = pageId,
                notebookTitle = book?.title,
                pageTitle = page.title,
                pageNumberInfo = "${pageIndex + 1}/$totalPages",
                currentPageNumber = pageIndex,
                backgroundType = page.backgroundType,
                backgroundPath = page.background,
                backgroundPageNumber = bgPageNumber
            )
        }

        // Check-on-open (P22): hint if the server has a newer version, so the user doesn't
        // unknowingly edit a stale copy and manufacture an avoidable conflict. Best-effort and
        // off the load path (a cheap conditional GET on the manifest).
        val bookIdForCheck = bookId
        if (bookIdForCheck != null) {
            appScope.launch {
                if (syncOrchestrator.isRemoteNewer(bookIdForCheck)) {
                    val snackId = "remote-newer-$bookIdForCheck"
                    snackDispatcher.showOrUpdateSnack(
                        SnackConf(
                            id = snackId,
                            text = "A newer version of this notebook is on the server. " +
                                    "Sync to get the latest before editing.",
                            duration = 8000,
                            // "Sync now" closes the notebook first (to its pages list), then syncs.
                            // Downloading into the open editor would clobber it (stale in-memory
                            // state); syncing as it closes mirrors the safe sync-on-close path.
                            actions = listOf(
                                "Sync now" to {
                                    snackDispatcher.removeSnack(snackId)
                                    sendUiEvent(EditorUiEvent.NavigateToPages(bookIdForCheck))
                                    appScope.launch {
                                        val progressId = "sync-notebook-$bookIdForCheck"
                                        snackDispatcher.showOrUpdateSnack(
                                            SnackConf(id = progressId, text = "Syncing notebook…", duration = null)
                                        )
                                        // The user tapped this and is watching a "Syncing…" snack:
                                        // wait for the lock rather than skip, or the snack would
                                        // report a sync that never ran.
                                        val result = syncOrchestrator.syncNotebook(
                                            bookIdForCheck, userInitiated = true
                                        )
                                        snackDispatcher.showOrUpdateSnack(
                                            SnackConf(
                                                id = progressId,
                                                text = if (result is AppResult.Success) "Notebook synced"
                                                else "Notebook sync failed",
                                                duration = 3000
                                            )
                                        )
                                    }
                                }
                            )
                        )
                    )
                }
            }
        }
    }

    private fun saveToolbarState() {
        val currentState = _toolbarState.value
        editorSettingCacheManager.setEditorSettings(
            EditorSettingCacheManager.EditorSettings(
                isToolbarOpen = currentState.isToolbarOpen,
                mode = currentState.mode,
                penPresetId = currentState.penPresetId,
                eraser = currentState.eraser,
                shape = currentState.shape,
            )
        )
    }

    /**
     * Attempts to repair potential inconsistencies in the notebook's data structure.
     */
    fun fixNotebook(bookId: String?, pageId: String) {
        log.i("Could not find page, prompting for repair")
        snackDispatcher.showOrUpdateSnack(
            SnackConf(
                text = "Could not find page",
                duration = 60000,
                actions = listOf(
                    "Remove bad page" to {
                        viewModelScope.launch(Dispatchers.IO) {
                            if (bookId != null) {
                                appRepository.bookRepository.removePage(bookId, pageId)
                            }
                            sendUiEvent(EditorUiEvent.NavigateToLibrary(null))
                        }
                    }
                )
            )
        )
    }

    // --------------------------------------------------------
    // Page navigation
    // --------------------------------------------------------

    private suspend fun getNextPageId(): String? {
        return if (bookId != null) {
            appRepository.getNextPageIdFromBookAndPageOrCreate(
                pageId = currentPageId, notebookId = bookId!!
            )
        } else null
    }

    private suspend fun getPreviousPageId(): String? {
        return if (bookId != null) {
            appRepository.getPreviousPageIdFromBookAndPage(
                pageId = currentPageId, notebookId = bookId!!
            )
        } else null
    }

    fun goToNextPage() {
        log.v("goToNextPage")
        viewModelScope.launch(Dispatchers.IO) {
            getNextPageId()?.let { changePage(it) }
        }
    }

    fun goToPreviousPage() {
        log.v("goToPreviousPage")
        viewModelScope.launch(Dispatchers.IO) {
            getPreviousPageId()?.let { changePage(it) }
        }
    }

    /**
     * Updates the persistence layer and UI state to reflect a change in the currently opened page.
     *
     * This method saves the [newPageId] as the last opened page for the current notebook in the
     * repository. If the page ID has changed, it updates the toolbar state; otherwise, it
     * triggers a UI event to notify the user that the target page is already active.
     *
     * @param newPageId The unique identifier of the page to be set as open.
     */
    private suspend fun updateOpenedPage(newPageId: String) {
        log.v("updateOpenedPage: $newPageId")
        Log.d("EditorView", "Update open page to $newPageId")
        if (bookId != null) {
            appRepository.bookRepository.setOpenPageId(bookId!!, newPageId)
        }
        if (newPageId != currentPageId) {
            // The View's LaunchedEffect will handle the full load once navigation syncs.
            Log.d("EditorView", "Page changed")
            _toolbarState.update { it.copy(pageId = newPageId) }
            // Do NOT sync here: syncing the notebook that is open in the editor could download a
            // newer remote copy and rewrite Room underneath the live in-memory state (P19).
            // Sync is deferred to editor close (see onDispose).
        } else {
            Log.d("EditorView", "Tried to change to same page!")
            val snack = SnackConf(text = "Tried to change to same page!", duration = 4000)
            snackDispatcher.showOrUpdateSnack(snack)
            CanvasEventBus.restoreCanvas.emit(Unit)
        }
    }

    /**
     * Changes the current page to the one with the specified [id].
     *
     * @param id The unique identifier of the page to switch to.
     */
    fun changePage(id: String) {
        log.d("Changing page to $id, from $currentPageId")
        viewModelScope.launch(Dispatchers.IO) {
            // Update the UI state
            updateOpenedPage(id)

            // Clean the selection state on Main to avoid snapshot violations during composition.
            withContext(Dispatchers.Main.immediate) {
                selectionState.reset()
            }
        }
    }

    // --------------------------------------------------------
    // Toolbar State Sync Helpers
    // --------------------------------------------------------

    fun setHasClipboard(hasClipboard: Boolean) {
        _toolbarState.update { it.copy(hasClipboard = hasClipboard) }
    }

    fun setShowResetView(showResetView: Boolean) {
        _toolbarState.update { it.copy(showResetView = showResetView) }
    }

    /**
     * Opens or closes the keyboard's claim on the screen.
     *
     * This is what takes the pen's raw channel away while the IME is up: [ToolbarUiState.isDrawingAllowed]
     * folds it in, and [updateDrawingState] pushes the result down to the firmware. Without it the
     * pen would keep drawing straight through the text field, which on a BOOX is painted by the
     * firmware *over* everything Android has put on screen.
     */
    /**
     * Stamps this device into every box it writes — the merge's tiebreak when two edits share a
     * millisecond, and the same value the sync store puts on a stroke. Read once: changing it is a
     * settings action that restarts sync anyway.
     */
    private fun loadTextDeviceId() {
        viewModelScope.launch(Dispatchers.IO) {
            val id = appRepository.kvProxy.getSyncSettings().deviceId.ifBlank { DEFAULT_DEVICE_ID }
            textEditState.deviceId = id
        }
    }

    fun setTextEditing(active: Boolean) {
        if (_toolbarState.value.isTextEditing == active) return
        _toolbarState.update { it.copy(isTextEditing = active) }
        updateDrawingState()
    }

    fun setTopicPickerOpen(open: Boolean) {
        if (_toolbarState.value.isTopicPickerOpen == open) return
        _toolbarState.update { it.copy(isTopicPickerOpen = open) }
        updateDrawingState()
    }

    fun setFlowTextOpen(open: Boolean) {
        if (_toolbarState.value.isFlowTextOpen == open) return
        _toolbarState.update { it.copy(isFlowTextOpen = open) }
        updateDrawingState()
    }

    fun setSelectionActive(active: Boolean) {
        log.v("setSelectionActive: $active")
        if (_toolbarState.value.isSelectionActive != active) {
            if (active) //selection is active, we can directly update it, and skip other checks
                viewModelScope.launch {
                    CanvasEventBus.isDrawing.emit(false)
                }
            _toolbarState.update { it.copy(isSelectionActive = active) }
            if (!active)
                updateDrawingState()
        }
    }

    fun setDrawingStateFromCanvas(isDrawing: Boolean) {
        _toolbarState.update { it.copy(isDrawing = isDrawing) }
    }

    // --------------------------------------------------------
    // Event / Command Helpers
    // --------------------------------------------------------

    private fun sendUiEvent(event: EditorUiEvent) {
        log.v("sendUiEvent: $event")
        viewModelScope.launch { uiEventChannel.send(event) }
    }

    private fun sendCanvasCommand(command: CanvasCommand) {
        log.v("sendCanvasCommand: $command")
        viewModelScope.launch { canvasCommandChannel.send(command) }
    }

    companion object {
        // Canonical values live in the default pen presets (ToolbarPen.DEFAULT_PENS) —
        // one source of truth. These are fallbacks only; persisted user presets win.
        val DEFAULT_PEN_SETTINGS = ToolbarPen.defaultPenSettings
    }


    fun showHint(message: String, durationMs: Int = 1500) {
        snackDispatcher.showOrUpdateSnack(
            SnackConf(text = message, duration = durationMs)
        )
    }
}
