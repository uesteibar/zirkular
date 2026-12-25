package com.uesteibar.zirkular.text

import com.uesteibar.zirkular.api.ZkJson
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private val DRAFTS = ListSerializer(SavedDraft.serializer())

/**
 * The drafts in one JSON file. Reading happens once, as the app starts. Writing happens on [io], one at a time,
 * the newest list winning, and each replaces the file whole, so a killed app leaves the old one or the new one.
 */
class JsonDraftFile(
    private val file: File,
    scope: CoroutineScope,
    io: CoroutineDispatcher = Dispatchers.IO,
) : DraftFile {
    private val pending = Channel<List<SavedDraft>>(Channel.CONFLATED)

    init {
        scope.launch(io) { for (drafts in pending) runCatching { write(drafts) } }
    }

    override fun load(): List<SavedDraft> =
        runCatching { if (file.exists()) ZkJson.decodeFromString(DRAFTS, file.readText()) else emptyList() }.getOrDefault(emptyList())

    override fun save(drafts: List<SavedDraft>) {
        pending.trySend(drafts)
    }

    private fun write(drafts: List<SavedDraft>) {
        file.parentFile?.mkdirs()
        val next = File(file.parentFile, "${file.name}.tmp")
        FileOutputStream(next).use {
            it.write(ZkJson.encodeToString(DRAFTS, drafts).toByteArray())
            it.fd.sync()
        }
        Files.move(next.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }
}
