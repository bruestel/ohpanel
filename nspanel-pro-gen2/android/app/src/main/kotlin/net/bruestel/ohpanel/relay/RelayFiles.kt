package net.bruestel.ohpanel.relay

import android.os.Build
import java.io.File

/**
 * The relays the panel has: the kernel driver st_relay's files /sys/class/st_relay/relay1, relay2, ... ("0", "1"),
 * counted once. The one place that says how many there are (PanelModel, SystemInfo, Relays): the hardware decides
 * what OHpanel offers, not the model's name. None on the first generation (NSPanel Pro, Pro 120, Android 8.1): its
 * firmware has the driver too, with relay1 to relay4 and nothing behind them.
 */
object RelayFiles {
    const val DIR = "/sys/class/st_relay"

    /** 1, 2, ...: the relays present, up to the first one missing */
    val numbers: List<Int> by lazy {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) emptyList() else (1..8).takeWhile { file(it).exists() }
    }

    fun file(n: Int) = File("$DIR/relay$n")

    /** On or off, null when it cannot be read. */
    fun read(n: Int): Boolean? = runCatching { file(n).readText().trim() == "1" }.getOrNull()
}
