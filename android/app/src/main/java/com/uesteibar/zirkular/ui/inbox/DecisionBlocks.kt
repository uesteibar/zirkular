package com.uesteibar.zirkular.ui.inbox

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.uesteibar.zirkular.api.Credentials
import com.uesteibar.zirkular.api.ZirkularApi
import com.uesteibar.zirkular.replica.AgentRequest
import com.uesteibar.zirkular.replica.Answer
import com.uesteibar.zirkular.replica.Replica
import com.uesteibar.zirkular.ui.components.ZkDivider
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.toastsStayAbove
import com.uesteibar.zirkular.ui.components.undoPastKeyboard
import com.uesteibar.zirkular.ui.editor.EditorState
import com.uesteibar.zirkular.ui.files.PictureState
import com.uesteibar.zirkular.ui.files.rememberPicture
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.issue.endedText
import com.uesteibar.zirkular.ui.markdown.Markdown
import com.uesteibar.zirkular.ui.markdown.MarkdownLinks
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.zkFloating
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

private val PRETTY_JSON = Json { prettyPrint = true; explicitNulls = false }

/** Room at each end of a slider track, so a thumb at either end is drawn whole. */
private val SLIDER_PAD = 14.dp

/** View blocks of a request (`text`, `image`, `compare`, `demo`), in order. */
@Composable
fun ViewBlocksColumn(
    request: AgentRequest,
    replica: Replica,
    credentials: Credentials?,
    api: ZirkularApi,
    ticketCache: DemoTicketCache,
    links: MarkdownLinks,
    onOpenMedia: (key: String, swipe: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val blocks = remember(request.blocks) { request.parsedBlocks() }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        blocks.forEachIndexed { idx, block ->
            val key = "v$idx"
            when (block) {
                is DecisionBlock.Text -> {
                    Markdown(
                        source = block.text,
                        replica = replica,
                        credentials = credentials,
                        links = links,
                        style = Zk.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = Zk.colors.t2),
                    )
                }
                is DecisionBlock.Image -> ImageBlockCard(
                    block = block,
                    credentials = credentials,
                    onClick = { onOpenMedia(key, false) },
                )
                is DecisionBlock.Compare -> CompareBlockCard(
                    block = block,
                    credentials = credentials,
                    onOpen = { swipe -> onOpenMedia(key, swipe) },
                )
                is DecisionBlock.Demo -> DemoBlockCard(
                    block = block,
                    credentials = credentials,
                    api = api,
                    ticketCache = ticketCache,
                    onOpen = { onOpenMedia(key, false) },
                )
                else -> Unit
            }
        }
    }
}

@Composable
private fun ImageBlockCard(
    block: DecisionBlock.Image,
    credentials: Credentials?,
    onClick: () -> Unit,
) {
    val c = Zk.colors
    val shape = RoundedCornerShape(16.dp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(shape)
                .background(c.wash)
                .border(1.dp, c.line, shape)
                .clickable(role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            when (val pic = rememberPicture(credentials, attachmentHref(block.attachment))) {
                is PictureState.Ready -> Image(
                    pic.image,
                    block.caption ?: "Image",
                    Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    contentScale = ContentScale.FillWidth,
                )
                PictureState.Loading -> Box(Modifier.fillMaxWidth().height(180.dp), Alignment.Center) { ZkSpinner() }
                PictureState.Failed -> Box(Modifier.fillMaxWidth().height(120.dp), Alignment.Center) {
                    ZkText("Couldn’t load image", style = Zk.type.secondary, color = c.t3)
                }
            }
        }
        if (!block.caption.isNullOrEmpty()) {
            ZkText(block.caption, style = Zk.type.secondary, color = c.t3, maxLines = 3)
        }
    }
}

private val CompareCaptionMinWidth = 160.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompareBlockCard(
    block: DecisionBlock.Compare,
    credentials: Credentials?,
    onOpen: (swipe: Boolean) -> Unit,
) {
    val c = Zk.colors
    val shape = RoundedCornerShape(16.dp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("A" to block.a, "B" to block.b).forEach { (letter, pane) ->
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CompareBadge(letter)
                        ZkText(pane.label, style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium), color = c.t2)
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(shape)
                            .background(c.wash)
                            .border(1.dp, c.line, shape)
                            .clickable(role = Role.Button) { onOpen(false) },
                        contentAlignment = Alignment.Center,
                    ) {
                        when (val pic = rememberPicture(credentials, attachmentHref(pane.attachment))) {
                            is PictureState.Ready -> Image(
                                pic.image,
                                pane.label,
                                Modifier.fillMaxWidth().heightIn(max = 260.dp),
                                contentScale = ContentScale.FillWidth,
                            )
                            PictureState.Loading -> Box(Modifier.fillMaxWidth().height(160.dp), Alignment.Center) { ZkSpinner() }
                            PictureState.Failed -> Box(Modifier.fillMaxWidth().height(120.dp), Alignment.Center) {
                                ZkText("Failed", style = Zk.type.secondary, color = c.t3)
                            }
                        }
                    }
                }
            }
        }
        // The pill goes under the caption when the caption would get too narrow beside it.
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val caption = block.caption.orEmpty()
            ZkText(
                caption,
                Modifier
                    .align(Alignment.CenterVertically)
                    .weight(1f)
                    // The width FlowRow breaks the line by, whatever the longest word; the weight sets the real one.
                    .width(if (caption.isEmpty()) 0.dp else CompareCaptionMinWidth),
                style = Zk.type.secondary,
                color = c.t3,
                // Two lines at font size 1.0, as many more as the text grows.
                maxLines = (2 * LocalDensity.current.fontScale).roundToInt().coerceAtLeast(2),
            )
            Row(
                Modifier
                    .align(Alignment.CenterVertically)
                    .heightIn(min = 36.dp)
                    .clip(CircleShape)
                    .background(c.hover)
                    .clickable(role = Role.Button) { onOpen(true) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ZkIcon(ZkIcons.MoveHorizontal, tint = c.t2, size = 15.dp)
                ZkText("Swipe to compare", style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium), color = c.t2)
            }
        }
    }
}

