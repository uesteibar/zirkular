package com.uesteibar.zirkular.gallery

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.uesteibar.zirkular.model.IssueStatus
import com.uesteibar.zirkular.replica.ConnectionState
import com.uesteibar.zirkular.replica.OFFLINE_WRITE_REASON
import com.uesteibar.zirkular.ui.components.ZkAction
import com.uesteibar.zirkular.ui.components.ZkBottomPill
import com.uesteibar.zirkular.ui.components.ZkButton
import com.uesteibar.zirkular.ui.components.ZkButtonKind
import com.uesteibar.zirkular.ui.components.ZkButtonLook
import com.uesteibar.zirkular.ui.components.ZkChip
import com.uesteibar.zirkular.ui.components.ZkChipLook
import com.uesteibar.zirkular.ui.components.ZkChipTray
import com.uesteibar.zirkular.ui.components.ZkConfirmSheet
import com.uesteibar.zirkular.ui.components.ZkEmptyState
import com.uesteibar.zirkular.ui.components.ZkIconButton
import com.uesteibar.zirkular.ui.components.ZkIconCluster
import com.uesteibar.zirkular.ui.components.ZkListSheet
import com.uesteibar.zirkular.ui.components.ZkMenuHeader
import com.uesteibar.zirkular.ui.components.ZkMenuRow
import com.uesteibar.zirkular.ui.components.ZkOfflineBanner
import com.uesteibar.zirkular.ui.components.ZkOfflineState
import com.uesteibar.zirkular.ui.components.ZkWriteDisabledNote
import com.uesteibar.zirkular.ui.components.ZkPickerCard
import com.uesteibar.zirkular.ui.components.ZkPickerCheckRow
import com.uesteibar.zirkular.ui.components.ZkPickerRow
import com.uesteibar.zirkular.ui.components.ZkPillTab
import com.uesteibar.zirkular.ui.components.ZkPopoverDivider
import com.uesteibar.zirkular.ui.components.ZkPopoverItem
import com.uesteibar.zirkular.ui.components.ZkPopoverMenu
import com.uesteibar.zirkular.ui.components.ZkRow
import com.uesteibar.zirkular.ui.components.ZkSearchButton
import com.uesteibar.zirkular.ui.components.ZkSearchField
import com.uesteibar.zirkular.ui.components.ZkSectionHeader
import com.uesteibar.zirkular.ui.components.ZkSegmentedTabs
import com.uesteibar.zirkular.ui.components.ZkSendButton
import com.uesteibar.zirkular.ui.components.ZkSheet
import com.uesteibar.zirkular.ui.components.ZkSheetBody
import com.uesteibar.zirkular.ui.components.ZkSheetHeader
import com.uesteibar.zirkular.ui.components.ZkSpinner
import com.uesteibar.zirkular.ui.components.ZkSwitchRow
import com.uesteibar.zirkular.ui.push.NotificationsContent
import com.uesteibar.zirkular.ui.push.PushCardSheet
import com.uesteibar.zirkular.api.NotificationSettings
import com.uesteibar.zirkular.api.QuietHours
import com.uesteibar.zirkular.push.NotificationsUi
import com.uesteibar.zirkular.push.PushSection
import com.uesteibar.zirkular.ui.components.ZkText
import com.uesteibar.zirkular.ui.components.ZkTextField
import com.uesteibar.zirkular.ui.components.ZkTopBar
import com.uesteibar.zirkular.ui.icons.StatusGlyph
import com.uesteibar.zirkular.ui.icons.ZkAvatar
import com.uesteibar.zirkular.ui.icons.ZkIcon
import com.uesteibar.zirkular.ui.icons.ZkIcons
import com.uesteibar.zirkular.ui.icons.ZkMark
import com.uesteibar.zirkular.ui.theme.Zk
import com.uesteibar.zirkular.ui.theme.ZkDimens
import com.uesteibar.zirkular.ui.theme.ZkTheme
import kotlin.math.roundToInt

/** Debug builds show the gallery from the pill's menu. */
object Gallery {
    const val AVAILABLE = true
}

private val THEMES = listOf("System", "Light", "Dark")

