package net.bruestel.ohpanel.device.nspanelpro

import android.util.Log
import org.eclipse.paho.mqttv5.client.IMqttToken
import org.eclipse.paho.mqttv5.client.MqttCallback
import org.eclipse.paho.mqttv5.client.MqttClient
import org.eclipse.paho.mqttv5.client.MqttConnectionOptions
import org.eclipse.paho.mqttv5.client.MqttDisconnectResponse
import org.eclipse.paho.mqttv5.client.persist.MemoryPersistence
import org.eclipse.paho.mqttv5.common.MqttException
import org.eclipse.paho.mqttv5.common.MqttMessage
import org.eclipse.paho.mqttv5.common.packet.MqttProperties
import org.eclipse.paho.mqttv5.common.packet.UserProperty
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * The panel set through the eWeLink app, on the panel's internal MQTT broker (Termux's mosquitto, 127.0.0.1:1884):
 * what its Home Assistant sync takes from Home Assistant (SyncDevicesToHA, TopicHandler, NSPanelProUpdateParams):
 *
 *     bridge/system/update/information  {"switches": [{"outlet": 0, "switch": "on"}]}   outlet 0: relay 1
 *                                       {"screen_brightness": 45, "auto_brightness_state": "off",
 *                                        "proximity_wake": "on", "screen_state": "on", ...}
 *
 * MQTT 5, with the user properties reqSequence and reqClientId (without them its handler fails, a
 * NullPointerException); its answer on bridge/system/update-result/information with the same reqSequence. It goes
 * the way a touch on its own screen goes (OperatorUtil.changeDeviceStatus): its rules hold (lock, interlock, pulse),
 * its screen, the cloud, Matter and Home Assistant learn of it. The user is one in the broker's ACL, as the eWeLink
 * app's own code has it (ZigbeeManager, MQTTConfigManager); the broker listens on the loopback only.
 */
class EwelinkBus {
    companion object {
        private const val TAG = "OHpanel.EwelinkBus"
        private const val URI = "tcp://127.0.0.1:1884"
        private const val USER = "app_dev_1"
        private const val PASSWORD = "12345678"
        private const val CLIENT_ID = "ohpanel"
        private const val UPDATE = "bridge/system/update/information"
        private const val RESULT = "bridge/system/update-result/information"
        private const val ANSWER_MS = 4000L

        /** what update and switch return: sent, but nothing came back; taken, but its rules forbid it */
        const val NO_ANSWER = "the eWeLink app did not answer"
        const val REFUSED = "the eWeLink app refused it"
    }

    private var client: MqttClient? = null
    private val sequence = AtomicLong(System.currentTimeMillis())
    private val waiting = ConcurrentHashMap<String, CompletableFuture<String>>()

    private fun connected(): MqttClient {
        client?.takeIf { it.isConnected }?.let { return it }
        runCatching { client?.close(true) }
        val c = MqttClient(URI, CLIENT_ID, MemoryPersistence())
        try {
            c.setCallback(object : MqttCallback {
                override fun messageArrived(topic: String, message: MqttMessage) {
                    val seq = message.properties?.userProperties?.firstOrNull { it.key == "reqSequence" }?.value ?: return
                    waiting.remove(seq)?.complete(String(message.payload))
                }
                override fun disconnected(response: MqttDisconnectResponse?) { Log.i(TAG, "disconnected: ${response?.reasonString}") }
                override fun mqttErrorOccurred(exception: MqttException?) { Log.w(TAG, "error", exception) }
                override fun deliveryComplete(token: IMqttToken?) {}
                override fun connectComplete(reconnect: Boolean, serverURI: String?) {}
                override fun authPacketArrived(reasonCode: Int, properties: MqttProperties?) {}
            })
            c.connect(MqttConnectionOptions().apply {
                userName = USER
                password = PASSWORD.toByteArray()
                isCleanStart = true
                connectionTimeout = 3
                keepAliveInterval = 60
            })
            c.subscribe(RESULT, 0)
        } catch (e: Exception) {
            // not left behind with its threads: tried again at the next update
            runCatching { c.close(true) }
            throw e
        }
        Log.i(TAG, "connected to the panel's broker")
        client = c
        return c
    }

    /** Switches relay `relay` (1, 2); null when the eWeLink app took it, else why not. */
    fun switch(relay: Int, on: Boolean): String? =
        update("""{"switches":[{"outlet":${relay - 1},"switch":"${if (on) "on" else "off"}"}]}""")

    /**
     * Sends an update (its JSON as NSPanelProUpdateParams has it); null when the eWeLink app took it, else why not
     * (no broker, no eWeLink app, no answer).
     */
    fun update(payload: String): String? = runCatching {
        // the connection under the lock, the wait for the answer not: a relay is not held up behind the screen
        val c = synchronized(this) { connected() }
        val seq = sequence.incrementAndGet().toString()
        val answer = CompletableFuture<String>().also { waiting[seq] = it }
        val msg = MqttMessage(payload.toByteArray()).apply {
            qos = 0
            properties = MqttProperties().apply {
                userProperties = listOf(UserProperty("reqSequence", seq), UserProperty("reqClientId", CLIENT_ID))
            }
        }
        c.publish(UPDATE, msg)
        val reply = runCatching { answer.get(ANSWER_MS, TimeUnit.MILLISECONDS) }.getOrNull()
        waiting.remove(seq)
        when {
            reply == null -> NO_ANSWER
            "\"received\":true" in reply.replace(" ", "") -> null
            else -> "$REFUSED: ${reply.take(200)}"
        }
    }.getOrElse { "the panel's broker is not reachable (${it.message})" }

    fun close() {
        runCatching { client?.disconnect(); client?.close(true) }
        client = null
    }
}
