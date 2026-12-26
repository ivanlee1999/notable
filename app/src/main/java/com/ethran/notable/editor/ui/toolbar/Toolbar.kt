package com.ethran.notable.editor.ui.toolbar

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.Text
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ethran.notable.ui.components.ScaledPopup
import androidx.compose.ui.window.PopupProperties
import com.ethran.notable.data.datastore.AppSettings
import com.ethran.notable.data.datastore.BUTTON_SIZE
import com.ethran.notable.data.datastore.GlobalAppSettings
import com.ethran.notable.data.datastore.TOOLBAR_THICKNESS
import com.ethran.notable.editor.ToolbarAction
import com.ethran.notable.editor.ToolbarUiState
import com.ethran.notable.editor.state.Mode
import com.ethran.notable.editor.ui.toolbar.model.IconRef
import com.ethran.notable.editor.ui.toolbar.model.NibWidth
import com.ethran.notable.editor.ui.toolbar.model.ToolbarElement
import com.ethran.notable.editor.ui.toolbar.model.ToolbarElementId
import com.ethran.notable.editor.ui.toolbar.model.ToolbarElements
import com.ethran.notable.editor.ui.toolbar.model.ToolbarPen
import com.ethran.notable.editor.ui.toolbar.model.PenElement
import com.ethran.notable.editor.ui.toolbar.model.baseWidth
import com.ethran.notable.editor.utils.Eraser
import com.ethran.notable.editor.utils.Pen
import com.ethran.notable.editor.utils.PenSetting
import com.ethran.notable.ui.dialogs.BackgroundSelector
import com.ethran.notable.ui.noRippleClickable
import com.ethran.notable.ui.theme.Kaleido
import com.ethran.notable.ui.components.TextAction
import com.ethran.notable.ui.components.ScaledDialog
import com.ethran.notable.ui.components.ToolbarSettings
import com.ethran.notable.ui.viewmodels.SettingsViewModel
import compose.icons.FeatherIcons
import compose.icons.feathericons.MoreHorizontal

/** Docked pen favorites, ink controls and persistent undo/redo. */
@Composable
fun ToolbarContent(
    uiState: ToolbarUiState,
    onAction: (ToolbarAction) -> Unit,
    onDrawingStateCheck: () -> Unit,
) {
    // Activity result launcher for picking images
    val pickMedia = rememberLauncherForActivityResult(contract = PickVisualMedia()) { uri ->
        uri?.let { onAction(ToolbarAction.ImagePicked(it)) }
    }

    // On exit or change of toolbar states, check if we should allow raw drawing
    LaunchedEffect(uiState.isBackgroundSelectorModalOpen, uiState.isMenuOpen) {
        onDrawingStateCheck()
    }

    if (uiState.isBackgroundSelectorModalOpen) {
        BackgroundSelector(
            initialPageBackgroundType = uiState.backgroundType,
            initialPageBackground = uiState.backgroundPath,
            initialPageNumberInPdf = uiState.backgroundPageNumber,
            notebookId = uiState.notebookId,
            pageNumberInBook = uiState.currentPageNumber,
            onChange = { type, path, placement ->
                onAction(ToolbarAction.BackgroundChanged(type, path, placement))
            },
            onClose = { onAction(ToolbarAction.ToggleBackgroundSelector(false)) }
        )
    }

    if (uiState.isWritingFocus) return
    if (!uiState.isToolbarOpen) {
        CollapsedToolbarButton(uiState, onAction)
        return
    }

    // Snapshot read: setting changes (toolbarPens, toolbarPosition, …) recompose the toolbar.
    val settings = GlobalAppSettings.current
    val groups = remember(settings.toolbarPens, settings.toolbarFavoriteIds) {
        RailGroups.of(settings.toolbarPens, settings.toolbarFavoriteIds)
    }

    @Composable
    fun renderGroup(elements: List<ToolbarElement>) {
        for (element in elements) {
            if (!element.visibleWhen(uiState, settings)) continue
            ToolbarElementView(
                element = element,
                uiState = uiState,
                onAction = onAction,
                onPickImage = {
                    pickMedia.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                },
            )
        }
    }

    if (settings.compactPenBar) {
        CompactPenRail(uiState, onAction, groups) { renderGroup(it) }
        return
    }

    if (settings.toolbarPosition.isVertical) {
        VerticalRail(
            position = settings.toolbarPosition,
            uiState = uiState,
            onAction = onAction,
            renderGroup = { renderGroup(it) },
            groups = groups,
        )
    } else {
        HorizontalRail(
            position = settings.toolbarPosition,
            renderGroup = { renderGroup(it) },
            groups = groups,
            uiState = uiState,
            onAction = onAction,
        )
    }
}

