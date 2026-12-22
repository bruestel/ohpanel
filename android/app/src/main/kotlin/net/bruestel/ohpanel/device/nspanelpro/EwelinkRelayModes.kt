package net.bruestel.ohpanel.device.nspanelpro

import android.content.Context
import android.util.Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.bruestel.ohpanel.relay.RelayModes
import net.bruestel.ohpanel.relay.RelayModes.Modes
import net.bruestel.ohpanel.relay.RelayModes.Relay
import net.bruestel.ohpanel.system.Root

/**
 * How the eWeLink app drives the relays (its RelayManager, RelayController), read and set:
 *
 * - interlock: only one relay on at a time (its "lock"); switched on, it sets pulse and power-on back to their
 *   defaults, as the eWeLink app does
 * - pulse: a relay switched on goes off again after `width` ms ("pulses")
 * - power-on: off, on or as before after a power cut ("configure"; the driver keeps it, /sys/class/st_relay/mode:
 *   0 off, 1 on, 2 as before, one per relay; the eWeLink app reads it from there as it starts)
 * - separated: the relay detached from its switch on the eWeLink app's screen ("relaySeparations"); an eWeLink
 *   thermostat that drives a relay needs it so
 *
 * The eWeLink app takes them from its cloud only (UpdateHandler.handleParams, the phone app's settings): here they
 * are written where it keeps them, `local_relay_config` in its settings file (its Gson form of RelayConfig), and it
 * is restarted to read them (EwelinkConfig, a few seconds) -- the power-on mode into the driver too.
 *
 * Its thermostats (its own system: rooms, schedules) are only told: one whose output is a relay of the panel's own
 * (thermostat_systems.exec_deviceId and exec_outlet in its database; the panel itself is the device of type
 * 'device').
 */
class EwelinkRelayModes(private val context: Context, private val count: Int) : RelayModes {
    companion object {
        private const val TAG = "OHpanel.RelayModes"
        private const val KEY = "local_relay_config"
        private const val MODE = "/sys/class/st_relay/mode"
        private const val DEFAULT_WIDTH = 500
        private val GSON_MODE = mapOf("off" to "OFF", "on" to "ON", "stay" to "STAY")
        private val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

        private fun stored(): JsonObject? = EwelinkConfig.read()?.let { EwelinkConfig.string(it, KEY) }
            ?.let { runCatching { lenient.parseToJsonElement(it).jsonObject }.getOrNull() }

        /** Whether only one relay may be on at a time, as the eWeLink app keeps it. */
        fun interlock(): Boolean = stored()?.get("lockEnabled")?.jsonPrimitive?.booleanOrNull ?: false
    }

    /** As the eWeLink app has them now; its defaults where it keeps none. */
    override fun read(): Modes {
        val stored = stored()
        val modes = (Root.run("cat $MODE").output.trim().split(',').map { it.trim() })
        val thermostats = thermostats()
        fun entry(list: String, outlet: Int): JsonObject? = runCatching {
            stored?.get(list)?.jsonArray?.map { it.jsonObject }?.firstOrNull { it["outlet"]?.jsonPrimitive?.intOrNull == outlet }
        }.getOrNull()
        val relays = (0 until count).map { o ->
            val pulse = entry("pulseConfig", o)
            Relay(
                pulse = pulse?.get("pulse")?.jsonPrimitive?.booleanOrNull ?: false,
                pulseMs = pulse?.get("width")?.jsonPrimitive?.intOrNull ?: DEFAULT_WIDTH,
                powerOn = when (modes.getOrNull(o)) { "1" -> "on"; "2" -> "stay"; else -> "off" },
                separated = (entry("relaySeparations", o)?.get("enable")?.jsonPrimitive?.intOrNull ?: 0) == 1,
                thermostat = thermostats[o],
            )
        }
        val interlock = stored?.get("lockEnabled")?.jsonPrimitive?.booleanOrNull ?: false
        return Modes(interlock, relays)
    }

    /** outlet (0-based) -> the name of the eWeLink thermostat that drives it */
    private fun thermostats(): Map<Int, String> {
        val sql = "select s.exec_outlet, s.name from thermostat_systems s join devices d on d.deviceId = s.exec_deviceId " +
            "where d.type = 'device' and s.exec_outlet is not null"
        val rows = EwelinkDb.query(sql) ?: return emptyMap()
        return rows.mapNotNull { p -> p.getOrNull(0)?.toIntOrNull()?.let { it to (p.drop(1).joinToString("|").ifEmpty { null } ?: "a thermostat") } }.toMap()
    }

    /** Checks and sets them; null when done, else why not. */
    override fun set(m: Modes): String? {
        if (m.relays.size != count) return "relays: $count of them"
        m.relays.forEachIndexed { i, r ->
            if (r.powerOn !in RelayModes.POWER_ON) return "relay ${i + 1}: power_on is off, on or stay"
            if (r.pulseMs !in 100..3_600_000) return "relay ${i + 1}: pulse_ms from 100 to 3600000"
        }
        // as the eWeLink app does it: with the interlock, no pulse and power-on off
        val relays = if (m.interlock) m.relays.map { it.copy(pulse = false, powerOn = "off") } else m.relays
        // into what the eWeLink app keeps: fields OHpanel does not know are left as they are
        val stored = stored() ?: JsonObject(emptyMap())
        val ours = buildJsonObject {
            put("lockEnabled", m.interlock)
            put("startupConfig", buildJsonArray {
                relays.forEachIndexed { o, r -> add(buildJsonObject { put("outlet", o); put("startupMode", GSON_MODE.getValue(r.powerOn)) }) }
            })
            put("pulseConfig", buildJsonArray {
                relays.forEachIndexed { o, r -> add(buildJsonObject { put("pulse", r.pulse); put("width", r.pulseMs); put("outlet", o) }) }
            })
            put("relaySeparations", buildJsonArray {
                relays.forEachIndexed { o, r -> add(buildJsonObject { put("outlet", o); put("enable", if (r.separated) 1 else 0) }) }
            })
        }
        val config = JsonObject(stored + ours)
        // the power-on mode into the driver first: the eWeLink app takes it from there as it starts
        val mode = relays.joinToString(",") { RelayModes.POWER_ON.indexOf(it.powerOn).toString() }
        val w = Root.run("echo $mode > $MODE")
        if (!w.ok) return "writing the power-on mode failed: ${w.output.take(200)}"
        Log.i(TAG, "relay modes: $config, power-on $mode")
        return EwelinkConfig.put(context, mapOf(KEY to config.toString()))
    }
}
