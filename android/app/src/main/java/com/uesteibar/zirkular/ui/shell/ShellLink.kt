package com.uesteibar.zirkular.ui.shell

import android.net.Uri

/** The scheme of the app's own links: `zirkular://pair`, the ones below and those of [AppLink]. */
const val APP_LINK_SCHEME = "zirkular"

/** A screen a `zirkular://` link from the home-screen widget or the app icon asks the shell to open. */
enum class ShellLink(val host: String) {
    /** `zirkular://daily`: My issues, Daily, today. */
    Daily("daily"),

    /** `zirkular://new-issue`: the same, with the New issue sheet open and due today. */
    NewIssueToday("new-issue"),

    /** `zirkular://compose`: the New issue sheet over the page the reader is on. */
    NewIssue("compose"),
    ;

    val uri: Uri get() = Uri.Builder().scheme(APP_LINK_SCHEME).authority(host).build()

    companion object {
        fun ofHost(host: String?): ShellLink? = entries.firstOrNull { it.host == host }
    }
}