/** Same dock and ink exclusion band, with six reachable controls on a Palma-sized display. */
@Composable
private fun CompactPenRail(
    uiState: ToolbarUiState,
    onAction: (ToolbarAction) -> Unit,
    groups: RailGroups,
    renderGroup: @Composable (List<ToolbarElement>) -> Unit,
) {
    val position = GlobalAppSettings.current.toolbarPosition
    val vertical = position.isVertical
    var moreOpen by remember(uiState.pageId) { mutableStateOf(false) }
    var customizeOpen by remember(uiState.pageId) { mutableStateOf(false) }
    val pens = (groups.tools + groups.overflow).filterIsInstance<PenElement>()
    val active = pens.firstOrNull { it.presetId == uiState.penPresetId } ?: pens.firstOrNull()
    val favorites = groups.tools.filterIsInstance<PenElement>().let { pinned ->
        if (active != null && pinned.none { it.presetId == active.presetId }) pinned + active else pinned
    }
    val favoriteScroll = rememberScrollState()
    val buttonPixels = with(LocalDensity.current) { BUTTON_SIZE.dp.roundToPx() }
    LaunchedEffect(uiState.penPresetId, favorites, favoriteScroll.maxValue) {
        val index = favorites.indexOfFirst { it.presetId == uiState.penPresetId }
        if (index >= 0) favoriteScroll.scrollTo(index * buttonPixels)
    }
    val essentials = listOf(
        ToolbarElements.of(ToolbarElementId.ERASER),
        ToolbarElements.of(ToolbarElementId.SELECT),
    )
    @Composable
    fun tools(available: Dp) {
        // Reserve four pen slots, all five fixed tools and the divider.
        // Use spare rail length on a tablet without widening the pen exclusion band.
        val erasing = uiState.mode == Mode.Erase
        val nibSlots = if (erasing) 7 else 5
        val withNibs = (BUTTON_SIZE * (9 + nibSlots) + 2).dp
        if (available >= withNibs && (uiState.mode == Mode.Draw || uiState.mode == Mode.Line || erasing)) {
            NibGroup(uiState, onAction)
            ToolbarDivider()
            if (!erasing && available >= withNibs + (3 * BUTTON_SIZE).dp) {
                QuickInkSwatches(uiState, onAction, divider = false)
            }
        }
        renderGroup(essentials)
        ToolbarButton(vectorIcon = FeatherIcons.MoreHorizontal, contentDescription = "More tools",
            isSelected = moreOpen, onSelect = { moreOpen = !moreOpen })
    }
    if (vertical) Row(Modifier.fillMaxHeight().width(TOOLBAR_THICKNESS.dp).background(Kaleido.Rail)) {
        if (position == AppSettings.Position.Right) ToolbarEdgeRule(vertical = true)
        BoxWithConstraints(Modifier.width(BUTTON_SIZE.dp).fillMaxHeight().navigationBarsPadding()) {
            val available = maxHeight
            Column(Modifier.fillMaxHeight()) {
                Column(Modifier.weight(1f).verticalScroll(favoriteScroll)) { renderGroup(favorites) }
                tools(available)
                renderGroup(groups.history)
            }
        }
        if (position == AppSettings.Position.Left) ToolbarEdgeRule(vertical = true)
    } else Column(Modifier.fillMaxWidth().height(TOOLBAR_THICKNESS.dp).background(Kaleido.Rail)) {
        if (position == AppSettings.Position.Bottom) ToolbarEdgeRule(vertical = false)
        BoxWithConstraints(Modifier.fillMaxWidth().height(BUTTON_SIZE.dp)) {
            val available = maxWidth
            Row(Modifier.fillMaxWidth()) {
                Row(Modifier.weight(1f).horizontalScroll(favoriteScroll)) { renderGroup(favorites) }
                tools(available)
                renderGroup(groups.history)
            }
        }
        if (position == AppSettings.Position.Top) ToolbarEdgeRule(vertical = false)
    }
    if (moreOpen || customizeOpen) {
        DisposableEffect(Unit) {
            onAction(ToolbarAction.UpdateToolOptionsOpen(true))
            onDispose { onAction(ToolbarAction.UpdateToolOptionsOpen(false)) }
        }
    }
    if (moreOpen) {
        val placement = toolbarPopupPlacement()
        ScaledPopup(alignment = placement.alignment, offset = placement.offset,
            properties = PopupProperties(focusable = true), onDismissRequest = { moreOpen = false }) {
            Column(Modifier.padding(placement.padding).widthIn(min = 232.dp, max = 280.dp)
                .heightIn(max = 560.dp).background(Kaleido.Rail).border(1.dp, Kaleido.Ink)
                .verticalScroll(rememberScrollState()).padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                @Composable
                fun label(text: String) = Text(text, color = Kaleido.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                label(if (uiState.mode == Mode.Erase) "Eraser width" else "Stroke width")
                FlowRow { NibGroup(uiState, onAction, dividers = false) }
                label("Pens")
                FlowRow { renderGroup(pens) }
                label("Ink")
                FlowRow {
                    QuickInkSwatches(uiState, onAction, divider = false)
                    InkSwatch(uiState, onAction)
                }
                label("Annotation tools")
                FlowRow {
                    renderGroup(listOf(ToolbarElements.of(ToolbarElementId.TEXT)) +
                        groups.overflow.filterNot { it is PenElement })
                }
                TextAction("Customize favorites", { moreOpen = false; customizeOpen = true }, Modifier.fillMaxWidth())
                Row(Modifier.fillMaxWidth()) {
                    renderGroup(listOf(ToolbarElements.of(ToolbarElementId.TOGGLE)))
                    Spacer(Modifier.weight(1f))
                    TextAction("Done", { moreOpen = false })
                }
            }
        }
    }
    if (customizeOpen) FavoriteSettingsDialog(onDismiss = { customizeOpen = false })
}

@Composable
private fun FavoriteSettingsButton(onAction: (ToolbarAction) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ToolbarButton(vectorIcon = FeatherIcons.MoreHorizontal, contentDescription = "Customize favorites",
        isSelected = open, onSelect = { open = true })
    if (open) {
        DisposableEffect(Unit) {
            onAction(ToolbarAction.UpdateToolOptionsOpen(true))
            onDispose { onAction(ToolbarAction.UpdateToolOptionsOpen(false)) }
        }
        FavoriteSettingsDialog(onDismiss = { open = false })
    }
}

@Composable
private fun FavoriteSettingsDialog(onDismiss: () -> Unit, viewModel: SettingsViewModel = hiltViewModel()) {
    ScaledDialog(onDismissRequest = onDismiss) {
        Column(Modifier.widthIn(max = 440.dp).heightIn(max = 560.dp).background(Kaleido.Paper)
            .verticalScroll(rememberScrollState()).padding(12.dp)) {
            ToolbarSettings(viewModel.settings, viewModel::updateSettings)
            TextAction("Done", onDismiss, Modifier.fillMaxWidth())
        }
    }
}

/**
 * The rail groups, resolved against the user's ordered favorite presets.
 *
 * Held apart from the composables so the arrangement is a value a test can assert on, rather
 * than something only a rendered rail knows.
 */
data class RailGroups(
    /** Favorite pens followed by eraser, selection and text tools. */
    val tools: List<ToolbarElement>,
    /** Everything that is neither an implement nor a rail fixture; scrolls when short. */
    val overflow: List<ToolbarElement>,
    val history: List<ToolbarElement>,
) {
    companion object {
        fun of(pens: List<ToolbarPen>, favoriteIds: List<String>? = null): RailGroups = RailGroups(
            tools = ToolbarPen.railPresets(pens, favoriteIds).map(ToolbarElements::penElement) + listOf(
                ToolbarElements.of(ToolbarElementId.ERASER),
                ToolbarElements.of(ToolbarElementId.SELECT),
                ToolbarElements.of(ToolbarElementId.TEXT),
            ),
            overflow = listOf(ToolbarElements.of(ToolbarElementId.SHAPE)) +
                ToolbarPen.extraPresets(pens, favoriteIds).map(ToolbarElements::penElement) +
                listOf(
                    ToolbarElements.of(ToolbarElementId.IMAGE),
                    ToolbarElements.of(ToolbarElementId.PASTE),
                    ToolbarElements.of(ToolbarElementId.RESET_VIEW),
                ),
            history = listOf(
                ToolbarElements.of(ToolbarElementId.UNDO),
                ToolbarElements.of(ToolbarElementId.REDO),
            ),
        )
    }
}

@Composable
private fun HorizontalRail(
    position: AppSettings.Position,
    groups: RailGroups,
    uiState: ToolbarUiState,
    onAction: (ToolbarAction) -> Unit,
    renderGroup: @Composable (List<ToolbarElement>) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .height(TOOLBAR_THICKNESS.dp)
            .background(Kaleido.Rail)
    ) {
        if (position == AppSettings.Position.Bottom) ToolbarEdgeRule(vertical = false)
        Row(
            Modifier
                .height(BUTTON_SIZE.dp)
                .fillMaxWidth()
        ) {
            // Structural: the toggle is always first.
            ToolbarElementView(
                element = ToolbarElements.of(ToolbarElementId.TOGGLE),
                uiState = uiState,
                onAction = onAction,
                onPickImage = {},
            )
            ToolbarDivider()

            // Everything the hand reaches for, in rail order, inside one scroller. The groups
            // are fixed relative to each other, not to the screen: a one-handed panel is not
            // wide enough for all of them, and whatever will not fit has to be reachable by
            // scrolling rather than clipped off the edge.
            Row(
                Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState())
            ) {
                renderGroup(groups.tools)
                FavoriteSettingsButton(onAction)
                QuickInkSwatches(uiState, onAction)
                NibGroup(uiState = uiState, onAction = onAction)
                ToolbarDivider()
                renderGroup(groups.overflow)
            }

            // Undo and redo are always available without scrolling.
            ToolbarDivider()
            renderGroup(groups.history)

            InkSwatch(uiState = uiState, onAction = onAction)
        }
        if (position == AppSettings.Position.Top) ToolbarEdgeRule(vertical = false)
    }
}

