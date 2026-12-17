package dev.homedroid

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserCoreTest {
    @Test
    fun keepsHttpAndHttpsUrls() {
        assertEquals("https://login.tailscale.com/a/abc", BrowserCore.normalize("https://login.tailscale.com/a/abc"))
        assertEquals("http://192.168.1.5:8384/", BrowserCore.normalize("  http://192.168.1.5:8384/ "))
        assertEquals("HTTPS://Example.com", BrowserCore.normalize("HTTPS://Example.com"))
    }

    @Test
    fun bareHostsGetHttps() {
        assertEquals("https://example.com", BrowserCore.normalize("example.com"))
        assertEquals("https://example.com/path?q=1", BrowserCore.normalize("example.com/path?q=1"))
        assertEquals("https://localhost:8800", BrowserCore.normalize("localhost:8800"))
    }

    @Test
    fun rejectsOtherSchemesAndJunk() {
        assertNull(BrowserCore.normalize(""))
        assertNull(BrowserCore.normalize("   "))
        assertNull(BrowserCore.normalize("javascript:alert(1)"))
        assertNull(BrowserCore.normalize("file:///sdcard/x.html"))
        assertNull(BrowserCore.normalize("intent://x#Intent;end"))
        assertNull(BrowserCore.normalize("two words"))
        assertNull(BrowserCore.normalize("https://"))
    }
}