/** Every shared component in its states, under a System / Light / Dark switch. */
@Composable
fun ComponentsGallery() {
    var theme by rememberSaveable { mutableIntStateOf(0) }
    val dark = when (theme) {
        1 -> false
        2 -> true
        else -> isSystemInDarkTheme()
    }
    ZkTheme(dark = dark) {
        Column(Modifier.fillMaxSize().background(Zk.colors.bg)) {
            ZkTopBar(title = "Components")
            Column(
                Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = ZkDimens.page),
            ) {
                Spacer(Modifier.height(8.dp))
                ZkSegmentedTabs(tabs = THEMES, selected = theme, onSelect = { theme = it })
                Sections()
                Spacer(Modifier.height(ZkDimens.pillClearance + 48.dp))
            }
        }
    }
}

@Composable
private fun Sections() {
    Section("Type") { TypeScale() }
    Section("Colour") { Swatches() }
    Section("Icons") { Icons() }
    Section("Status, mark and avatars") { Glyphs() }
    Section("Buttons") { Buttons() }
    Section("Top bar") { TopBars() }
    Section("Segmented tabs") { Tabs() }
    Section("Chips") { Chips() }
    Section("Section header and rows") { Rows() }
    Section("Fields") { Fields() }
    Section("Bottom pill and search") { Pill() }
    Section("Popover, picker, sheet and confirm") { Overlays() }
    Section("Empty and offline") { States() }
    Section("Push: card and switch") { PushCardAndSwitch() }
    Section("Notifications section") { NotificationStates() }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    Spacer(Modifier.height(32.dp))
    ZkText(title.uppercase(), style = Zk.type.caption, color = Zk.colors.t3, modifier = Modifier.semantics { heading() })
    Spacer(Modifier.height(12.dp))
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

/** A labelled tile so a component sits on the page background, as it would on a screen. */
@Composable
private fun Specimen(label: String, content: @Composable () -> Unit) {
    Column {
        ZkText(label, style = Zk.type.caption, color = Zk.colors.t4)
        Spacer(Modifier.height(6.dp))
        content()
    }
}

@Composable
private fun TypeScale() {
    val t = Zk.type
    listOf<Pair<String, TextStyle>>(
        "Title" to t.title,
        "Headline" to t.headline,
        "Heading" to t.heading,
        "Body" to t.body,
        "Body strong" to t.bodyStrong,
        "Label" to t.label,
        "Secondary" to t.secondary,
        "Caption" to t.caption,
        "ZK-142 mono" to t.mono,
    ).forEach { (name, style) -> ZkText("$name ${style.fontSize.value.roundToInt()} · ${weightName(style)}", style = style) }
}

private fun weightName(style: TextStyle): String = when (style.fontWeight) {
    FontWeight.SemiBold -> "Semibold"
    FontWeight.Medium -> "Medium"
    else -> "Regular"
}

@Composable
private fun Swatches() {
    val c = Zk.colors
    val swatches = listOf(
        "bg" to c.bg, "surface" to c.surface, "sheet" to c.sheet, "hover" to c.hover, "sel" to c.sel,
        "wash" to c.wash, "line" to c.line, "line2" to c.line2, "t1" to c.t1, "t2" to c.t2,
        "t3" to c.t3, "t4" to c.t4, "ink" to c.ink, "avatar" to c.avatar,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        swatches.forEach { (name, color) ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier
                        .size(44.dp)
                        .background(color, RoundedCornerShape(12.dp))
                        .border(1.dp, c.line2, RoundedCornerShape(12.dp)),
                )
                Spacer(Modifier.height(4.dp))
                ZkText(name, style = Zk.type.caption, color = c.t3)
            }
        }
    }
}

@Composable
private fun Icons() {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        ZkIcons.all.forEach { (name, icon) ->
            Box(Modifier.size(40.dp).semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
                ZkIcon(icon, tint = Zk.colors.t2)
            }
        }
    }
    ZkText("${ZkIcons.all.size} icons, drawn from the web's set by tools/gen_icons.py", style = Zk.type.caption, color = Zk.colors.t3)
}