@Composable
private fun DemoBlockCard(
    block: DecisionBlock.Demo,
    credentials: Credentials?,
    api: ZirkularApi,
    ticketCache: DemoTicketCache,
    onOpen: () -> Unit,
) {
    val c = Zk.colors
    val shape = RoundedCornerShape(18.dp)
    var previewUrl by remember(block.attachment) { mutableStateOf<String?>(null) }

    LaunchedEffect(block.attachment, credentials) {
        if (credentials == null) return@LaunchedEffect
        runCatching { ticketCache.urlFor(api, credentials, block.attachment) }
            .onSuccess { previewUrl = it }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(220.dp)
                .clip(shape)
                .background(c.wash)
                .border(1.dp, c.line, shape)
                .clickable(role = Role.Button, onClickLabel = "Try ${block.title ?: "demo"}", onClick = onOpen),
        ) {
            if (previewUrl != null) {
                SandboxedDemoWebView(
                    ticketUrl = previewUrl!!,
                    modifier = Modifier.fillMaxSize(),
                    interactive = false,
                )
            } else {
                Box(Modifier.fillMaxSize(), Alignment.Center) {
                    ZkIcon(
                        if (block.frame == DemoFrame.Phone) ZkIcons.Smartphone else ZkIcons.Monitor,
                        tint = c.t4,
                        size = 32.dp,
                    )
                }
            }
            // Intercept taps so the card opens the full-screen interactive viewer cleanly
            Box(Modifier.fillMaxSize().clickable(role = Role.Button, onClick = onOpen))
            Row(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(12.dp)
                    .heightIn(min = 34.dp)
                    .clip(CircleShape)
                    .background(c.ink)
                    .padding(start = 11.dp, end = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ZkIcon(ZkIcons.Play, tint = c.onInk, size = 14.dp)
                ZkText("Try it", style = Zk.type.secondary.copy(fontWeight = FontWeight.SemiBold), color = c.onInk)
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val caption = listOfNotNull(block.title, block.caption).joinToString(" · ").ifEmpty { "Interactive demo" }
            ZkText(caption, Modifier.weight(1f, fill = false), style = Zk.type.secondary, color = c.t3, maxLines = 2)
            SandboxBadge()
        }
    }
}

/**
 * Answer controls for a pending request (all 8 answer block types + own words / note). [onWriting] gets the field
 * that has the caret, or null once none has. While a picture is [uploading], a lone choice is picked and not sent.
 */
@Composable
fun AnswerControlsColumn(
    request: AgentRequest,
    draft: DecisionDraft,
    enabled: Boolean,
    agentShort: String,
    replica: Replica,
    credentials: Credentials?,
    api: ZirkularApi,
    ticketCache: DemoTicketCache,
    justSentOptionId: String?,
    onDraftChange: ((DecisionDraft) -> DecisionDraft) -> Unit,
    onDirectPickChoice: (blockId: String, optionId: String) -> Unit,
    onOpenOptionMedia: (OptionRef) -> Unit,
    onWriting: (AnswerWriting?) -> Unit,
    uploading: Boolean,
    pictures: (block: String?) -> FieldPictures,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    val blocks = remember(request.blocks) { answerBlocks(request) }
    val decision = remember(request.blocks) { approvalOf(request) }
    val onlyFreeText = remember(blocks) { blocks.isNotEmpty() && blocks.all { it is DecisionBlock.FreeText } }
    val hasWords = draft.words.isNotBlank()
    val dimControls = hasWords && decision == null
    val directSend = sendsOnPick(request) && !hasWords && !uploading
    var wordsOpen by rememberSaveable(request.id) { mutableStateOf(draft.words.isNotEmpty()) }

    fun setBlockValue(id: String, value: BlockValue) = onDraftChange { it.copy(values = it.values + (id to value)) }

    fun writingIn(field: FieldPictures) = { editor: EditorState? -> onWriting(editor?.let { AnswerWriting(it, field.pick) }) }

    Column(modifier.fillMaxWidth()) {
        ZkDivider()
        Spacer(Modifier.height(18.dp))

        Column(
            Modifier
                .fillMaxWidth()
                .alpha(if (dimControls) 0.38f else 1f),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            blocks.forEach { block ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (block !is DecisionBlock.Draft && block !is DecisionBlock.Approval && !block.label.isNullOrEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            ZkText(
                                block.label!!,
                                style = Zk.type.secondary.copy(fontWeight = FontWeight.SemiBold),
                                color = c.t1,
                            )
                            if (block is DecisionBlock.Multi && block.max != null) {
                                ZkText("at most ${block.max}", style = Zk.type.secondary, color = c.t4)
                            }
                        }
                    }

                    when (block) {
                        is DecisionBlock.Choice -> ChoiceControl(
                            block = block,
                            selectedOptionId = (draft.values[block.id] as? BlockValue.Choice)?.option ?: justSentOptionId,
                            justSent = justSentOptionId != null,
                            directSend = directSend,
                            enabled = enabled,
                            onSelect = { optId ->
                                if (directSend) {
                                    onDirectPickChoice(block.id, optId)
                                } else {
                                    setBlockValue(block.id, BlockValue.Choice(optId))
                                }
                            },
                        )
                        is DecisionBlock.Multi -> MultiControl(
                            block = block,
                            selected = (draft.values[block.id] as? BlockValue.Multi)?.options.orEmpty(),
                            enabled = enabled,
                            onChange = { next -> setBlockValue(block.id, BlockValue.Multi(next)) },
                        )
                        is DecisionBlock.Number -> NumberControl(
                            block = block,
                            value = (draft.values[block.id] as? BlockValue.Number)?.value ?: (block.suggested ?: block.min),
                            enabled = enabled,
                            onChange = { next -> setBlockValue(block.id, BlockValue.Number(next)) },
                        )
                        is DecisionBlock.Range -> {
                            val cur = draft.values[block.id] as? BlockValue.Range
                            RangeControl(
                                block = block,
                                lo = cur?.min ?: (block.suggested?.first ?: block.min),
                                hi = cur?.max ?: (block.suggested?.second ?: block.max),
                                enabled = enabled,
                                onChange = { lo, hi -> setBlockValue(block.id, BlockValue.Range(lo, hi)) },
                            )
                        }
                        is DecisionBlock.Variants -> VariantsControl(
                            block = block,
                            selectedOptionId = (draft.values[block.id] as? BlockValue.Variants)?.option,
                            enabled = enabled,
                            credentials = credentials,
                            api = api,
                            ticketCache = ticketCache,
                            onSelect = { optId -> setBlockValue(block.id, BlockValue.Variants(optId)) },
                            onOpenMedia = { optId -> onOpenOptionMedia(OptionRef(block.id, optId)) },
                        )
                        is DecisionBlock.FreeText -> AnswerEditorField(
                            id = "${request.id}/${block.id}",
                            value = (draft.values[block.id] as? BlockValue.FreeText)?.text.orEmpty(),
                            onChange = { t -> setBlockValue(block.id, BlockValue.FreeText(t)) },
                            onWriting = writingIn(pictures(block.id)),
                            placeholder = block.placeholder ?: "Your answer…",
                            enabled = enabled,
                            minHeight = 96.dp,
                            replica = replica,
                            credentials = credentials,
                            pictures = pictures(block.id),
                        )
                        is DecisionBlock.Approval -> ApprovalCard(block)
                        is DecisionBlock.Draft -> DraftDocControl(
                            block = block,
                            text = (draft.values[block.id] as? BlockValue.Draft)?.text ?: block.text,
                            enabled = enabled,
                            onChange = { t -> setBlockValue(block.id, BlockValue.Draft(approved = true, text = t)) },
                        )
                    }
                }
            }
        }

        if (!onlyFreeText) {
            Spacer(Modifier.height(14.dp))
            if (!wordsOpen && draft.words.isEmpty()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(enabled = enabled, role = Role.Button) { wordsOpen = true }
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ZkIcon(ZkIcons.MessageSquare, tint = c.t3, size = 16.dp)
                    ZkText(
                        if (decision != null) "Add a note" else "Answer in your own words instead",
                        style = Zk.type.label.copy(fontSize = 14.sp),
                        color = c.t3,
                        maxLines = Int.MAX_VALUE,
                    )
                }
            } else {
                OwnWordsField(
                    id = "${request.id}/words",
                    words = draft.words,
                    asNote = decision != null,
                    agentShort = agentShort,
                    enabled = enabled,
                    replica = replica,
                    credentials = credentials,
                    onChange = { words -> onDraftChange { it.copy(words = words) } },
                    onWriting = writingIn(pictures(null)),
                    pictures = pictures(null),
                )
            }
        }
    }
}

