package com.uesteibar.zirkular.ui.editor

/** What `/` offers, in the web's order (`triggerMenu.tsx`). */
enum class SlashCommand(val label: String) {
    Heading("Heading"),
    Checklist("Checklist"),
    CodeBlock("Code block"),
    Quote("Quote"),
    Divider("Divider"),
}

fun slashCommands(query: String): List<SlashCommand> {
    val q = query.trim().lowercase()
    return SlashCommand.entries.filter { q.isEmpty() || it.label.lowercase().contains(q) }
}

/** The level of the heading `/` makes. */
const val SLASH_HEADING_LEVEL = 2
