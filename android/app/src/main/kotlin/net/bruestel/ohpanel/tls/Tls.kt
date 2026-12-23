package net.bruestel.ohpanel.tls

import android.content.Context
import android.util.Log
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.bouncycastle.asn1.DEROctetString
import java.security.cert.CertificateFactory
import java.security.Signature
import org.bouncycastle.openssl.PEMKeyPair
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.ExtendedKeyUsage
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.asn1.x509.GeneralSubtree
import org.bouncycastle.asn1.x509.KeyPurposeId
import org.bouncycastle.asn1.x509.KeyUsage
import org.bouncycastle.asn1.x509.NameConstraints
import org.bouncycastle.cert.X509CertificateHolder
import org.bouncycastle.cert.X509v3CertificateBuilder
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509ExtensionUtils
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.openssl.PEMParser
import org.bouncycastle.openssl.jcajce.JcaPEMWriter
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.util.io.pem.PemObject
import org.bouncycastle.util.io.pem.PemReader
import org.bouncycastle.util.io.pem.PemWriter
import java.io.File
import java.io.StringReader
import java.io.StringWriter
import java.math.BigInteger
import java.net.InetAddress
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * The panel's own certificate authority and the certificate its web interface answers https
 * with -- the ESP32 firmware's (esp32/components/app_web/src/Tls.cpp), on Android.
 *
 * Made on the first start: an ECDSA P-256 key and a CA certificate for it, then a server
 * certificate for the names the panel goes by -- issued again whenever one of those is new
 * (another address, another name), by the same CA, so a browser that trusts the CA keeps trusting
 * the panel. The CA is restricted (name constraints) to names under .local and a few home-network
 * suffixes and to private addresses, IPv4 and IPv6: trusting it lets it vouch for the panel, not for
 * any site on the internet -- should its key ever leave the panel.
 *
 * The CA is valid from 2025 to 2049, as the ESP32's. The server certificate is not: 90 days from
 * when it is issued, as the ESP32's (Apple's systems refuse one valid for more than 825 days, even
 * from a CA the user installed; a short one is cheap -- the same key, signed by the panel's CA),
 * issued anew 30 days before its end. A browser that trusts the CA notices nothing; one where the
 * certificate was only accepted asks again. One issued before for longer (820 days) is kept until then.
 *
 * Kept in the app's own files (files/tls), which no Android backup takes (allowBackup false).
 */
class Tls(context: Context) {
    companion object {
        private const val TAG = "OHpanel.Tls"
        const val ALIAS = "ohpanel"
        private const val SERVER_DAYS = 90L
        private const val RENEW_DAYS = 30L
        private const val PEM_MAX = 4096          // the ESP32's limits
        private const val CHAIN_MAX = 8192
        /** The suffixes the CA may vouch for, the ESP32's: .local and the ones home routers hand out. */
        val SUFFIXES = listOf("local", "lan", "home", "home.arpa", "internal", "localdomain", "fritz.box")
        private val CA_FROM = utc("2025-01-01 00:00:00")
        private val CA_TO = utc("2049-12-31 23:59:59")
        private val NAME = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*$")

        /** Private in the CA's sense: 10/8, 172.16/12, 192.168/16, fc00::/7 (link-local ones are left out:
         *  a browser does not open those without the interface's zone). */
        fun isPrivate(ip: InetAddress): Boolean =
            listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "fc00::/7").any { Prefix.parse(it, any = true)!!.contains(ip) }