/** The field for the human's own words, and what they do: go with a decision [asNote], or replace the choices. */
@Composable
private fun OwnWordsField(
    id: String,
    words: String,
    asNote: Boolean,
    agentShort: String,
    enabled: Boolean,
    replica: Replica,
    credentials: Credentials?,
    onChange: (String) -> Unit,
    onWriting: (EditorState?) -> Unit,
    pictures: FieldPictures,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        AnswerEditorField(
            id = id,
            value = words,
            onChange = onChange,
            onWriting = onWriting,
            placeholder = if (asNote) "A note for $agentShort…" else "Tell $agentShort in your own words…",
            enabled = enabled,
            minHeight = 72.dp,
            replica = replica,
            credentials = credentials,
            pictures = pictures,
        )
        ZkText(
            when {
                asNote -> "Goes with your decision."
                words.isNotBlank() -> "Your words replace the choices above."
                else -> "Instead of the choices above, if none fits."
            },
            style = Zk.type.caption,
            color = Zk.colors.t3,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChoiceControl(
    block: DecisionBlock.Choice,
    selectedOptionId: String?,
    justSent: Boolean,
    directSend: Boolean,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    val c = Zk.colors
    val options = remember(block.options) { ordered(block.options) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { opt ->
            val on = opt.id == selectedOptionId
            val shape = RoundedCornerShape(14.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clip(shape)
                    .then(
                        if (on) {
                            Modifier.background(c.hover).border(1.5.dp, c.ink, shape)
                        } else {
                            Modifier
                        },
                    )
                    .clickable(enabled = enabled, role = Role.RadioButton) { onSelect(opt.id) }
                    .padding(horizontal = 12.dp, vertical = 13.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (on && justSent) {
                    Box(
                        Modifier.padding(top = 1.dp).size(20.dp).clip(CircleShape).background(c.ink),
                        contentAlignment = Alignment.Center,
                    ) {
                        ZkIcon(ZkIcons.Check, tint = c.onInk, size = 13.dp)
                    }
                } else {
                    RadioCircle(selected = on, modifier = Modifier.padding(top = 1.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ZkText(opt.label, style = Zk.type.label, color = c.t1, maxLines = 4)
                        if (opt.recommended) RecommendedBadge()
                    }
                    if (!opt.detail.isNullOrEmpty()) {
                        ZkText(opt.detail, style = Zk.type.secondary, color = c.t3, maxLines = 6)
                    }
                }
                if (directSend) {
                    ZkIcon(ZkIcons.CornerDownLeft, Modifier.padding(top = 2.dp), tint = c.t4, size = 16.dp)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MultiControl(
    block: DecisionBlock.Multi,
    selected: List<String>,
    enabled: Boolean,
    onChange: (List<String>) -> Unit,
) {
    val c = Zk.colors
    val options = remember(block.options) { ordered(block.options) }
    val full = block.max != null && selected.size >= block.max
    val recIds = remember(block.options) { block.options.filter { it.recommended }.map { it.id } }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEach { opt ->
            val on = opt.id in selected
            val rowEnabled = enabled && (on || !full)
            val shape = RoundedCornerShape(14.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .alpha(if (rowEnabled) 1f else 0.4f)
                    .clip(shape)
                    .then(
                        if (on) {
                            Modifier.background(c.hover).border(1.5.dp, c.ink, shape)
                        } else {
                            Modifier
                        },
                    )
                    .clickable(enabled = rowEnabled, role = Role.Checkbox) {
                        val next = if (on) selected.filterNot { it == opt.id } else selected + opt.id
                        onChange(next)
                    }
                    .padding(horizontal = 12.dp, vertical = 13.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier
                        .padding(top = 1.dp)
                        .size(20.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .then(
                            if (on) {
                                Modifier.background(c.ink)
                            } else {
                                Modifier.border(1.75.dp, c.t4, RoundedCornerShape(6.dp))
                            },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (on) ZkIcon(ZkIcons.Check, tint = c.onInk, size = 13.dp)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        ZkText(opt.label, style = Zk.type.label, color = c.t1, maxLines = 4)
                        if (opt.recommended) RecommendedBadge()
                    }
                    if (!opt.detail.isNullOrEmpty()) {
                        ZkText(opt.detail, style = Zk.type.secondary, color = c.t3, maxLines = 6)
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ZkText("${selected.size} of ${block.options.size} picked", style = Zk.type.secondary, color = c.t3)
            Spacer(Modifier.weight(1f))
            val canPickRec = recIds.isNotEmpty() &&
                (block.max == null || recIds.size <= block.max) &&
                recIds.toSet() != selected.toSet()
            if (canPickRec) {
                UnderlinedLink("Pick the recommended", enabled = enabled) { onChange(recIds) }
            }
            if (selected.isNotEmpty()) {
                UnderlinedLink("Clear", enabled = enabled) { onChange(emptyList()) }
            }
        }
    }
}

@Composable
private fun NumberControl(
    block: DecisionBlock.Number,
    value: Double,
    enabled: Boolean,
    onChange: (Double) -> Unit,
) {
    val c = Zk.colors
    val step = block.step ?: 1.0
    // What the user typed and the value it was typed against; kept only while the field has focus.
    var typed by remember(block.id) { mutableStateOf<TypedText?>(null) }
    val commitOf = { n: Double -> commitNumber(n, block.min, block.max, step) }
    val text = typed?.let { typedTextToShow(it.text, it.at, value, rawNumberString(value), commitOf) }
        ?: rawNumberString(value)

    fun setClamped(n: Double) {
        onChange(commitOf(n))
    }

    val pillWidth = stepperPillWidth(block)
    // The field is as wide as what it holds, so the unit sits right beside the value, centered with it.
    val measurer = rememberTextMeasurer()
    val valueStyle = Zk.type.headline
    val density = LocalDensity.current
    val fieldWidth = remember(text, valueStyle, density) {
        with(density) { measurer.measure(text, valueStyle).size.width.toDp() } + STEPPER_CARET_SLACK
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            // Stepper pill: one width for every value of the block, so it does not jump as the value grows.
            Row(
                Modifier
                    .width(pillWidth)
                    .height(STEPPER_HEIGHT)
                    .clip(CircleShape)
                    .background(c.wash)
                    .border(1.dp, c.line, CircleShape),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(enabled = enabled && value > block.min, role = Role.Button, onClickLabel = "Less") {
                            setClamped(value - step)
                        }
                        .semantics { contentDescription = "Less" },
                    contentAlignment = Alignment.Center,
                ) {
                    ZkIcon(ZkIcons.Minus, tint = if (enabled && value > block.min) c.t1 else c.t4, size = 18.dp)
                }
                Row(
                    Modifier.weight(1f).padding(horizontal = STEPPER_VALUE_PAD),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(STEPPER_UNIT_GAP, Alignment.CenterHorizontally),
                ) {
                    if (isPrefixUnit(block.unit)) {
                        ZkText(block.unit!!, style = Zk.type.secondary, color = c.t3)
                    }
                    BasicTextField(
                        value = text,
                        onValueChange = { raw ->
                            typed = TypedText(raw, value)
                            parseTypedNumber(raw)?.let { n -> onChange(commitOf(n)) }
                        },
                        enabled = enabled,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        textStyle = Zk.type.headline.copy(color = c.t1, textAlign = TextAlign.Center),
                        cursorBrush = SolidColor(c.ink),
                        modifier = Modifier.width(fieldWidth).undoPastKeyboard().onFocusChanged { if (!it.isFocused) typed = null },
                    )
                    if (!block.unit.isNullOrEmpty() && !isPrefixUnit(block.unit)) {
                        ZkText(block.unit, style = Zk.type.secondary, color = c.t3)
                    }
                }
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .clickable(enabled = enabled && value < block.max, role = Role.Button, onClickLabel = "More") {
                            setClamped(value + step)
                        }
                        .semantics { contentDescription = "More" },
                    contentAlignment = Alignment.Center,
                ) {
                    ZkIcon(ZkIcons.Plus, tint = if (enabled && value < block.max) c.t1 else c.t4, size = 18.dp)
                }
            }
        }

        // Single-thumb slider with suggested vertical tick mark
        SingleSlider(
            value = value,
            min = block.min,
            max = block.max,
            suggested = block.suggested,
            enabled = enabled,
            onValueChange = { setClamped(it) },
        )

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            ZkText(formatValue(block.min, block.unit), style = Zk.type.caption, color = c.t4)
            if (block.suggested != null) {
                ZkText(
                    "Suggested ${formatValue(block.suggested, block.unit)}",
                    style = Zk.type.caption.copy(fontWeight = FontWeight.Medium),
                    color = c.t2,
                )
            }
            ZkText(formatValue(block.max, block.unit), style = Zk.type.caption, color = c.t4)
        }
        if (block.suggested != null && value != block.suggested) {
            UnderlinedLink("Use suggested", enabled = enabled) { setClamped(block.suggested) }
        }
    }
}

private val STEPPER_HEIGHT = 48.dp
private val STEPPER_VALUE_PAD = 4.dp
private val STEPPER_UNIT_GAP = 4.dp
private val STEPPER_CARET_SLACK = 4.dp

// Measured widths round to whole pixels; without this margin the unit can be clipped by a pixel or two.
private val STEPPER_FIT_SLACK = 4.dp

/** Wide enough for the widest value the block can hold with its unit, between the two buttons. */
@Composable
private fun stepperPillWidth(block: DecisionBlock.Number): Dp {
    val measurer = rememberTextMeasurer()
    val valueStyle = Zk.type.headline
    val unitStyle = Zk.type.secondary
    val density = LocalDensity.current
    return remember(block.min, block.max, block.step, block.unit, valueStyle, unitStyle, density) {
        val step = block.step ?: 1.0
        val samples = listOf(block.min, block.max, block.min + step, block.max - step)
            .map { rawNumberString(clampDouble(snapDouble(it, step, block.min), block.min, block.max)) }
        val widestValue = samples.maxOf { measurer.measure(it, valueStyle).size.width }
        val unitWidth = block.unit?.takeIf { it.isNotEmpty() }?.let { measurer.measure(it, unitStyle).size.width } ?: 0
        with(density) {
            val unitPart = if (unitWidth > 0) unitWidth.toDp() + STEPPER_UNIT_GAP else 0.dp
            STEPPER_HEIGHT * 2 + STEPPER_VALUE_PAD * 2 + widestValue.toDp() + STEPPER_CARET_SLACK + unitPart + STEPPER_FIT_SLACK
        }
    }
}

@Composable
private fun SingleSlider(
    value: Double,
    min: Double,
    max: Double,
    suggested: Double?,
    enabled: Boolean,
    onValueChange: (Double) -> Unit,
) {
    val c = Zk.colors
    val span = (max - min).coerceAtLeast(1e-9)
    val frac = ((value - min) / span).toFloat().coerceIn(0f, 1f)
    val sugFrac = suggested?.let { ((it - min) / span).toFloat().coerceIn(0f, 1f) }

    Box(
        Modifier
            .fillMaxWidth()
            .height(36.dp)
            .pointerInput(min, max, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { pos ->
                    val pad = 14.dp.toPx()
                    val usable = (size.width - pad * 2).coerceAtLeast(1f)
                    val f = ((pos.x - pad) / usable).coerceIn(0f, 1f)
                    onValueChange(min + f * span)
                }
            }
            .pointerInput(min, max, enabled) {
                if (!enabled) return@pointerInput
                detectHorizontalDragGestures { change, _ ->
                    change.consume()
                    val pad = 14.dp.toPx()
                    val usable = (size.width - pad * 2).coerceAtLeast(1f)
                    val f = ((change.position.x - pad) / usable).coerceIn(0f, 1f)
                    onValueChange(min + f * span)
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val pad = 14.dp.toPx()
            val cy = size.height / 2f
            val trackW = (size.width - pad * 2).coerceAtLeast(1f)
            val trackH = 4.dp.toPx()
            drawRoundRect(
                color = c.line2,
                topLeft = Offset(pad, cy - trackH / 2f),
                size = Size(trackW, trackH),
                cornerRadius = CornerRadius(trackH / 2f),
            )
            drawRoundRect(
                color = c.ink,
                topLeft = Offset(pad, cy - trackH / 2f),
                size = Size(trackW * frac, trackH),
                cornerRadius = CornerRadius(trackH / 2f),
            )
            if (sugFrac != null) {
                val sx = pad + trackW * sugFrac
                drawLine(c.t1, Offset(sx, cy - 9.dp.toPx()), Offset(sx, cy + 9.dp.toPx()), strokeWidth = 2.dp.toPx())
            }
            val thumbX = pad + trackW * frac
            val r = 13.dp.toPx()
            drawCircle(c.surface, radius = r, center = Offset(thumbX, cy))
            drawCircle(c.ink, radius = r, center = Offset(thumbX, cy), style = Stroke(width = 1.75.dp.toPx()))
        }
    }
}

@Composable
private fun RangeControl(
    block: DecisionBlock.Range,
    lo: Double,
    hi: Double,
    enabled: Boolean,
    onChange: (Double, Double) -> Unit,
) {
    val c = Zk.colors
    val step = block.step ?: 1.0
    // What the user typed and the value it was typed against; kept only while that field has focus.
    var loTyped by remember(block.id) { mutableStateOf<TypedText?>(null) }
    var hiTyped by remember(block.id) { mutableStateOf<TypedText?>(null) }
    val loText = loTyped?.let {
        typedTextToShow(it.text, it.at, lo, rawNumberString(lo)) { n -> commitRange(n, hi, block.min, block.max, step).first }
    } ?: rawNumberString(lo)
    val hiText = hiTyped?.let {
        typedTextToShow(it.text, it.at, hi, rawNumberString(hi)) { n -> commitRange(lo, n, block.min, block.max, step).second }
    } ?: rawNumberString(hi)
    val sug = block.suggested

    // The layout is settled by the widest value, not by the one being typed, so a field never moves under the finger.
    val widestValue = listOf(rawNumberString(block.min), rawNumberString(block.max)).maxBy { it.length }
    val suffix = block.unit?.takeUnless { it.isEmpty() || isPrefixUnit(it) }

    fun put(a: Double, z: Double) {
        val (nextLo, nextHi) = commitRange(a, z, block.min, block.max, step)
        onChange(nextLo, nextHi)
    }

    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val room = maxWidth
        val measurer = rememberTextMeasurer()
        val density = LocalDensity.current
        fun widthOf(text: String, style: TextStyle) = with(density) { measurer.measure(text, style).size.width.toDp() }

        // "From" is the longer label: both fields wrap their unit alike.
        val beside = widthOf("From", Zk.type.caption) + widthOf(widestValue, Zk.type.heading) + RANGE_BOX_CHROME
        val halfWidth = (room - widthOf("–", Zk.type.body) - 16.dp) / 2
        val longestWord = suffix?.split(' ')?.maxOf { widthOf(it, Zk.type.secondary) }
        val stacked = longestWord != null && beside + longestWord > halfWidth
        val unitRoom = ((if (stacked) room else halfWidth) - beside).coerceAtLeast(RANGE_UNIT_MIN)

        val from: @Composable (Modifier) -> Unit = { modifier ->
            RangeBoxField(
                label = "From",
                value = loText,
                unit = block.unit,
                unitRoom = unitRoom,
                enabled = enabled,
                onValueChange = { raw ->
                    loTyped = TypedText(raw, lo)
                    parseTypedNumber(raw)?.let { n -> put(n, hi) }
                },
                onFocusLost = { loTyped = null },
                modifier = modifier,
            )
        }
        val to: @Composable (Modifier) -> Unit = { modifier ->
            RangeBoxField(
                label = "To",
                value = hiText,
                unit = block.unit,
                unitRoom = unitRoom,
                enabled = enabled,
                onValueChange = { raw ->
                    hiTyped = TypedText(raw, hi)
                    parseTypedNumber(raw)?.let { n -> put(lo, n) }
                },
                onFocusLost = { hiTyped = null },
                modifier = modifier,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (stacked) {
                from(Modifier.fillMaxWidth())
                to(Modifier.fillMaxWidth())
            } else {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    from(Modifier.weight(1f))
                    ZkText("–", style = Zk.type.body, color = c.t4)
                    to(Modifier.weight(1f))
                }
            }

            DualSlider(
                lo = lo,
                hi = hi,
                min = block.min,
                max = block.max,
                step = step,
                suggested = sug,
                enabled = enabled,
                onRangeChange = { a, z -> put(a, z) },
            )

            val least = formatValue(block.min, block.unit)
            val most = formatValue(block.max, block.unit)
            val advice = sug?.let { "Suggested ${formatValue(it.first, block.unit)}–${formatValue(it.second, block.unit)}" }
            val advised = advice?.let { if (lo == sug.first && hi == sug.second) "$it ✓" else it }
            val adviceStyle = Zk.type.caption.copy(fontWeight = FontWeight.Medium)
            // Measured with the tick, so that reaching the suggestion does not move it.
            val inOneLine = widthOf(least, Zk.type.caption) + widthOf(most, Zk.type.caption) +
                (advice?.let { widthOf("$it ✓", adviceStyle) + 16.dp } ?: 0.dp) <= room
            if (inOneLine) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    ZkText(least, style = Zk.type.caption, color = c.t4)
                    if (advised != null) ZkText(advised, style = adviceStyle, color = c.t2)
                    ZkText(most, style = Zk.type.caption, color = c.t4)
                }
            } else {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    ZkText(least, style = Zk.type.caption, color = c.t4, maxLines = 3)
                    ZkText(most, style = Zk.type.caption, color = c.t4, maxLines = 3)
                }
                if (advised != null) {
                    ZkText(advised, Modifier.fillMaxWidth(), style = adviceStyle, color = c.t2, maxLines = 6, align = TextAlign.Center)
                }
            }
            if (sug != null && (lo != sug.first || hi != sug.second)) {
                UnderlinedLink("Use suggested", enabled = enabled) { put(sug.first, sug.second) }
            }
        }
    }
}

@Composable
private fun RangeBoxField(
    label: String,
    value: String,
    unit: String?,
    unitRoom: Dp,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    onFocusLost: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(c.wash)
            .border(1.dp, c.line, shape)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ZkText(label, style = Zk.type.caption, color = c.t3)
        if (isPrefixUnit(unit)) ZkText(unit!!, style = Zk.type.secondary, color = c.t3)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            textStyle = Zk.type.heading.copy(color = c.t1),
            cursorBrush = SolidColor(c.ink),
            modifier = Modifier.weight(1f).undoPastKeyboard().onFocusChanged { if (!it.isFocused) onFocusLost() },
        )
        if (!unit.isNullOrEmpty() && !isPrefixUnit(unit)) {
            // A long unit wraps in what the label and the number leave, so that the number is never cut.
            ZkText(unit, Modifier.widthIn(max = unitRoom), style = Zk.type.secondary, color = c.t3, maxLines = 3, align = TextAlign.End)
        }
    }
}

/** What a range field holds besides its texts: the side padding, two gaps and the cursor. */
private val RANGE_BOX_CHROME = 36.dp

private val RANGE_UNIT_MIN = 40.dp

@Composable
private fun DualSlider(
    lo: Double,
    hi: Double,
    min: Double,
    max: Double,
    step: Double,
    suggested: Pair<Double, Double>?,
    enabled: Boolean,
    onRangeChange: (Double, Double) -> Unit,
) {
    val c = Zk.colors
    val span = (max - min).coerceAtLeast(1e-9)
    val loF = ((lo - min) / span).toFloat().coerceIn(0f, 1f)
    val hiF = ((hi - min) / span).toFloat().coerceIn(0f, 1f)
    val sugF = suggested?.let {
        ((it.first - min) / span).toFloat().coerceIn(0f, 1f) to ((it.second - min) / span).toFloat().coerceIn(0f, 1f)
    }
    // The gesture outlives each value it sets: keyed on the values, it would restart after the first step.
    val range by rememberUpdatedState(lo to hi)
    val onRange by rememberUpdatedState(onRangeChange)
    var handle by remember { mutableStateOf(RangeHandle.Lo) }

    fun moveTo(x: Float, width: Float, pad: Float, pick: Boolean) {
        val v = sliderValueAt(x, width, pad, min, max)
        val (a, z) = range
        if (pick) handle = nearestHandle(v, a, z)
        val (nextLo, nextHi) = moveHandle(handle, v, a, z, min, max, step)
        if (nextLo != a || nextHi != z) onRange(nextLo, nextHi)
    }

    Box(
        Modifier
            .fillMaxWidth()
            .height(36.dp)
            .pointerInput(min, max, step, enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    moveTo(offset.x, size.width.toFloat(), SLIDER_PAD.toPx(), pick = true)
                }
            }
            .pointerInput(min, max, step, enabled) {
                if (!enabled) return@pointerInput
                // Stacked handles give up the one the finger first moves toward; after that a drag keeps
                // its handle, which stops at the other one instead of handing the finger over.
                var stacked = false
                detectHorizontalDragGestures(
                    onDragStart = { start ->
                        val v = sliderValueAt(start.x, size.width.toFloat(), SLIDER_PAD.toPx(), min, max)
                        stacked = range.first == range.second
                        handle = nearestHandle(v, range.first, range.second)
                    },
                    onHorizontalDrag = { change, dx ->
                        change.consume()
                        if (stacked && dx != 0f) {
                            handle = if (dx > 0f) RangeHandle.Hi else RangeHandle.Lo
                            stacked = false
                        }
                        moveTo(change.position.x, size.width.toFloat(), SLIDER_PAD.toPx(), pick = false)
                    },
                )
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val pad = SLIDER_PAD.toPx()
            val cy = size.height / 2f
            val trackW = (size.width - pad * 2).coerceAtLeast(1f)
            val trackH = 4.dp.toPx()
            drawRoundRect(
                color = c.line2,
                topLeft = Offset(pad, cy - trackH / 2f),
                size = Size(trackW, trackH),
                cornerRadius = CornerRadius(trackH / 2f),
            )
            if (sugF != null) {
                val bandX = pad + trackW * sugF.first
                val bandW = (trackW * (sugF.second - sugF.first)).coerceAtLeast(4.dp.toPx())
                drawRoundRect(
                    color = c.t4,
                    topLeft = Offset(bandX, cy - 6.dp.toPx()),
                    size = Size(bandW, 12.dp.toPx()),
                    cornerRadius = CornerRadius(6.dp.toPx()),
                    style = Stroke(width = 1.dp.toPx()),
                )
            }
            val startX = pad + trackW * loF
            val endX = pad + trackW * hiF
            drawRoundRect(
                color = c.ink,
                topLeft = Offset(startX, cy - trackH / 2f),
                size = Size((endX - startX).coerceAtLeast(2f), trackH),
                cornerRadius = CornerRadius(trackH / 2f),
            )
            val r = 13.dp.toPx()
            listOf(startX, endX).forEach { tx ->
                drawCircle(c.surface, radius = r, center = Offset(tx, cy))
                drawCircle(c.ink, radius = r, center = Offset(tx, cy), style = Stroke(width = 1.75.dp.toPx()))
            }
        }
    }
}

@Composable
private fun VariantsControl(
    block: DecisionBlock.Variants,
    selectedOptionId: String?,
    enabled: Boolean,
    credentials: Credentials?,
    api: ZirkularApi,
    ticketCache: DemoTicketCache,
    onSelect: (String) -> Unit,
    onOpenMedia: (optionId: String) -> Unit,
) {
    val options = remember(block.options) { ordered(block.options) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        options.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                pair.forEach { opt ->
                    VariantCard(
                        option = opt,
                        selected = opt.id == selectedOptionId,
                        enabled = enabled,
                        credentials = credentials,
                        api = api,
                        ticketCache = ticketCache,
                        onSelect = { onSelect(opt.id) },
                        onOpenMedia = { onOpenMedia(opt.id) },
                        modifier = Modifier.weight(1f),
                    )
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun VariantCard(
    option: VariantOption,
    selected: Boolean,
    enabled: Boolean,
    credentials: Credentials?,
    api: ZirkularApi,
    ticketCache: DemoTicketCache,
    onSelect: () -> Unit,
    onOpenMedia: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    val cardShape = RoundedCornerShape(16.dp)
    val mediaShape = RoundedCornerShape(11.dp)
    var demoUrl by remember(option.demo) { mutableStateOf<String?>(null) }

    if (option.image == null && option.demo != null) {
        LaunchedEffect(option.demo, credentials) {
            if (credentials != null) {
                runCatching { ticketCache.urlFor(api, credentials, option.demo) }
                    .onSuccess { demoUrl = it }
            }
        }
    }

    Column(
        modifier
            .clip(cardShape)
            .then(
                if (selected) {
                    Modifier.background(c.hover).border(1.5.dp, c.ink, cardShape)
                } else {
                    Modifier
                },
            )
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onSelect)
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(3f / 4f)
                .clip(mediaShape)
                .background(c.wash)
                .border(1.dp, c.line, mediaShape),
        ) {
            when {
                option.image != null -> {
                    when (val pic = rememberPicture(credentials, attachmentHref(option.image))) {
                        is PictureState.Ready -> Image(
                            pic.image,
                            option.label,
                            Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            alignment = Alignment.TopCenter,
                        )
                        PictureState.Loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { ZkSpinner() }
                        PictureState.Failed -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                            ZkIcon(ZkIcons.Image, tint = c.t4, size = 24.dp)
                        }
                    }
                }
                demoUrl != null -> {
                    SandboxedDemoWebView(demoUrl!!, Modifier.fillMaxSize(), interactive = false)
                    Box(Modifier.fillMaxSize().clickable(enabled = enabled, onClick = onSelect))
                }
                else -> {
                    Box(Modifier.fillMaxSize(), Alignment.Center) {
                        ZkIcon(ZkIcons.AppWindow, tint = c.t4, size = 24.dp)
                    }
                }
            }
            // Top-right expand / Try pill
            Row(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .heightIn(min = 30.dp)
                    .clip(CircleShape)
                    .background(Color(0xD118181B))
                    .clickable(role = Role.Button, onClickLabel = if (option.demo != null) "Try ${option.label}" else "View ${option.label}", onClick = onOpenMedia)
                    .padding(horizontal = if (option.demo != null) 9.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ZkIcon(if (option.demo != null) ZkIcons.Play else ZkIcons.Maximize2, tint = Color.White, size = 13.dp)
                if (option.demo != null) {
                    ZkText("Try", style = Zk.type.caption.copy(fontWeight = FontWeight.SemiBold), color = Color.White)
                }
            }
        }
        Column(Modifier.padding(horizontal = 4.dp, vertical = 2.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RadioCircle(selected = selected, sizeDp = 18)
                ZkText(option.label, style = Zk.type.label.copy(fontSize = 14.sp), color = c.t1, maxLines = 2)
            }
            if (option.recommended) RecommendedBadge()
            if (!option.detail.isNullOrEmpty()) {
                ZkText(option.detail, style = Zk.type.caption, color = c.t3, maxLines = 3)
            }
        }
    }
}

@Composable
private fun ApprovalCard(block: DecisionBlock.Approval) {
    val c = Zk.colors
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.wash)
            .border(1.dp, c.line, shape)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(c.bg)
                .border(1.dp, c.line, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            ZkIcon(ZkIcons.ThumbsUp, tint = c.t2, size = 18.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            ZkText(
                block.label ?: "Approve",
                style = Zk.type.label.copy(fontWeight = FontWeight.SemiBold),
                color = c.t1,
                maxLines = 2,
            )
            ZkText(
                "Approve or reject below. A note is optional.",
                style = Zk.type.secondary,
                color = c.t3,
                maxLines = 2,
            )
        }
    }
}

@Composable
private fun DraftDocControl(
    block: DecisionBlock.Draft,
    text: String,
    enabled: Boolean,
    onChange: (String) -> Unit,
) {
    val c = Zk.colors
    val shape = RoundedCornerShape(18.dp)
    val changes = remember(block.text, text) { changeCount(block.text, text) }
    var showDiff by remember(block.id) { mutableStateOf(false) }
    if (changes == 0 && showDiff) showDiff = false

    val icon = if (block.format == DraftFormat.Email) ZkIcons.Mail else ZkIcons.FileText
    val title = if (block.format == DraftFormat.Email) "Email" else "Draft"

    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.bg)
            .border(1.dp, c.line2, shape),
    ) {
        // Header
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ZkIcon(icon, tint = c.t3, size = 16.dp)
            ZkText(title, style = Zk.type.secondary.copy(fontWeight = FontWeight.SemiBold), color = c.t1)
            Spacer(Modifier.weight(1f))
            if (changes > 0) {
                ZkText(
                    plural(changes, "change"),
                    style = Zk.type.secondary.copy(fontWeight = FontWeight.SemiBold),
                    color = c.t1,
                )
                UnderlinedLink(if (showDiff) "Edit" else "Show changes", enabled = true) { showDiff = !showDiff }
                UnderlinedLink("Reset", enabled = enabled) {
                    showDiff = false
                    onChange(block.text)
                }
            } else {
                ZkIcon(ZkIcons.Pencil, tint = c.t3, size = 14.dp)
                ZkText("Tap to edit", style = Zk.type.secondary, color = c.t3)
            }
        }
        ZkDivider()

        // Meta lines (To, Subject, etc.)
        if (block.meta.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                block.meta.forEach { m ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ZkText(m.label, Modifier.width(60.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)), style = Zk.type.secondary, color = c.t3)
                        ZkText(
                            m.value,
                            Modifier.weight(1f),
                            style = Zk.type.secondary.copy(fontWeight = FontWeight.Medium),
                            color = c.t1,
                            maxLines = 2,
                        )
                    }
                }
            }
            ZkDivider()
        }

        // Body: editor or word-level diff
        if (showDiff) {
            WordDiffText(
                before = block.text,
                after = text,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
            )
        } else {
            BasicTextField(
                value = text,
                onValueChange = onChange,
                enabled = enabled,
                textStyle = Zk.type.body.copy(fontSize = 15.sp, lineHeight = 23.sp, color = c.t1),
                cursorBrush = SolidColor(c.ink),
                modifier = Modifier
                    .fillMaxWidth()
                    .undoPastKeyboard()
                    .heightIn(min = 180.dp)
                    .padding(horizontal = 14.dp, vertical = 14.dp),
            )
        }
    }
}