/**
 * The inks the pen in hand can take, and which one it is holding.
 *
 * The whole palette, in its own order — twelve by default ([ToolbarPen.DEFAULT_COLOR_OPTIONS]),
 * fewer if the user has narrowed this pen in settings. It used to be cut to four, which meant
 * eight of the twelve were reachable only through the stroke menu and the row's order shuffled
 * every time the pen changed colour; a fixed palette is one you learn the shape of.
 *
 * The ink in hand only leads when it is not in the palette at all — a colour left over from a
 * narrowed pen or an older build — so that the strip never shows twelve swatches and no
 * selection. Null when there is nothing to choose between.
 */
@Composable
private fun inkOptions(uiState: ToolbarUiState): Pair<PenSetting, List<Int>>? {
    val presetId = uiState.penPresetId
    val preset = GlobalAppSettings.current.toolbarPens.find { it.id == presetId } ?: return null
    val current = uiState.penSettings[presetId] ?: preset.setting()
    val palette = preset.effectiveColorOptions()
    val inks = if (current.color in palette) palette else listOf(current.color) + palette
    return if (inks.size < 2) null else current to inks
}

/**
 * One square of colour: what the pen is holding, and the way to change it.
 *
 * The current ink remains visible in the rail. Both orientations open the same palette,
 * giving each alternative a full touch target without making the drawing exclusion band wider.
 */