@Composable
private fun Glyphs() {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        IssueStatus.entries.forEach { status ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusGlyph(status)
                Spacer(Modifier.width(6.dp))
                ZkText(status.label, style = Zk.type.secondary, color = Zk.colors.t2)
            }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        ZkMark(size = 28.dp)
        ZkAvatar("AL", isAgent = false, size = 32.dp)
        ZkAvatar("UE", isAgent = false, size = 28.dp)
        listOf("grid", "orbit", "stack", "star").forEach { ZkAvatar(it, isAgent = true, size = 28.dp) }
        ZkAvatar("AL", isAgent = false, size = 20.dp)
        ZkAvatar("orbit", isAgent = true, size = 20.dp)
    }
}

@Composable
private fun Buttons() {
    Specimen("Icon buttons: floating, filled, plain, disabled") {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ZkIconButton(ZkIcons.ChevronLeft, "Back", onClick = {}, look = ZkButtonLook.Floating)
            ZkIconButton(ZkIcons.X, "Close", onClick = {}, look = ZkButtonLook.Filled)
            ZkIconButton(ZkIcons.Ellipsis, "More", onClick = {}, look = ZkButtonLook.Plain)
            ZkIconButton(ZkIcons.Trash2, "Delete", onClick = {}, enabled = false)
        }
    }
    Specimen("Icon cluster: two actions, one action") {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ZkIconCluster(listOf(ZkAction(ZkIcons.Funnel, "Filter") {}, ZkAction(ZkIcons.SlidersHorizontal, "Display") {}))
            ZkIconCluster(listOf(ZkAction(ZkIcons.Ellipsis, "More") {}))
        }
    }
    Specimen("Buttons: primary, secondary, text, busy, disabled") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ZkButton("Create issue", onClick = {}, modifier = Modifier.fillMaxWidth())
            ZkButton("Sign in with email instead", onClick = {}, kind = ZkButtonKind.Secondary, icon = ZkIcons.Mail, modifier = Modifier.fillMaxWidth())
            ZkButton("Scan again", onClick = {}, kind = ZkButtonKind.Text)
            ZkButton("Signing in", onClick = {}, busy = true, modifier = Modifier.fillMaxWidth())
            ZkButton("Sign in", onClick = {}, enabled = false, modifier = Modifier.fillMaxWidth())
        }
    }
    Specimen("Spinner") { ZkSpinner() }
}

@Composable
private fun TopBars() {
    Specimen("Root page: inline title and a cluster") {
        BarPreview { ZkTopBar(title = "My issues", actions = listOf(ZkAction(ZkIcons.Funnel, "Filter") {}, ZkAction(ZkIcons.SlidersHorizontal, "Display") {})) }
    }
    Specimen("Detail page: back and a cluster") {
        BarPreview {
            ZkTopBar(
                onBack = {},
                actions = listOf(ZkAction(ZkIcons.Link, "Copy link") {}, ZkAction(ZkIcons.Ellipsis, "More") {}),
            )
        }
    }
}

/** A top bar framed on the page, without the status bar inset it takes on a real screen. */
@Composable
private fun BarPreview(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .consumeWindowInsets(WindowInsets.statusBars)
            .border(1.dp, Zk.colors.line, RoundedCornerShape(16.dp))
            .padding(vertical = 8.dp),
    ) {
        content()
    }
}

@Composable
private fun Tabs() {
    var a by rememberSaveable { mutableIntStateOf(0) }
    var b by rememberSaveable { mutableIntStateOf(1) }
    ZkSegmentedTabs(tabs = listOf("Assigned", "Created", "Subscribed"), selected = a, onSelect = { a = it })
    ZkSegmentedTabs(
        tabs = listOf("Active", "Backlog", "All"),
        selected = b,
        onSelect = { b = it },
        trailingIcon = ZkIcons.ChevronDown,
        trailingLabel = "View options",
    )
}