@Composable
fun WordDiffText(before: String, after: String, modifier: Modifier = Modifier) {
    val pieces = remember(before, after) { wordDiff(before, after) }
    DiffPiecesText(pieces, Zk.type.body.copy(fontSize = 15.sp, lineHeight = 23.sp), modifier)
}

private const val THIN_SPACE = "\u2009"

/** The marks of a diff: what was added highlighted, what was removed struck through. */
@Composable
fun DiffPiecesText(pieces: List<DiffPiece>, style: TextStyle, modifier: Modifier = Modifier) {
    val c = Zk.colors
    val annotated = remember(pieces, c.isDark) {
        buildAnnotatedString {
            var previous: DiffPiece? = null
            for (p in pieces) {
                // A replacement reads removed then added: keep the two words apart, as the web's margin does.
                val replaced = previous?.takeIf { it.op == DiffOp.Del && p.op == DiffOp.Add }
                if (replaced != null && !replaced.text.endsWith('\n')) append(THIN_SPACE)
                previous = p
                when (p.op) {
                    DiffOp.Same -> withStyle(SpanStyle(color = c.t2)) { append(p.text) }
                    DiffOp.Del -> withStyle(SpanStyle(color = c.t4, textDecoration = TextDecoration.LineThrough)) { append(p.text) }
                    DiffOp.Add -> withStyle(
                        SpanStyle(
                            color = c.t1,
                            fontWeight = FontWeight.SemiBold,
                            background = c.sel,
                            textDecoration = TextDecoration.Underline,
                        ),
                    ) { append(p.text) }
                }
            }
        }
    }
    BasicText(annotated, modifier, style = style)
}

