package net.bruestel.ohpanel.system

/**
 * The eWeLink app's database (Room, WAL): /data/data/com.eWeLinkControlPanel/databases/nspanelpro_database. Read only,
 * as root in init's mount namespace (an app's own su sees only its own /data/data on Android 11), with the system's
 * sqlite3. Never written.
 */
object EwelinkDb {
    private const val DB = "/data/data/${EwelinkConfig.PACKAGE}/databases/nspanelpro_database"

    /** The rows of `sql`, their columns; null when it could not be read (no eWeLink app, root not ready). */
    fun query(sql: String): List<List<String>>? {
        val r = runCatching { Root.runGlobal("/system/bin/sqlite3 -readonly -separator '|' $DB ${Root.quote(sql)}") }.getOrNull()
        if (r == null || !r.ok) return null
        return r.output.lines().filter { it.isNotBlank() }.map { it.split('|').map(String::trim) }
    }
}
