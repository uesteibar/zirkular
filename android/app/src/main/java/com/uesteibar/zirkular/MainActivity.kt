package com.uesteibar.zirkular

import android.content.Intent
import android.os.Bundle
import android.view.ViewTreeObserver
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.uesteibar.zirkular.session.SessionState
import com.uesteibar.zirkular.ui.AppRoot
import com.uesteibar.zirkular.ui.shell.AppLink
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
        val text = intent.dataString ?: return
        val link = AppLink.parse(text)
        if (link != null) app.links.open(link) else app.pendingLink.value = text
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