        private fun utc(s: String): Date =
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(s)!!
    }

    /** What a certificate is issued for: names and addresses. */
    data class Names(val dns: List<String>, val ips: List<InetAddress>)

    /** For the https server: the chain (the server's, then the CA's) and the server's key. */
    class Material(val chain: List<X509Certificate>, val key: PrivateKey) {
        /** As Ktor's sslConnector takes it. Not a secret worth the name: the store lives in memory only. */
        val password: CharArray = "ohpanel".toCharArray()
        fun keyStore(): KeyStore = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(ALIAS, key, password, chain.toTypedArray())
        }
    }

    @Serializable
    data class CaInfo(
        val subject: String,
        val fingerprint: String,
        @SerialName("valid_to") val validTo: String,
        /** uploaded (setCa), not made by the panel */
        val own: Boolean = false,
    )

    @Serializable
    data class ServerInfo(
        val own: Boolean = false,
        val fingerprint: String,
        @SerialName("valid_to") val validTo: String,
        val names: List<String>,
    )

    @Serializable
    data class Info(val ca: CaInfo?, val server: ServerInfo?)

    private val dir = File(context.filesDir, "tls")
    /** An own CA (setCa): its certificate stays as given, the panel issues its server certificate with it. */
    private val caOwn: Boolean get() = file("ca.own").exists()
    /** An own server certificate (setServer), used as it is. */
    private val serverOwn: Boolean get() = file("own.crt").exists() && file("own.key").exists()
    private val prefs = context.getSharedPreferences("tls", Context.MODE_PRIVATE)
    private val lock = Any()
    private var last: List<X509Certificate>? = null

    init {
        File(dir, "server.p12").delete()   // the self-signed certificate of the first versions
    }

    // ---- what the web interface sets ----

    /** "Always use https": the interface's page asked for over http is sent to https. Off unless set. */
    var forceHttps: Boolean
        get() = prefs.getBoolean("force", false)
        set(on) { prefs.edit().putBoolean("force", on).commit() }

    /** More names the panel goes by, and IPv6/IPv4 prefixes whose addresses the CA may vouch for. */
    val extraHosts: List<String> get() = prefs.getString("hosts", "").orEmpty().split(',').filter { it.isNotEmpty() }

    /** Sets them; the CA certificate is made anew (same key), the server certificate too. Null when done. */
    fun setExtraHosts(hosts: List<String>): String? {
        val clean = hosts.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct()
        for (h in clean) {
            if ('/' in h) {
                if (Prefix.parse(h) == null) return "not a prefix of a home network: $h (IPv6 /32 to /64, IPv4 /8 to /32)"
            } else if (!NAME.matches(h) || h.length > 253) {
                return "not a name: $h (letters, digits, dots and dashes)"
            }
        }
        if (clean.joinToString(",").length > 1000) return "too many names"
        synchronized(lock) {
            prefs.edit().putString("hosts", clean.joinToString(",")).commit()
            // a new CA certificate for the new names (its key kept) -- an own CA's stays as it was given, the server
            // certificate takes the new names
            if (!caOwn) file("ca.crt").delete()
            file("srv.names").delete()
        }
        Log.i(TAG, "extra names: $clean")
        return null
    }

    /** New keys: a new CA and a new server certificate (every browser must trust the new CA); an own CA and an own
     *  server certificate go too -- the panel makes its own again. */
    fun renew() = synchronized(lock) {
        listOf("ca.key", "ca.crt", "ca.own", "srv.key", "srv.crt", "srv.names", "own.crt", "own.key").forEach { file(it).delete() }
        Log.w(TAG, "keys erased: a new CA comes")
    }

    /** Whether an address is in one of the prefixes added: then it goes into the server certificate. */
    fun covered(ip: InetAddress): Boolean = extraHosts.mapNotNull { Prefix.parse(it) }.any { it.contains(ip) }

    /** Whether the CA may vouch for `name`: under one of its suffixes or a name added. */
    fun allowed(name: String): Boolean =
        (SUFFIXES + extraHosts.filter { '/' !in it }).any { name == it || name.endsWith(".$it") }

    /** Whether a server certificate of one's own, if there is one, was made for `name` (lower case). */
    fun ownServerCovers(name: String): Boolean = synchronized(lock) {
        if (!serverOwn) return false
        val any = "*." + name.substringAfter('.', "")   // "*.home.example": one label
        runCatching { readChain("own.crt").firstOrNull()?.let { namesOf(it) } }.getOrNull().orEmpty()
            .any { it.lowercase() == name || it.lowercase() == any }
    }

    // ---- the certificates ----

    /**
     * The chain and key for `given`: the stored ones while they cover it, else a new server
     * certificate -- and the CA made first if there is none. `changed`: they differ from the last
     * ones returned (the https server must restart).
     */
    fun ensure(given: Names, deviceName: String): Pair<Material, Boolean> = synchronized(lock) {
        // a name added covers the names right under it too, as Settings → Security says: "kitchen.panel.myhome.example"
        // under "panel.myhome.example" -- a wildcard covers one label, and none under a single label ("*.example":
        // browsers refuse it), nor under an address written as a name ("10.0.0.5"); as the ESP32's
        val added = extraHosts.filter { '/' !in it }.flatMap { h ->
            if ('.' in h && h.any { it != '.' && !it.isDigit() }) listOf(h, "*.$h") else listOf(h)
        }
        val names = Names(given.dns + added, given.ips)
        dir.mkdirs()

        // an own server certificate: as it was given, whatever names the panel goes by
        if (serverOwn) {
            val chain = readChain("own.crt")
            val key = readKeys("own.key")
            if (chain.isNotEmpty() && key != null) {
                val changed = last != chain
                last = chain
                return@synchronized Material(chain, key.private) to changed
            }
            Log.w(TAG, "own server certificate unreadable: the panel issues its own again")
            listOf("own.crt", "own.key").forEach { file(it).delete() }
        }

        // its key kept when only its certificate goes (other names it may vouch for)
        var caKeys = readKeys("ca.key")
        var ca = readCert("ca.crt")
        if (caOwn && (caKeys == null || ca == null)) {
            Log.w(TAG, "own CA unreadable: the panel makes its own again")
            listOf("ca.key", "ca.crt", "ca.own").forEach { file(it).delete() }
            caKeys = null
            ca = null
        }
        if (caKeys == null) caKeys = newKey().also { writeKeys("ca.key", it) }
        if (!caOwn && (ca == null || !ca.publicKey.encoded.contentEquals(caKeys.public.encoded))) {
            Log.i(TAG, "making the panel's certificate authority")
            ca = issueCa(deviceName, caKeys)
            writeCert("ca.crt", ca)
            file("srv.names").delete()
        }

        val srvKeys = readKeys("srv.key") ?: newKey().also { writeKeys("srv.key", it) }
        var srv = readCert("srv.crt")
        val want = names.dns.map { it.lowercase() }.toSet() + names.ips.map { it.hostAddress!!.substringBefore('%') }
        val had = file("srv.names").takeIf { it.exists() }?.readText()?.lines()?.filter { it.isNotEmpty() }?.toSet()
        val renewAt = srv?.let { it.notAfter.time - TimeUnit.DAYS.toMillis(RENEW_DAYS) } ?: 0L
        if (srv == null || had == null || !had.containsAll(want) || System.currentTimeMillis() > renewAt ||
            !srv.publicKey.encoded.contentEquals(srvKeys.public.encoded) || srv.issuerX500Principal != ca!!.subjectX500Principal
        ) {
            Log.i(TAG, "issuing the server certificate for $want")
            srv = issueServer(names, deviceName, srvKeys.public, ca!!, caKeys.private)
            writeCert("srv.crt", srv)
            file("srv.names").writeText(want.sorted().joinToString("\n"))
        }

        val chain = listOf(srv, ca!!)
        val changed = last != chain
        last = chain
        Material(chain, srvKeys.private) to changed
    }

    /** The CA's certificate (PEM), for a browser to install; null if none yet. */
    fun caPem(): String? = synchronized(lock) { file("ca.crt").takeIf { it.exists() }?.readText() }

    fun info(): Info = synchronized(lock) {
        val ca = readCert("ca.crt")
        val own = serverOwn
        val srv = if (own) readChain("own.crt").firstOrNull() else readCert("srv.crt")
        Info(
            // as written ("CN=…,O=OHpanel"), not Java's RFC 2253 order
            ca = ca?.let { CaInfo(X509CertificateHolder(it.encoded).subject.toString(), fingerprint(it), day(it.notAfter), caOwn) },
            server = srv?.let { ServerInfo(own, fingerprint(it), day(it.notAfter), namesOf(it)) },
        )
    }

    // ---- own ones, as the ESP32's set_ca / set_server ----

    /**
     * An own CA instead of the one the panel made: its certificate and its private key (PEM; EC or RSA), e.g.
     * one CA for every panel of a house, trusted once. Checked: a CA certificate, the key its own. The server
     * certificate is issued by it from then on (its key kept); an own server certificate goes. Its key never
     * leaves the panel again. Null when done, else why not.
     */
    fun setCa(certPem: String, keyPem: String): String? {
        if (certPem.length > PEM_MAX || keyPem.length > PEM_MAX) return "certificate or key too long"
        val cert = parseCerts(certPem)?.firstOrNull() ?: return "not a certificate (PEM)"
        if (cert.basicConstraints < 0) return "a server certificate, not a CA: use \"Use your own server certificate\" for it"
        val key = parseKey(keyPem) ?: return "not a private key (PEM, unencrypted; EC or RSA)"
        if (!pair(cert, key)) return "the key does not belong to the certificate"
        synchronized(lock) {
            dir.mkdirs()
            writeKeys("ca.key", KeyPair(cert.publicKey, key))
            writeCert("ca.crt", cert)
            file("ca.own").writeText("1")
            listOf("srv.crt", "srv.names", "own.crt", "own.key").forEach { file(it).delete() }
        }
        Log.w(TAG, "an own CA set: ${cert.subjectX500Principal}")
        return null
    }

    /**
     * An own server certificate instead of one the panel issues, e.g. from Let's Encrypt: the certificate with
     * its chain (PEM, the server's first) and its private key, used as they are, whatever names the panel goes
     * by. No key keeps the one the panel holds (a renewal with the same key). Checked: no CA, the key its own;
     * the dates are for whoever renews it, the panel does not. Null when done, else why not.
     */
    fun setServer(chainPem: String, keyPem: String?): String? {
        if (chainPem.length > CHAIN_MAX || (keyPem?.length ?: 0) > PEM_MAX) return "certificate or key too long"
        val chain = parseCerts(chainPem)?.takeIf { it.isNotEmpty() } ?: return "not a certificate (PEM)"
        if (chain[0].basicConstraints >= 0) return "a CA certificate: use \"Use your own CA\" for it"
        val kept = keyPem.isNullOrBlank()
        val key = if (kept) synchronized(lock) { readKeys("own.key")?.private } ?: return "needs its private key: the panel has none yet"
        else parseKey(keyPem!!) ?: return "not a private key (PEM, unencrypted; EC or RSA)"
        if (!pair(chain[0], key)) return if (kept) "made with a new key: send that key with it"
        else "the key does not belong to the certificate (the first in the file, the server's)"
        synchronized(lock) {
            dir.mkdirs()
            writeKeys("own.key", KeyPair(chain[0].publicKey, key))   // the key first: a chain that fails keeps it
            file("own.crt").writeText(chain.joinToString("") { pem(it) })
        }
        Log.w(TAG, "an own server certificate set: ${chain[0].subjectX500Principal}")
        return null
    }

    /** Back to the server certificate the panel issues. */
    fun clearServer() = synchronized(lock) { listOf("own.crt", "own.key").forEach { file(it).delete() } }

    /** Certificates from PEM as Android itself reads them (what it cannot read, Netty could not serve). */
    private fun parseCerts(pem: String): List<X509Certificate>? = runCatching {
        CertificateFactory.getInstance("X.509").generateCertificates(pem.trim().byteInputStream())
            .map { it as X509Certificate }
    }.getOrNull()

    /** A private key from PEM ("PRIVATE KEY", "EC PRIVATE KEY", "RSA PRIVATE KEY"), unencrypted. */
    private fun parseKey(pem: String): PrivateKey? = runCatching {
        PEMParser(StringReader(pem)).use { p ->
            var o = p.readObject()
            while (o != null && o !is PEMKeyPair && o !is PrivateKeyInfo) o = p.readObject()   // e.g. EC PARAMETERS first
            val info = when (o) {
                is PEMKeyPair -> o.privateKeyInfo
                is PrivateKeyInfo -> o
                else -> return null
            }
            KeyFactory.getInstance(algorithmOf(info.privateKeyAlgorithm.algorithm.id) ?: return null)
                .generatePrivate(PKCS8EncodedKeySpec(info.encoded))
        }
    }.onFailure { Log.w(TAG, "unreadable key", it) }.getOrNull()

    /** Whether `key` is the private key of `cert`: a signature made with it checks out with the certificate. */
    private fun pair(cert: X509Certificate, key: PrivateKey): Boolean = runCatching {
        val data = "ohpanel".toByteArray()
        val alg = signatureFor(key)
        val sig = Signature.getInstance(alg).apply { initSign(key); update(data) }.sign()
        Signature.getInstance(alg).apply { initVerify(cert.publicKey); update(data) }.verify(sig)
    }.getOrDefault(false)

    // ---- making them ----

    private fun issueCa(deviceName: String, keys: KeyPair): X509Certificate {
        val dn = X500Name("CN=OHpanel $deviceName CA,O=OHpanel")
        val public = keys.public
        val ext = JcaX509ExtensionUtils()
        val builder = JcaX509v3CertificateBuilder(dn, serial(), CA_FROM, CA_TO, dn, public)
            .addExtension(Extension.basicConstraints, true, BasicConstraints(0))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.keyCertSign or KeyUsage.cRLSign))
            .addExtension(Extension.subjectKeyIdentifier, false, ext.createSubjectKeyIdentifier(public))
            .addExtension(Extension.authorityKeyIdentifier, false, ext.createAuthorityKeyIdentifier(public))
            .addExtension(Extension.nameConstraints, true, nameConstraints())
        return sign(builder, keys.private)
    }

    private fun issueServer(
        names: Names, deviceName: String, public: java.security.PublicKey, ca: X509Certificate, caKey: PrivateKey,
    ): X509Certificate {
        val now = System.currentTimeMillis()
        val subject = X500Name("CN=${names.dns.firstOrNull() ?: deviceName},O=OHpanel")
        val alt = names.dns.map { GeneralName(GeneralName.dNSName, it) } +
            names.ips.map { GeneralName(GeneralName.iPAddress, DEROctetString(it.address)) }
        val ext = JcaX509ExtensionUtils()
        val builder = JcaX509v3CertificateBuilder(
            // the issuer exactly as the CA certificate has it
            X509CertificateHolder(ca.encoded).subject, serial(),
            Date(now - TimeUnit.DAYS.toMillis(1)), Date(now + TimeUnit.DAYS.toMillis(SERVER_DAYS)),
            subject, public,
        )
            .addExtension(Extension.basicConstraints, true, BasicConstraints(false))
            .addExtension(Extension.keyUsage, true, KeyUsage(KeyUsage.digitalSignature))
            .addExtension(Extension.extendedKeyUsage, false, ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth))
            .addExtension(Extension.subjectKeyIdentifier, false, ext.createSubjectKeyIdentifier(public))
            .addExtension(Extension.authorityKeyIdentifier, false, ext.createAuthorityKeyIdentifier(ca))
            .addExtension(Extension.subjectAlternativeName, false, GeneralNames(alt.toTypedArray()))
        return sign(builder, caKey)
    }

    /** What the CA may vouch for (RFC 5280 4.2.1.10): the ESP32's list, and the names and prefixes added. */
    private fun nameConstraints(): NameConstraints {
        val subtrees = mutableListOf<GeneralSubtree>()
        fun dns(name: String) = subtrees.add(GeneralSubtree(GeneralName(GeneralName.dNSName, name)))
        fun ip(addrMask: ByteArray) = subtrees.add(GeneralSubtree(GeneralName(GeneralName.iPAddress, DEROctetString(addrMask))))
        SUFFIXES.forEach(::dns)
        for (h in extraHosts) Prefix.parse(h)?.let { ip(it.address + it.mask) } ?: dns(h)
        listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "169.254.0.0/16", "fc00::/7", "fe80::/10")
            .forEach { p -> Prefix.parse(p, any = true)!!.let { ip(it.address + it.mask) } }
        return NameConstraints(subtrees.toTypedArray(), null)
    }

    private fun sign(builder: X509v3CertificateBuilder, key: PrivateKey): X509Certificate =
        JcaX509CertificateConverter().getCertificate(builder.build(JcaContentSignerBuilder(signatureFor(key)).build(key)))

    /** An own CA's key may be RSA; the panel's are EC. */
    private fun signatureFor(key: PrivateKey) = if (key.algorithm == "RSA") "SHA256withRSA" else "SHA256withECDSA"

    private fun newKey(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), SecureRandom()) }.generateKeyPair()

    /** A positive 16-byte serial without a leading zero byte, as the ESP32's. */
    private fun serial(): BigInteger {
        val b = ByteArray(16).also { SecureRandom().nextBytes(it) }
        b[0] = ((b[0].toInt() and 0x7F) or 0x01).toByte()
        return BigInteger(b)
    }

    // ---- files ----

    private fun file(name: String) = File(dir, name)

    private fun readCert(name: String): X509Certificate? = runCatching {
        val f = file(name).takeIf { it.exists() } ?: return null
        PEMParser(StringReader(f.readText())).use { p ->
            JcaX509CertificateConverter().getCertificate(p.readObject() as X509CertificateHolder)
        }
    }.onFailure { Log.w(TAG, "unreadable $name", it) }.getOrNull()

    private fun writeCert(name: String, cert: X509Certificate) = file(name).writeText(pem(cert))

    private fun readChain(name: String): List<X509Certificate> =
        file(name).takeIf { it.exists() }?.readText()?.let { parseCerts(it) }.orEmpty()

    private fun algorithmOf(oid: String): String? = when (oid) {
        "1.2.840.10045.2.1" -> "EC"
        "1.2.840.113549.1.1.1" -> "RSA"
        else -> null
    }

    /**
     * A key pair: the private key as PKCS#8 ("PRIVATE KEY"), the public one beside it ("PUBLIC KEY"), both in
     * the bytes Android's generator made, and read back by Android's own KeyFactory. Not BouncyCastle's
     * key objects: a key it reads may name its curve by its parameters, and a certificate with such a key
     * Android's Conscrypt cannot read.
     */
    private fun readKeys(name: String): KeyPair? = runCatching {
        val f = file(name).takeIf { it.exists() } ?: return null
        PemReader(StringReader(f.readText())).use { r ->
            val private = r.readPemObject().also { require(it.type == "PRIVATE KEY") }.content
            val public = r.readPemObject().also { require(it.type == "PUBLIC KEY") }.content
            val alg = algorithmOf(SubjectPublicKeyInfo.getInstance(public).algorithm.algorithm.id) ?: return null
            val kf = KeyFactory.getInstance(alg)
            KeyPair(kf.generatePublic(X509EncodedKeySpec(public)), kf.generatePrivate(PKCS8EncodedKeySpec(private)))
        }
    }.onFailure { Log.w(TAG, "unreadable $name", it) }.getOrNull()

    private fun writeKeys(name: String, keys: KeyPair) {
        val f = file(name)
        val text = StringWriter().also { w ->
            PemWriter(w).use {
                it.writeObject(PemObject("PRIVATE KEY", keys.private.encoded))   // PKCS#8
                it.writeObject(PemObject("PUBLIC KEY", keys.public.encoded))     // SubjectPublicKeyInfo
            }
        }.toString()
        f.writeText(text)
        f.setReadable(false, false); f.setReadable(true, true)
    }

    private fun pem(o: Any): String = StringWriter().also { w -> JcaPEMWriter(w).use { it.writeObject(o) } }.toString()

    private fun fingerprint(c: X509Certificate) =
        MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString(":") { "%02X".format(it) }

    private fun day(d: Date) = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(d)

    private fun namesOf(c: X509Certificate): List<String> = c.subjectAlternativeNames.orEmpty().mapNotNull { it[1] as? String }

    /** "2001:db8:1:2::/64" or "a.b.c.d/n": the address and its mask, as a name constraint holds them. */
    class Prefix(val address: ByteArray, val mask: ByteArray) {
        fun contains(ip: InetAddress): Boolean {
            val a = ip.address
            if (a.size != address.size) return false
            return a.indices.all { (a[it].toInt() and mask[it].toInt()) == address[it].toInt() }
        }

        companion object {
            /** A prefix of a home network: IPv6 /32 to /64, IPv4 /8 to /32 -- `any` for the CA's built-in ones. */
            fun parse(s: String, any: Boolean = false): Prefix? {
                val slash = s.indexOf('/').takeIf { it > 0 } ?: return null
                val bits = s.substring(slash + 1).toIntOrNull() ?: return null
                val text = s.substring(0, slash)
                if (!text.contains(':') && !text.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))) return null
                val addr = runCatching { InetAddress.getByName(text).address }.getOrNull() ?: return null
                val v6 = addr.size == 16
                if (!any && (if (v6) bits !in 32..64 else bits !in 8..32)) return null
                if (bits !in 0..addr.size * 8) return null
                val mask = ByteArray(addr.size) { i ->
                    val b = (bits - i * 8).coerceIn(0, 8)
                    if (b == 0) 0 else (0xFF shl (8 - b)).toByte()
                }
                return Prefix(ByteArray(addr.size) { (addr[it].toInt() and mask[it].toInt()).toByte() }, mask)
            }
        }
    }
}