@Composable
private fun Chips() {
    Specimen("Filled, placeholder, floating, round") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ZkChip(onClick = {}, label = "In progress", leading = { StatusGlyph(IssueStatus.InProgress, size = 14.dp) })
            ZkChip(onClick = {}, label = "Ada Lovelace", leading = { ZkAvatar("AL", isAgent = false, size = 18.dp) })
            ZkChip(onClick = {}, label = "Project", icon = ZkIcons.Box, placeholder = true)
            ZkChip(onClick = {}, label = "Sort", icon = ZkIcons.ArrowDownUp, look = ZkChipLook.Floating, trailingIcon = ZkIcons.ChevronDown)
            ZkChip(onClick = {}, icon = ZkIcons.Paperclip)
        }
    }
    Specimen("Chip tray") {
        ZkChipTray {
            ZkChip(onClick = {}, label = "Todo", leading = { StatusGlyph(IssueStatus.Todo, size = 14.dp) })
            ZkChip(onClick = {}, label = "Assignee", icon = ZkIcons.UserRound, placeholder = true)
            ZkChip(onClick = {}, label = "ZK", icon = ZkIcons.Box)
            ZkChip(onClick = {}, label = "Labels", icon = ZkIcons.Tag, placeholder = true)
            ZkChip(onClick = {}, icon = ZkIcons.Ellipsis)
        }
    }
}

@Composable
private fun Rows() {
    Column(Modifier.border(1.dp, Zk.colors.line, RoundedCornerShape(16.dp)).padding(vertical = 4.dp)) {
        ZkSectionHeader("In progress", count = 3, trailing = { ZkIcon(ZkIcons.Plus, tint = Zk.colors.t3, size = 18.dp) })
        ZkRow("Bottom pill morphs into the menu", subtitle = "ZK-142", leading = { StatusGlyph(IssueStatus.InProgress) }, onClick = {})
        ZkRow("Connect screen with QR scan", subtitle = "ZK-143", leading = { StatusGlyph(IssueStatus.InReview) }, selected = true, onClick = {})
        ZkRow("Ada Lovelace", subtitle = "owner", leading = { ZkAvatar("AL", isAgent = false) }, trailing = { ZkIcon(ZkIcons.ChevronRight, tint = Zk.colors.t4, size = 16.dp) }, onClick = {})
        ZkRow("Orbit", subtitle = "agent", leading = { ZkAvatar("orbit", isAgent = true) }, onClick = {})
    }
}

@Composable
private fun Fields() {
    var filled by rememberSaveable { mutableStateOf("https://zirkular.example.com") }
    var empty by rememberSaveable { mutableStateOf("") }
    var secret by rememberSaveable { mutableStateOf("hunter2") }
    var query by rememberSaveable { mutableStateOf("") }
    ZkTextField(value = empty, onValueChange = { empty = it }, label = "Email", placeholder = "you@example.com")
    ZkTextField(value = filled, onValueChange = { filled = it }, label = "Server")
    ZkTextField(value = secret, onValueChange = { secret = it }, label = "Password", secret = true)
    ZkTextField(value = "zirkular", onValueChange = {}, label = "Server", error = "Enter the address you open Zirkular at, like https://zirkular.example.com.")
    ZkTextField(value = "ada@example.com", onValueChange = {}, label = "Email", enabled = false)
    ZkSearchField(query = query, onQueryChange = { query = it })
}

@Composable
private fun Pill() {
    var tab by rememberSaveable { mutableStateOf("inbox") }
    var open by rememberSaveable { mutableStateOf(false) }
    val tabs = listOf(ZkPillTab("inbox", "Inbox", ZkIcons.Inbox), ZkPillTab("pulse", "Pulse", ZkIcons.Activity), ZkPillTab("my", "My issues", ZkIcons.UserRound), ZkPillTab("projects", "Projects", ZkIcons.Box))
    Specimen("Tap a tab, or the last slot to open its menu") {
        Box(Modifier.fillMaxWidth().height(470.dp), contentAlignment = Alignment.BottomCenter) {
            Row(verticalAlignment = Alignment.Bottom) {
                ZkBottomPill(tabs = tabs, selectedKey = tab, onSelect = { tab = it.key }, menuOpen = open, onMenuOpenChange = { open = it }) {
                    ZkMenuHeader("Ada Lovelace", subtitle = "zirkular.example.com", leading = { ZkAvatar("AL", isAgent = false, size = 32.dp) })
                    ZkMenuRow(ZkIcons.Users, "Members", onClick = { open = false })
                    ZkMenuRow(ZkIcons.Archive, "Archived epics", onClick = { open = false }, selected = true)
                    ZkMenuRow(ZkIcons.LogOut, "Sign out", onClick = { open = false })
                }
                Spacer(Modifier.width(ZkDimens.pillGap))
                ZkSearchButton(onClick = {})
            }
        }
    }
    Specimen("On a menu page; search showing") {
        Row(verticalAlignment = Alignment.Bottom) {
            ZkBottomPill(tabs = tabs, selectedKey = null, onSelect = {}, menuOpen = false, onMenuOpenChange = {}, menuIcon = ZkIcons.Users) {}
            Spacer(Modifier.width(ZkDimens.pillGap))
            ZkSearchButton(onClick = {}, selected = true)
        }
    }
}

