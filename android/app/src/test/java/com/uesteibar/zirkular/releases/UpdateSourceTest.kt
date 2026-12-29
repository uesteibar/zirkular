package com.uesteibar.zirkular.releases

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val APK = "https://github.com/uesteibar/zirkular/releases/download/android-v0.15.0/zirkular-0.15.0.apk"

class UpdateSourceTest {
    private val source = UpdateSource.ofBuild("0.13.0", debug = false)!!

    private fun file(
        version: String = "0.15.0",
        url: String = APK,
        sha256: String = "a".repeat(64),
        size: String = "7163866",
        rest: String = "",
    ) = """{"version": "$version", "url": "$url", "sha256": "$sha256", "size": $size$rest}"""

    @Test
    fun `only a release build has somewhere to ask`() {
        assertNull(UpdateSource.ofBuild("0.0.0", debug = false))
        assertNull(UpdateSource.ofBuild("0.13.0", debug = true))
        assertTrue(source.address.startsWith("https://github.com/uesteibar/zirkular/releases/download/"))
    }

    @Test
    fun `the APK comes from this repository's releases over https, and from nowhere else`() {
        assertEquals(APK, source.read(file())?.url)
        listOf(
            APK.replace("https", "http"),
            APK.replace("github.com", "github.com.evil.test"),
            APK.replace("github.com", "github.com@evil.test"),
            APK.replace("github.com", "github.com:8443"),
            APK.replace("uesteibar/zirkular", "someone/zirkular"),
            APK.replace("android-v0.15.0", ".."),
            APK.replace("android-v0.15.0", "%2e%2e"),
            APK.replace("android-v0.15.0/", "a/b/"),
            APK.replace(".apk", ".zip"),
            "$APK?x=1",
            "$APK\\nhttps://evil.test/x.apk",
            "https://evil.test/$APK",
            "",
        ).forEach { assertNull(it, source.read(file(url = it))) }
    }

    @Test
    fun `a file that does not say all of it, or says it wrong, is no update`() {
        listOf(
            "",
            "not json",
            "[]",
            """{"version": "0.15.0"}""",
            file(version = "0.15"),
            file(version = "../../x"),
            file(version = "99999999999.0.0"),
            file(sha256 = "abc"),
            file(sha256 = "z".repeat(64)),
            file(size = "0"),
            file(size = "-1"),
            file(size = "999999999999"),
        ).forEach { assertNull(it, source.read(it)) }
    }

    @Test
    fun `it lists what comes after the running version`() {
        fun entry(version: String) = """{"version": "$version", "date": "2027-01-02", "changes": [], "fixes": true}"""
        val rest = """, "releases": [${listOf("0.15.0", "0.14.0", "0.13.0", "0.9.0", "odd").joinToString { entry(it) }}], "later": 1"""
        assertEquals(listOf("0.15.0", "0.14.0"), source.read(file(rest = rest))?.releases?.map { it.version })
        assertEquals("a file without a list", emptyList<Release>(), source.read(file())?.releases)
    }

    @Test
    fun `versions are numbers`() {
        assertTrue(isNewer("0.10.0", "0.9.1"))
        assertFalse(isNewer("0.9.1", "0.10.0"))
        assertFalse(isNewer("0.9.1", "0.9.1"))
        assertFalse(isNewer("odd", "0.9.1"))
    }
}
