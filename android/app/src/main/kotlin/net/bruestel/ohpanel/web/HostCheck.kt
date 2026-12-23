package net.bruestel.ohpanel.web

/**
 * Without a password: the name the panel is asked under, over http. A page from elsewhere could let its own name lead to
 * the panel's address (DNS rebinding): the browser then takes the panel for that page's own server, and the page reads
 * and changes everything. The name gives it away. Over https the certificate does: it is not that name's.
 */
object HostCheck {
    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    /** [host] the header as sent, null for none (a tool, no browser); [known] the home network's names and those added. */
    fun allowed(host: String?, known: (String) -> Boolean): Boolean {
        if (host.isNullOrEmpty() || host.startsWith("[")) return true   // an IPv6 address
        val name = host.substringBefore(':').trimEnd('.').lowercase()
        // an address needs no DNS; a name without a dot is the home network's
        return IPV4.matches(name) || '.' !in name || known(name)
    }

    fun refused(host: String?) = "not under the name ${host?.take(80)} without a password: open the panel by its address or " +
        "over https, set a password, or add the name (Settings > Security > The panel's names)"

    /** The same for a browser that opens the page: [address] the panel's own, with the port. */
    fun page(host: String?, address: String): String {
        val name = host.orEmpty().substringBefore(':').filter { it.isLetterOrDigit() || it in ".-_" }.take(80)
        return """<!doctype html><html lang="en"><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<title>OHpanel</title><style>body{font:16px/1.5 system-ui,sans-serif;max-width:34rem;margin:3rem auto;padding:0 1rem;color-scheme:light dark}</style>
<h1>This panel has no password yet</h1><p>For your safety it does not answer under the name <b>$name</b>.</p>
<ol><li>Open it by its address: <a href="http://$address/#/security">http://$address</a></li>
<li>Under <b>Settings, Security</b> set a password, or add the name under <b>The panel's names</b>.</li></ol></html>"""
    }
}
