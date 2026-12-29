package com.uesteibar.zirkular.releases

import com.uesteibar.zirkular.api.ZkJson
import java.io.File
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NewsTest {
    @Serializable
    private data class Noted(val date: String, val changes: List<Change>, val fixes: Boolean)

    @Serializable
    private data class Case(
        val name: String,
        val releases: List<String>,
        val seen: String?,
        val card: NewsCard?,
        val list: List<String>,
        val earlier: List<String>,
    )

    @Serializable
    private data class Shared(val releases: Map<String, Noted>, val cases: List<Case>)

    /** Shared with the web's `news.test.ts`: both are held to the same cases. */
    private val shared = ZkJson.decodeFromString(Shared.serializer(), File("../parity/whats-new.json").readText())

    private fun releases(versions: List<String>) =
        versions.map { shared.releases.getValue(it).run { Release(it, date, changes, fixes) } }

    @Test
    fun `each shared case has the web's card and list`() {
        assertTrue(shared.cases.isNotEmpty())
        shared.cases.forEach { case ->
            val news = newsOf(releases(case.releases), case.seen)
            assertEquals(case.name, case.card, news.card)
            assertEquals(case.name, case.list, news.list.map { it.version })
            assertEquals(case.name, case.earlier, news.earlier.map { it.version })
        }
    }

    @Test
    fun `the list that goes in the APK can be read`() {
        assertTrue(readChangelog(File("../changelog.json").readText()).isNotEmpty())
    }
}
