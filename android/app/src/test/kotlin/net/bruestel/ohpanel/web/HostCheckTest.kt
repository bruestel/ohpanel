package net.bruestel.ohpanel.web

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HostCheckTest {
    private fun allowed(host: String?) = HostCheck.allowed(host) { it == "local" || it.endsWith(".local") || it == "panel.example.org" }

    @Test fun ownNamesAndAddresses() {
        for (h in listOf(null, "", "192.0.2.7", "192.0.2.7:8888", "[2001:db8::1]:8888", "localhost:8888", "ohpanel", "OHpanel-Hall.local:8888",
            "ohpanel.local.", "panel.example.org:8888")) assertTrue("$h", allowed(h))
    }

    @Test fun othersNames() {
        for (h in listOf("evil.example:8888", "192.0.2.7.evil.example", "local.evil.example", "evillocal.example", "1.2.3.4.5:8888"))
            assertFalse(h, allowed(h))
    }

    @Test fun pageTakesNoMarkup() {
        val p = HostCheck.page("<script>x</script>.example:8888", "192.0.2.7:8888")
        assertFalse(p, "<script" in p)
        assertTrue(p, "http://192.0.2.7:8888/#/security" in p)
    }
}
