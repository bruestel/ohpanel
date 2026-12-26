package net.bruestel.ohpanel.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkCheckTest {
    private val arm = listOf("arm64-v8a", "armeabi-v7a", "armeabi")

    @Test fun `new, an update, the same, older`() {
        assertEquals(listOf("new", "update", "same", "older"), listOf(ApkCheck.kind(5, null), ApkCheck.kind(5, 4), ApkCheck.kind(5, 5), ApkCheck.kind(5, 6)))
    }

    @Test fun `the processor - one that fits is enough, none needed is fine`() {
        assertNull(ApkCheck.abiProblem(listOf("classes.dex", "res/lib/x86/a.so"), arm))
        assertNull(ApkCheck.abiProblem(listOf("lib/x86/a.so", "lib/armeabi-v7a/a.so"), arm))
        assertTrue("x86, x86_64" in ApkCheck.abiProblem(listOf("lib/x86/a.so", "lib/x86_64/a.so", "lib/x86/b.so"), arm)!!)
    }

    @Test fun `made for a newer Android`() {
        assertNull(ApkCheck.sdkProblem(27, 27)); assertNull(ApkCheck.sdkProblem(0, 27))
        assertEquals("Made for Android 9 or newer; this panel has Android 8.1.", ApkCheck.sdkProblem(28, 27))
    }

    @Test fun `no APK, or several in one file`() {
        assertEquals("Not an APK.", ApkCheck.notAnApk(null))
        assertEquals("Not an APK.", ApkCheck.notAnApk(listOf("a.txt")))
        assertTrue("several APKs" in ApkCheck.notAnApk(listOf("base.apk", "split_config.de.apk")))
    }

    @Test fun `room for it, what it unpacks and some to spare`() {
        assertNull(ApkCheck.roomProblem(100, 1200, 1000))
        assertTrue(ApkCheck.roomProblem(101, 1200, 1000) != null)
    }

    @Test fun `why Android refused it`() {
        assertEquals("Android did not take it: INSTALL_FAILED_DUPLICATE_PERMISSION: Package x",
            ApkCheck.refused("Warning: something\nFailure [INSTALL_FAILED_DUPLICATE_PERMISSION: Package x]"))
        assertEquals("Android did not take it: no reason told", ApkCheck.refused(""))
    }
}