@Composable
private fun RadioCircle(selected: Boolean, sizeDp: Int = 20, modifier: Modifier = Modifier) {
    val c = Zk.colors
    Box(
        modifier
            .size(sizeDp.dp)
            .clip(CircleShape)
            .border(1.75.dp, if (selected) c.ink else c.t4, CircleShape)
            .then(if (selected) Modifier.background(c.hover) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Box(Modifier.size((sizeDp * 0.5f).dp).clip(CircleShape).background(c.ink))
        }
    }
}

@Composable
private fun UnderlinedLink(label: String, enabled: Boolean, onClick: () -> Unit) {
    val c = Zk.colors
    BasicText(
        text = label,
        style = Zk.type.secondary.copy(
            fontWeight = FontWeight.Medium,
            color = if (enabled) c.t1 else c.t4,
            textDecoration = TextDecoration.Underline,
        ),
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp),
    )
}

private const val SUMMARY_MAX_LINES = 3

/** A pill at the bar's one-line height; a taller bar keeps these corners, so its text stays inside. */
private val ACTION_BAR_SHAPE = RoundedCornerShape(30.dp)

/** Floating bottom action bar on single request screens (`02`, `03`, `04`). */
@Composable
fun RequestFloatingActionBar(
    request: AgentRequest,
    draft: DecisionDraft,
    canWrite: Boolean,
    sending: Boolean,
    uploading: Boolean,
    onSend: () -> Unit,
    onDecide: (approved: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val decision = remember(request.blocks) { approvalOf(request) }
    if (decision == null && sendsOnPick(request) && draft.words.isBlank() && !uploading) return

    val c = Zk.colors
    val shape = ACTION_BAR_SHAPE
    Row(
        modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 12.dp, vertical = 12.dp)
            .toastsStayAbove()
            .heightIn(min = 60.dp)
            .zkFloating(shape, lift = 0.7f)
            .padding(
                start = if (decision != null) 6.dp else 20.dp,
                end = 6.dp,
                top = 6.dp,
                bottom = 6.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ActionBarInner(request, draft, decision, canWrite, sending, uploading, compact = false, onSend = onSend, onDecide = onDecide)
    }
}

/** Inline action bar at the bottom of an expanded bundle line. */
@Composable
fun InlineRequestActionBar(
    request: AgentRequest,
    draft: DecisionDraft,
    canWrite: Boolean,
    sending: Boolean,
    uploading: Boolean,
    onSend: () -> Unit,
    onDecide: (approved: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val decision = remember(request.blocks) { approvalOf(request) }
    if (decision == null && sendsOnPick(request) && draft.words.isBlank() && !uploading) return

    val c = Zk.colors
    Row(
        modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .clip(ACTION_BAR_SHAPE)
            .background(c.wash)
            .padding(
                start = if (decision != null) 6.dp else 14.dp,
                end = 6.dp,
                top = 6.dp,
                bottom = 6.dp,
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ActionBarInner(request, draft, decision, canWrite, sending, uploading, compact = true, onSend = onSend, onDecide = onDecide)
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.ActionBarInner(
    request: AgentRequest,
    draft: DecisionDraft,
    decision: DecisionBlock.Answer?,
    canWrite: Boolean,
    sending: Boolean,
    uploading: Boolean,
    compact: Boolean,
    onSend: () -> Unit,
    onDecide: (approved: Boolean) -> Unit,
) {
    val c = Zk.colors
    if (decision != null) {
        val canDecide = canWrite && !sending && !uploading
        val changes = if (decision is DecisionBlock.Draft) {
            val text = (draft.values[decision.id] as? BlockValue.Draft)?.text ?: decision.text
            changeCount(decision.text, text)
        } else {
            0
        }
        val approveLabel = when {
            changes > 0 -> "Approve · ${plural(changes, "change")}"
            decision is DecisionBlock.Draft -> "Approve as written"
            else -> "Approve"
        }
        Row(
            Modifier
                .weight(1f)
                .height(48.dp)
                .alpha(if (canDecide) 1f else 0.45f)
                .clip(CircleShape)
                .background(c.hover)
                .clickable(enabled = canDecide, role = Role.Button) { onDecide(false) }
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            ZkIcon(ZkIcons.X, tint = c.t1, size = 16.dp)
            ZkText("Reject", style = Zk.type.label.copy(fontWeight = FontWeight.SemiBold), color = c.t1)
        }
        Row(
            Modifier
                .weight(1.6f)
                .height(48.dp)
                .alpha(if (canDecide) 1f else 0.45f)
                .clip(CircleShape)
                .background(c.ink)
                .clickable(enabled = canDecide, role = Role.Button) { onDecide(true) }
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            if (sending) {
                ZkSpinner(color = c.onInk, size = 16.dp)
            } else {
                ZkIcon(ZkIcons.Check, tint = c.onInk, size = 16.dp)
            }
            ZkText(approveLabel, style = Zk.type.label.copy(fontWeight = FontWeight.SemiBold), color = c.onInk)
        }
    } else {
        val summary = remember(request.blocks, draft, uploading) { liveSummary(request, draft, uploading) }
        Row(
            Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (summary.ready) ZkIcon(ZkIcons.Check, tint = c.t1, size = 16.dp)
            ZkText(
                summary.text,
                style = Zk.type.label.copy(
                    fontSize = 14.sp,
                    fontWeight = if (summary.ready) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (summary.ready) c.t1 else c.t4,
                maxLines = SUMMARY_MAX_LINES,
            )
        }
        val canSend = canWrite && summary.ready && !sending
        Row(
            Modifier
                .height(48.dp)
                .clip(CircleShape)
                .background(if (canSend) c.ink else c.hover)
                .clickable(enabled = canSend, role = Role.Button, onClick = onSend)
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (sending) {
                ZkSpinner(color = if (canSend) c.onInk else c.t4, size = 16.dp)
            } else {
                ZkText(
                    "Send",
                    style = Zk.type.label.copy(fontWeight = FontWeight.SemiBold),
                    color = if (canSend) c.onInk else c.t4,
                )
                if (!compact) ZkIcon(ZkIcons.ArrowUp, tint = if (canSend) c.onInk else c.t4, size = 16.dp)
            }
        }
    }
}

/** Answered state view: what was decided, optional Reopen within 10 min, activity preview, and agent JSON. */
@Composable
fun AnsweredRequestView(
    request: AgentRequest,
    answer: Answer,
    settled: AgentRequest?,
    replica: Replica,
    me: String,
    now: Long,
    canWrite: Boolean,
    credentials: Credentials?,
    links: MarkdownLinks,
    onReopen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Zk.colors
    val by = replica.members[answer.by]
    val quote = @Composable { text: String -> AnswerQuote(text, replica, credentials, links) }
    val from = replica.members[request.from]
    val mine = answer.by == me
    val reopenAllowed = canWrite && mayReopen(answer, me, now)
    val blocks = remember(request.blocks) { answerBlocks(request) }
    val values = remember(answer.values) { answer.parsedValues() }
    var showJson by remember(request.id) { mutableStateOf(false) }

    Column(modifier.fillMaxWidth()) {
        ZkDivider()
        Spacer(Modifier.height(16.dp))

        // Header
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (by != null) ZkAvatar(by, size = 20.dp)
            val whoText = when {
                answer.via == Answer.VIA_ELSEWHERE -> {
                    val where = answer.where?.takeIf { it.isNotEmpty() }?.let { " · $it" }.orEmpty()
                    "${by?.short ?: "Someone"} recorded an answer given elsewhere$where · ${relTimeLong(answer.at, now)}"
                }
                else -> {
                    val wordsNote = if (!answer.words.isNullOrEmpty()) {
                        " · in ${if (mine) "your" else "their"} own words"
                    } else {
                        ""
                    }
                    "${if (mine) "You" else (by?.short ?: "Someone")} answered ${relTimeLong(answer.at, now)}$wordsNote"
                }
            }
            ZkText(whoText, Modifier.weight(1f), style = Zk.type.secondary, color = c.t3, maxLines = 3)
            if (reopenAllowed) {
                Row(
                    Modifier
                        .heightIn(min = 36.dp)
                        .clip(CircleShape)
                        .background(c.hover)
                        .clickable(role = Role.Button, onClick = onReopen)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    ZkIcon(ZkIcons.Undo2, tint = c.t1, size = 15.dp)
                    ZkText("Reopen", style = Zk.type.secondary.copy(fontWeight = FontWeight.SemiBold), color = c.t1)
                }
            }
        }

        Spacer(Modifier.height(14.dp))

        // Answer blocks: only read, so they select
        SelectionContainer {
            if (!answer.words.isNullOrEmpty()) {
                quote(answer.words)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    blocks.forEach { b ->
                        val v = values[b.id] ?: return@forEach
                        BlockAnswerCard(b, v, replica, credentials, links)

                        if (b is DecisionBlock.Draft && v is BlockValue.Draft && v.approved) {
                            val finalText = v.text ?: b.text
                            if (changeCount(b.text, finalText) > 0) {
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(16.dp))
                                        .border(1.dp, c.line2, RoundedCornerShape(16.dp)),
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        ZkIcon(if (b.format == DraftFormat.Email) ZkIcons.Mail else ZkIcons.FileText, tint = c.t3, size = 15.dp)
                                        ZkText(if (b.format == DraftFormat.Email) "Email" else "Draft", style = Zk.type.secondary.copy(fontWeight = FontWeight.SemiBold), color = c.t1)
                                    }
                                    ZkDivider()
                                    // A word diff copies its struck words too, so it is not selectable.
                                    DisableSelection { WordDiffText(b.text, finalText, Modifier.fillMaxWidth().padding(14.dp)) }
                                }
                            }
                        }

                        if (b is DecisionBlock.Variants && v is BlockValue.Variants) {
                            val opt = b.options.firstOrNull { it.id == v.option }
                            if (opt?.image != null) {
                                val pic = rememberPicture(credentials, attachmentHref(opt.image))
                                if (pic is PictureState.Ready) {
                                    Image(
                                        pic.image,
                                        opt.label,
                                        Modifier
                                            .fillMaxWidth(0.5f)
                                            .clip(RoundedCornerShape(12.dp))
                                            .border(1.dp, c.line, RoundedCornerShape(12.dp)),
                                        contentScale = ContentScale.FillWidth,
                                    )
                                }
                            }
                        }

                        val note = when (v) {
                            is BlockValue.Approval -> v.note
                            is BlockValue.Draft -> v.note
                            else -> null
                        }
                        if (!note.isNullOrEmpty()) quote(note)
                    }
                }
            }
        }

        // In issue activity preview
        Spacer(Modifier.height(16.dp))
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .border(1.dp, c.line, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ZkText("In ${request.issueKey}’s activity", style = Zk.type.caption, color = c.t4)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                if (by != null) ZkAvatar(by, size = 20.dp)
                val summary = summarize(request, answer).take(90)
                ZkText(
                    "${by?.short ?: "You"} answered ${from?.short ?: "the agent"}: ${request.title} → $summary",
                    style = Zk.type.secondary,
                    color = c.t2,
                    maxLines = 4,
                )
            }
        }

        // Collapsible JSON payload
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier
                .heightIn(min = 36.dp)
                .clip(RoundedCornerShape(10.dp))
                .clickable(role = Role.Button) { showJson = !showJson }
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ZkIcon(if (showJson) ZkIcons.ChevronDown else ZkIcons.ChevronRight, tint = c.t3, size = 15.dp)
            ZkText("What ${from?.short ?: "the agent"} receives", style = Zk.type.secondary, color = c.t3)
        }
        if (showJson) {
            val settledAns = settled?.answer
            if (settledAns != null) {
                val jsonObj = buildJsonObject {
                    put("id", settled.id)
                    put("state", settled.state)
                    put(
                        "answer",
                        buildJsonObject {
                            settledAns.values?.let { put("values", it) }
                            settledAns.words?.let { put("words", it) }
                            put("by", settledAns.by)
                            put("at", settledAns.at)
                        },
                    )
                }
                val pretty = PRETTY_JSON.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), jsonObj)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(c.wash)
                        .padding(12.dp),
                ) {
                    SelectionContainer {
                        BasicText(pretty, style = Zk.type.mono.copy(fontSize = 12.sp, lineHeight = 18.sp, color = c.t2))
                    }
                }
            } else {
                ZkText("On its way…", Modifier.padding(top = 4.dp, start = 4.dp), style = Zk.type.secondary, color = c.t4)
            }
        }
    }
}