@Composable
private fun Overlays() {
    var popover by rememberSaveable { mutableStateOf(false) }
    var picker by rememberSaveable { mutableStateOf(false) }
    var several by rememberSaveable { mutableStateOf(false) }
    var checked by rememberSaveable { mutableStateOf(listOf(IssueStatus.InProgress)) }
    var list by rememberSaveable { mutableStateOf(false) }
    var sheet by rememberSaveable { mutableStateOf(false) }
    var confirm by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var status by rememberSaveable { mutableStateOf(IssueStatus.InProgress) }
    var title by rememberSaveable { mutableStateOf("") }

    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box {
            ZkIconButton(ZkIcons.Ellipsis, "Open the popover", onClick = { popover = true })
            ZkPopoverMenu(expanded = popover, onDismiss = { popover = false }, alignEnd = false) {
                ZkPopoverItem("Copy link", onClick = { popover = false }, icon = ZkIcons.Link)
                ZkPopoverItem("Copy key", onClick = { popover = false }, icon = ZkIcons.Hash, trailing = "ZK-142")
                ZkPopoverItem("Move to project", onClick = { popover = false }, icon = ZkIcons.Box, chevron = true)
                ZkPopoverDivider()
                ZkPopoverItem("Archive", onClick = { popover = false }, icon = ZkIcons.Archive, strong = true)
            }
        }
        ZkButton("Picker", onClick = { picker = true }, kind = ZkButtonKind.Secondary)
        ZkButton("Several", onClick = { several = true }, kind = ZkButtonKind.Secondary)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        ZkButton("List", onClick = { list = true }, kind = ZkButtonKind.Secondary)
        ZkButton("Sheet", onClick = { sheet = true }, kind = ZkButtonKind.Secondary)
        ZkButton("Confirm", onClick = { confirm = true }, kind = ZkButtonKind.Secondary)
    }

    ZkConfirmSheet(
        visible = confirm,
        title = "Connect to zirkular.example.com as a new device?",
        message = "This signs this phone out of home.example.com.",
        confirmLabel = "Connect",
        onConfirm = { confirm = false },
        onDismiss = { confirm = false },
    )

    ZkPickerCard(
        visible = picker,
        title = "Status",
        onDismiss = { picker = false },
        query = query,
        onQueryChange = { query = it },
        searchPlaceholder = "Change status",
    ) {
        items(IssueStatus.entries.filter { it.label.contains(query, ignoreCase = true) }) { s ->
            ZkPickerRow(s.label, onClick = { status = s; picker = false }, selected = s == status, leading = { StatusGlyph(s) })
        }
    }

    ZkPickerCard(visible = several, title = "Statuses", onDismiss = { several = false }, query = "", onQueryChange = {}, searchable = false) {
        items(IssueStatus.entries) { s ->
            ZkPickerCheckRow(s.label, s in checked, onClick = { checked = if (s in checked) checked - s else checked + s }) { StatusGlyph(s) }
        }
    }

    ZkListSheet(visible = list, onDismiss = { list = false }, title = "Statuses") {
        items(IssueStatus.entries) { s -> ZkPickerRow(s.label, onClick = { list = false }, leading = { StatusGlyph(s) }) }
    }

    ZkSheet(
        visible = sheet,
        onDismiss = { sheet = false },
        header = {
            ZkSheetHeader(
                onClose = { sheet = false },
                center = { ZkChip(onClick = {}, label = "ZK", icon = ZkIcons.Box, trailingIcon = ZkIcons.ChevronDown) },
                action = { ZkSendButton(onClick = { sheet = false }, enabled = title.isNotBlank()) },
            )
        },
        footer = {
            ZkChipTray(Modifier.padding(horizontal = 12.dp)) {
                ZkChip(onClick = { picker = true }, label = status.label, leading = { StatusGlyph(status, size = 14.dp) })
                ZkChip(onClick = {}, label = "Assignee", icon = ZkIcons.UserRound, placeholder = true)
                ZkChip(onClick = {}, label = "Labels", icon = ZkIcons.Tag, placeholder = true)
                ZkChip(onClick = {}, icon = ZkIcons.Paperclip)
            }
        },
    ) {
        ZkSheetBody {
            ZkTextField(value = title, onValueChange = { title = it }, label = "Title", placeholder = "Issue title")
            Spacer(Modifier.height(12.dp))
            ZkText("The editor comes in ZIR-86.", style = Zk.type.body, color = Zk.colors.t4)
        }
    }
}

