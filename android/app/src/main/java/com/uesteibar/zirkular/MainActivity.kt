package com.uesteibar.zirkular

import android.content.Intent
import android.os.Bundle
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.uesteibar.zirkular.session.SessionState
import com.uesteibar.zirkular.ui.AppRoot
import com.uesteibar.zirkular.ui.issue.ISSUE_LINK_HOST
import com.uesteibar.zirkular.ui.shell.ShellLink
import com.uesteibar.zirkular.ui.issue.REQUEST_LINK_HOST
import com.uesteibar.zirkular.ui.theme.ZkTheme

class MainActivity : ComponentActivity() {
    private val app get() = application as ZirkularApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        keepSplashWhileLoading()
        if (savedInstanceState == null) takeLink(intent)
        setContent { ZkTheme { AppRoot(app) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeLink(intent)
    }

    private fun takeLink(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        val uri = intent.data ?: return
        val shellLink = ShellLink.ofHost(uri.host)
        if (shellLink != null) {
            app.pendingShellLink.value = shellLink
        } else {
            when (uri.host) {
                ISSUE_LINK_HOST -> uri.lastPathSegment?.let { app.pendingIssue.value = it }
                REQUEST_LINK_HOST -> uri.lastPathSegment?.let { app.pendingRequest.value = it }
                else -> intent.dataString?.let { app.pendingLink.value = it }
            }
        }
    }

    /** The system splash stays up until the stored session has been read, so Connect never flashes. */
    private fun keepSplashWhileLoading() {
        val content = findViewById<android.view.View>(android.R.id.content)
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (app.sessions.state.value is SessionState.Loading) return false
                content.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
    }
}
