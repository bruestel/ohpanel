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
        "over https, or set a password"
}