@Composable
private fun States() {
    Box(Modifier.fillMaxWidth().border(1.dp, Zk.colors.line, RoundedCornerShape(16.dp)).padding(vertical = 24.dp)) {
        ZkEmptyState(ZkIcons.Inbox, "Inbox zero", message = "Updates on the issues you follow show up here.", actionLabel = "Show archived", onAction = {})
    }
    Box(Modifier.fillMaxWidth().border(1.dp, Zk.colors.line, RoundedCornerShape(16.dp)).padding(vertical = 24.dp)) {
        ZkOfflineState(onRetry = {})
    }
    Box(Modifier.fillMaxWidth().border(1.dp, Zk.colors.line, RoundedCornerShape(16.dp))) {
        ZkOfflineBanner(connection = ConnectionState.Offline, onRetry = {}, includeStatusBar = false)
    }
    ZkWriteDisabledNote(OFFLINE_WRITE_REASON)
}

@Composable
private fun PushCardAndSwitch() {
    var card by rememberSaveable { mutableStateOf(false) }
    var on by rememberSaveable { mutableStateOf(true) }
    Specimen("Switch") {
        Column {
            ZkSwitchRow("On", checked = on, onCheckedChange = { on = it })
            ZkSwitchRow("Off", checked = !on, onCheckedChange = { on = !it })
            ZkSwitchRow("Disabled, on", checked = true, onCheckedChange = {}, enabled = false)
            ZkSwitchRow("With a line", checked = on, onCheckedChange = { on = it }, subtitle = "Pushes in quiet hours wait until they end")
        }
    }
    Specimen("Permission card") {
        ZkButton("Show the card", onClick = { card = true }, kind = ZkButtonKind.Secondary)
    }
    PushCardSheet(visible = card, onTurnOn = { card = false }, onNotNow = { card = false })
}

private val SampleSettings = NotificationSettings(
    requests = true,
    mentions = true,
    replies = false,
    quiet = QuietHours(enabled = true, from = "22:00", to = "08:00", weekend = true, tz = "Europe/Madrid"),
)

@Composable
private fun NotificationStates() {
    val loaded = NotificationsUi(settings = SampleSettings)
    val quietOff = NotificationsUi(settings = SampleSettings.copy(quiet = SampleSettings.quiet.copy(enabled = false)))
    listOf(
        Triple("On", PushSection.On, loaded),
        Triple("Off, quiet hours off", PushSection.Off, quietOff),
        Triple("Permission denied", PushSection.Denied, loaded),
        Triple("No Google Play services", PushSection.NoPlayServices, quietOff),
        Triple("Push not in this build", PushSection.Unavailable, quietOff),
        Triple("Settings did not load", PushSection.Off, NotificationsUi(problem = "Could not load your notification settings")),
    ).forEach { (label, section, ui) ->
        Specimen(label) {
            NotificationsContent(
                section = section,
                phoneBusy = false,
                ui = ui,
                zone = "Europe/Madrid",
                onPhone = {},
                onOpenSystemSettings = {},
                onRetry = {},
                onChange = {},
            )
        }
    }
}