/** What was decided for one block: words read as the Markdown they are, anything else in bold on a few lines. */
@Composable
private fun BlockAnswerCard(b: DecisionBlock.Answer, v: BlockValue, replica: Replica, credentials: Credentials?, links: MarkdownLinks) {
    val c = Zk.colors
    val approved = when (v) {
        is BlockValue.Approval -> v.approved
        is BlockValue.Draft -> v.approved
        else -> true
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.wash)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ZkIcon(if (approved) ZkIcons.Check else ZkIcons.X, Modifier.padding(top = 2.dp), tint = c.t1, size = 16.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (b !is DecisionBlock.Approval && b !is DecisionBlock.Draft && !b.label.isNullOrEmpty()) {
                ZkText(b.label!!, style = Zk.type.caption, color = c.t3)
            }
            if (v is BlockValue.FreeText) {
                Markdown(v.text, replica, credentials, links, style = Zk.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = c.t1))
            } else {
                ZkText(
                    blockSummary(b, v),
                    style = Zk.type.body.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                    color = c.t1,
                    maxLines = 8,
                )
            }
        }
    }
}

/** Words the human wrote, read as the Markdown they are, beside the bar of a quote. */
@Composable
private fun AnswerQuote(text: String, replica: Replica, credentials: Credentials?, links: MarkdownLinks) {
    val ink = Zk.colors.ink
    Box(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .drawBehind { drawRect(ink, size = Size(2.dp.toPx(), size.height)) }
            .padding(start = 14.dp),
    ) {
        Markdown(text, replica, credentials, links, style = Zk.type.body.copy(fontSize = 14.sp, color = Zk.colors.t2))
    }
}

