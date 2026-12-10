package io.jmapp.reader

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppReleaseRegressionTest {
    @Test
    fun previousVersionPicksTheNamedPublicApkAndItsDigest() {
        val release = JSONObject().put("tag_name", "v0.22.0").put("body", "精准标签组合搜索、发现频道、阅读护眼与隐私安全增强")
        val sha = "a".repeat(64)
        val named = asset("JMapp-0.22.0.apk").put("digest", "sha256:$sha")
        release.put("assets", JSONArray().put(asset("extra.apk")).put(named))

        val available = readLatestAppRelease(release, "0.21.0") as AppUpdateStatus.Available
        assertEquals("0.22.0", available.release.version)
        assertEquals("https://github.com/Li-Ta/JMapp/releases/download/v0.22.0/JMapp-0.22.0.apk", available.release.apk.url)
        assertEquals(10_000L, available.release.apk.bytes)
        assertEquals(sha, available.release.apk.sha256)
    }

    @Test
    fun previewAndUnsafeAssetsAreUnavailable() {
        val unsafe = asset("JMapp-0.22.0.apk")
            .put("browser_download_url", "https://example.invalid/Li-Ta/JMapp/releases/download/v0.22.0/JMapp-0.22.0.apk")
        val release = JSONObject().put("tag_name", "v0.22.0").put("assets", JSONArray().put(unsafe))
        assertTrue(readLatestAppRelease(release, "0.21.0") is AppUpdateStatus.Unavailable)
        release.put("assets", JSONArray().put(asset("JMapp-0.22.0.apk"))).put("prerelease", true)
        assertTrue(readLatestAppRelease(release, "0.21.0") is AppUpdateStatus.Unavailable)
    }

    @Test
    fun installedReleaseIsUpToDate() {
        val release = JSONObject().put("tag_name", "v0.22.0")
        assertEquals(AppUpdateStatus.UpToDate, readLatestAppRelease(release, "0.22.0"))
    }

    private fun asset(name: String) = JSONObject().put("name", name).put("state", "uploaded").put("size", 10_000L)
        .put("browser_download_url", "https://github.com/Li-Ta/JMapp/releases/download/v0.22.0/$name")
}
