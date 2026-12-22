package net.bruestel.ohpanel.device.nspanelpro

import net.bruestel.ohpanel.system.Root
import android.os.Build

/**
 * The eWeLink app's database (Room, WAL): /data/data/com.eWeLinkControlPanel/databases/nspanelpro_database. Read only,
 * as root in init's mount namespace (an app's own su sees only its own /data/data on Android 11), with the system's
 * sqlite3. Never written. Android 8.1's sqlite3 (3.19, the first generation) has no -readonly yet: there the
 * connection is kept from writing by PRAGMA query_only.
 */
object EwelinkDb {
    private const val DB = "/data/data/${EwelinkConfig.PACKAGE}/databases/nspanelpro_database"

    /** The rows of `sql`, their columns; null when it could not be read (no eWeLink app, root not ready). */
    fun query(sql: String): List<List<String>>? {
        val ro = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "-readonly" else "-cmd 'PRAGMA query_only=1'"
        val r = runCatching { Root.runGlobal("/system/bin/sqlite3 $ro -separator '|' $DB ${Root.quote(sql)}") }.getOrNull()
        if (r == null || !r.ok) return null
        return r.output.lines().filter { it.isNotBlank() }.map { it.split('|').map(String::trim) }
    }
}