@Composable
private fun InkSwatch(
    uiState: ToolbarUiState,
    onAction: (ToolbarAction) -> Unit,
) {
    val (current, inks) = inkOptions(uiState) ?: return
    var isOpen by remember { mutableStateOf(false) }
    val placement = toolbarPopupPlacement()

    ToolbarDivider()
    Box(
        Modifier
            .size(BUTTON_SIZE.dp)
            .semantics {
                contentDescription = "Choose ink"
                stateDescription = inkDescription(current.color)
            }
            .noRippleClickable { isOpen = !isOpen },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(25.dp)
                .background(Color(current.color))
                .border(1.dp, Kaleido.Ink)
        )
    }

    if (isOpen) ScaledPopup(
        offset = placement.offset,
        onDismissRequest = { isOpen = false },
        properties = PopupProperties(focusable = true),
        alignment = placement.alignment,
    ) {
        // Names and a separate checkmark remain legible on monochrome displays.
        // Three columns keep the full default palette visible on a tablet without scrolling.
        Column(
            Modifier
                .padding(placement.padding)
                .background(Kaleido.Rail)
                .border(Kaleido.SectionRule, Kaleido.Ink)
                .heightIn(max = 320.dp)
                .verticalScroll(rememberScrollState())
                .padding(5.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            inks.chunked(3).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    row.forEach { ink ->
                        val selected = ink == current.color
                        Column(
                            Modifier
                                .size(width = 64.dp, height = 64.dp)
                                .border(if (selected) 2.dp else 1.dp,
                                    if (selected) Kaleido.Ink else Kaleido.Edge)
                                .noRippleClickable {
                                    onAction(ToolbarAction.ChangePenSetting(
                                        uiState.penPresetId, PenSetting(current.strokeSize, ink)
                                    ))
                                    isOpen = false
                                }
                                .semantics(mergeDescendants = true) {
                                    contentDescription = inkDescription(ink)
                                    this.selected = selected
                                }
                                .padding(4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(24.dp).background(Color(ink))
                                    .border(1.dp, Kaleido.Ink))
                                Text(if (selected) "✓" else "", modifier = Modifier.width(18.dp),
                                    color = Kaleido.Ink, fontSize = 16.sp)
                            }
                            Text(
                                inkDescription(ink).removePrefix("Ink: "),
                                color = Kaleido.Ink,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VerticalRail(
    position: AppSettings.Position,
    groups: RailGroups,
    uiState: ToolbarUiState,
    onAction: (ToolbarAction) -> Unit,
    renderGroup: @Composable (List<ToolbarElement>) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxHeight()
            .width(TOOLBAR_THICKNESS.dp)
            .background(Kaleido.Rail)
    ) {
        if (position == AppSettings.Position.Right) ToolbarEdgeRule(vertical = true)
        Column(
            Modifier
                .width(BUTTON_SIZE.dp)
                .fillMaxHeight()
                // The rail's fill still runs to the edge; only its contents stop short, so the
                // ink strip at the foot is not hidden under a gesture bar.
                .navigationBarsPadding()
        ) {
            ToolbarElementView(
                element = ToolbarElements.of(ToolbarElementId.TOGGLE),
                uiState = uiState,
                onAction = onAction,
                onPickImage = {},
            )
            ToolbarDivider()

            // Tools and ink controls scroll together; history stays fixed below them.
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                renderGroup(groups.tools)
                FavoriteSettingsButton(onAction)
                QuickInkSwatches(uiState, onAction)
                NibGroup(uiState = uiState, onAction = onAction)
                ToolbarDivider()
                renderGroup(groups.overflow)
                InkStrip(uiState = uiState, onAction = onAction)
            }

            // Undo and redo stay at the foot even on a short display.
            ToolbarDivider()
            Column { renderGroup(groups.history) }
        }
        if (position == AppSettings.Position.Left) ToolbarEdgeRule(vertical = true)
    }
}

/**
 * How broad the nib is, as the dot it draws — one tap, in the rail, next to the tool it
 * applies to.
 *
 * Five fixed steps ([NibWidth]) scaled off whatever implement is in hand, so a step means the
 * same thing whichever tool it is under and every pen has the same five. The dots used to come
 * from each preset's own configured `sizeOptions`, which made the same dot a hairline on one
 * pen and a slab on the next, and drew no dots at all for a pen configured with a single size.
 *
 * While the eraser is in hand the row applies to *it* — the eraser is an implement with a
 * width like any other, and a rubber the size of a nib takes all day to clear a paragraph. Its
 * two kinds join the row below a rule rather than replacing it, which is how the eraser ended
 * up the one implement with a single fixed size.
 */
@Composable
private fun NibGroup(uiState: ToolbarUiState, onAction: (ToolbarAction) -> Unit, dividers: Boolean = true) {
    if (uiState.mode == Mode.Erase) {
        if (dividers) ToolbarDivider()
        NibRamp(NibWidth.fromKeyOrDefault(GlobalAppSettings.current.eraserWidth)) { width ->
            onAction(ToolbarAction.ChangeEraserWidth(width))
        }
        if (dividers) ToolbarDivider()
        for (eraser in listOf(Eraser.PEN, Eraser.SELECT)) {
            ToolbarButton(
                iconId = eraserIcon(eraser),
                isSelected = uiState.eraser == eraser,
                onSelect = { onAction(ToolbarAction.ChangeEraser(eraser)) },
                contentDescription = eraserDescription(eraser),
            )
        }
        return
    }

    val presetId = uiState.penPresetId
    val preset = GlobalAppSettings.current.toolbarPens.find { it.id == presetId } ?: return
    val current = uiState.penSettings[presetId] ?: preset.setting()
    val base = preset.pen.baseWidth

    if (dividers) ToolbarDivider()
    NibRamp(NibWidth.nearest(base, current.strokeSize)) { width ->
        onAction(
            ToolbarAction.ChangePenSetting(
                presetId, PenSetting(width.sizeFor(base), current.color)
            )
        )
    }
}

/** The five steps as cells, ascending. */
@Composable
private fun NibRamp(selected: NibWidth, onSelect: (NibWidth) -> Unit) {
    for (width in NibWidth.entries) {
        NibCell(
            diameter = width.dot,
            selected = width == selected,
            label = "nib ${width.label}",
        ) { onSelect(width) }
    }
}

/** A rail cell holding one dot: filled ink when it is the nib in hand, as a tool button is. */
@Composable
private fun NibCell(
    diameter: Dp,
    selected: Boolean,
    label: String,
    onSelect: () -> Unit,
) {
    Box(
        Modifier
            .size(BUTTON_SIZE.dp)
            .background(if (selected) Kaleido.Ink else Color.Transparent)
            .noRippleClickable(onSelect)
            .semantics { contentDescription = label; this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(diameter)
                .background(if (selected) Kaleido.Paper else Kaleido.Ink, CircleShape)
        )
    }
}

/** Stable one-tap inks, alongside the full palette. Never reorder on selection. */
internal fun quickInkOptions(inks: List<Int>): List<Int> {
    val preferred = listOf(0x201E1D, 0x000000, 0x1B4FA0, 0xAE1800)
        .mapNotNull { rgb -> inks.firstOrNull { it and 0xFFFFFF == rgb } }
    return (preferred + inks).distinct().take(3)
}

@Composable
private fun QuickInkSwatches(uiState: ToolbarUiState, onAction: (ToolbarAction) -> Unit, divider: Boolean = true) {
    val (current, inks) = inkOptions(uiState) ?: return
    if (divider) ToolbarDivider()
    for (ink in quickInkOptions(inks)) {
        val selected = current.color == ink
        Box(
            Modifier
                .size(BUTTON_SIZE.dp)
                .semantics {
                    contentDescription = "Quick " + inkDescription(ink).replaceFirst("Ink:", "ink:")
                    this.selected = selected
                }
                .noRippleClickable {
                    onAction(ToolbarAction.ChangePenSetting(
                        uiState.penPresetId, PenSetting(current.strokeSize, ink)
                    ))
                },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(29.dp)
                .border(if (selected) 2.dp else 0.dp, Kaleido.Ink, CircleShape)
                .padding(4.dp)
                .background(Color(ink), CircleShape)
                .border(1.dp, Kaleido.Edge, CircleShape))
        }
    }
}

/** Both rail orientations use the same full-size palette, preserving the canvas geometry. */
@Composable
private fun InkStrip(uiState: ToolbarUiState, onAction: (ToolbarAction) -> Unit) {
    InkSwatch(uiState, onAction)
}

internal fun inkDescription(ink: Int): String {
    val name = when (ink and 0xFFFFFF) {
        0x201E1D, 0x000000 -> "Black"
        0xFFFFFF -> "White"
        0xAE1800 -> "Red"
        0xDD2B0F -> "Coral"
        0x888888 -> "Grey"
        0x4A4A4A -> "Dark grey"
        0xC4C4C4 -> "Light grey"
        0xC2610A -> "Orange"
        0x96700A -> "Gold"
        0x2E7D32 -> "Green"
        0x0F6E78 -> "Teal"
        0x1B4FA0 -> "Blue"
        0x4B3A9B -> "Violet"
        0x8E2166 -> "Plum"
        0x6B4423 -> "Brown"
        else -> "#%06X".format(ink and 0xFFFFFF)
    }
    return "Ink: $name"
}

@Composable
private fun CollapsedToolbarButton(
    uiState: ToolbarUiState,
    onAction: (ToolbarAction) -> Unit,
) {
    val icon = ToolbarElements.presentlyUsedToolIcon(
        uiState, GlobalAppSettings.current.toolbarPens
    )
    ToolbarButton(
        onSelect = { onAction(ToolbarAction.ToggleToolbar) },
        iconId = (icon as? IconRef.Drawable)?.resId,
        vectorIcon = (icon as? IconRef.Vector)?.imageVector,
        penColor = if (uiState.mode != Mode.Erase)
            uiState.penSettings[uiState.penPresetId]?.color?.let { Color(it) }
        else null,
        contentDescription = "open toolbar",
        modifier = Modifier
            .height((BUTTON_SIZE + 1).dp)
            .padding(bottom = 1.dp)
    )
}

@Composable
@Preview(showBackground = true, widthDp = 1200)
fun ToolbarPreview() {
    val uiState = ToolbarUiState(
        isToolbarOpen = true,
        mode = Mode.Draw,
        pen = Pen.BALLPEN,
        penPresetId = ToolbarPen.DEFAULT_PENS.first().id,
        penSettings = ToolbarPen.defaultPenSettings,
        pageNumberInfo = "3/12",
        notebookId = "dummy_book"
    )

    ToolbarContent(
        uiState = uiState,
        onAction = {},
        onDrawingStateCheck = {}
    )
}