/** What was answered to one request of a group, once its line is open. The web's `AnswerText`. */
@Composable
internal fun AnswerWritten(request: AgentRequest, replica: Replica, credentials: Credentials?, links: MarkdownLinks) {
    val said = remember(request) { endedText(request) }
    val style = Zk.type.body.copy(fontSize = 15.sp, lineHeight = 22.sp, color = Zk.colors.t1)
    said.line?.let { ZkText(it.ifEmpty { "Answered" }, style = style.copy(fontWeight = FontWeight.SemiBold), maxLines = Int.MAX_VALUE) }
    said.written.forEach { Markdown(it, replica, credentials, links, style = style) }
    said.note?.let { AnswerQuote(it, replica, credentials, links) }
    said.where?.let { ZkText(it, style = Zk.type.secondary, color = Zk.colors.t2, maxLines = Int.MAX_VALUE) }
}

@Composable
fun WithdrawnRequestView(request: AgentRequest, now: Long, modifier: Modifier = Modifier) {
    val c = Zk.colors
    Column(modifier.fillMaxWidth()) {
        ZkDivider()
        Spacer(Modifier.height(16.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(c.wash)
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ZkIcon(ZkIcons.X, tint = c.t3, size = 18.dp)
            Column(Modifier.weight(1f)) {
                val reason = request.withdrawal?.reason?.takeIf { it.isNotEmpty() }?.let { ": $it" }.orEmpty()
                ZkText("Withdrawn$reason", style = Zk.type.label, color = c.t2, maxLines = 4)
                request.withdrawal?.let {
                    ZkText(relTimeLong(it.at, now), style = Zk.type.caption, color = c.t4)
                }
            }
        }
    }
}

/** Text typed into a number field, and the field's value when it was typed. */
private data class TypedText(val text: String, val at: Double)

private fun rawNumberString(v: Double): String =
    if (v.isFinite() && kotlin.math.floor(v) == v) v.toLong().toString() else v.toString()
