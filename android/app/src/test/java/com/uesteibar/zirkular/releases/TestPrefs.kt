package com.uesteibar.zirkular.releases

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking

/** The phone's preferences in [file], and a [scope] for one run of the app over them. */
class TestPrefs(private val file: File) {
    var scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        private set
    var data: DataStore<Preferences> = open()
        private set

    private fun open() = PreferenceDataStoreFactory.create(scope = scope) { file }

    fun close() = runBlocking { scope.coroutineContext.job.cancelAndJoin() }

    /** The app is closed and starts again. */
    fun restart() {
        close()
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        data = open()
    }
}
