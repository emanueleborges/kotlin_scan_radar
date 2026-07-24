package com.example.bleradar.mqtt

import android.os.Handler
import android.os.Looper
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Ponte MQTT para localização room-level:
 * cada scanner publica RSSI local; o app escolhe a sala do maior RSSI por MAC.
 */
class MqttRoomBridge(
    private val onStatus: (String) -> Unit,
    private val onSnapshot: (List<DeviceRoomFix>) -> Unit
) {
    data class Sighting(val mac: String, val name: String, val rssi: Double)
    data class DeviceRoomFix(
        val mac: String,
        val name: String,
        val room: String,
        val scannerId: String,
        val rssi: Double
    )

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var client: MqttClient? = null

    /** scannerId -> (room, sightings) */
    private val byScanner = LinkedHashMap<String, Pair<String, List<Sighting>>>()

    fun connect(brokerUri: String, scannerId: String) {
        io.execute {
            try {
                disconnectInternal()
                val id = "bleradar-${scannerId}-${UUID.randomUUID().toString().take(6)}"
                val c = MqttClient(brokerUri, id, MemoryPersistence())
                val opt = MqttConnectOptions().apply {
                    isAutomaticReconnect = true
                    isCleanSession = true
                    connectionTimeout = 8
                    keepAliveInterval = 30
                }
                c.setCallback(object : MqttCallbackExtended {
                    override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                        postStatus(if (reconnect) "reconectado" else "conectado · $serverURI")
                        try {
                            c.subscribe(TOPIC_ALL, 0)
                        } catch (e: Exception) {
                            postStatus("subscribe falhou: ${e.message}")
                        }
                    }

                    override fun connectionLost(cause: Throwable?) {
                        postStatus("desconectado: ${cause?.message ?: "?"}")
                    }

                    override fun messageArrived(topic: String?, message: MqttMessage?) {
                        if (message == null) return
                        parseAndMerge(String(message.payload))
                    }

                    override fun deliveryComplete(token: IMqttDeliveryToken?) = Unit
                })
                c.connect(opt)
                client = c
                postStatus("conectando…")
            } catch (e: Exception) {
                postStatus("erro: ${e.message}")
            }
        }
    }

    fun publishScan(scannerId: String, room: String, sightings: List<Sighting>) {
        io.execute {
            val c = client
            if (c == null || !c.isConnected) {
                postStatus("publique após conectar")
                return@execute
            }
            try {
                val arr = JSONArray()
                sightings.forEach { s ->
                    arr.put(
                        JSONObject()
                            .put("mac", s.mac)
                            .put("name", s.name)
                            .put("rssi", s.rssi)
                    )
                }
                val json = JSONObject()
                    .put("scannerId", scannerId)
                    .put("room", room)
                    .put("ts", System.currentTimeMillis())
                    .put("devices", arr)
                val topic = "bleradar/scan/$scannerId"
                c.publish(topic, MqttMessage(json.toString().toByteArray()).apply { qos = 0 })
                // também mescla localmente
                byScanner[scannerId] = room to sightings
                emitFixes()
                postStatus("publicado ${sightings.size} devices → $topic")
            } catch (e: Exception) {
                postStatus("publish falhou: ${e.message}")
            }
        }
    }

    fun disconnect() {
        io.execute { disconnectInternal() }
    }

    private fun disconnectInternal() {
        try {
            client?.disconnect()
            client?.close()
        } catch (_: Exception) {
        }
        client = null
        postStatus("desconectado")
    }

    private fun parseAndMerge(payload: String) {
        try {
            val o = JSONObject(payload)
            val scannerId = o.getString("scannerId")
            val room = o.getString("room")
            val arr = o.getJSONArray("devices")
            val list = mutableListOf<Sighting>()
            for (i in 0 until arr.length()) {
                val d = arr.getJSONObject(i)
                list += Sighting(
                    mac = d.getString("mac"),
                    name = d.optString("name", d.getString("mac")),
                    rssi = d.getDouble("rssi")
                )
            }
            synchronized(byScanner) {
                byScanner[scannerId] = room to list
            }
            emitFixes()
        } catch (_: Exception) {
        }
    }

    private fun emitFixes() {
        val fixes = LinkedHashMap<String, DeviceRoomFix>()
        synchronized(byScanner) {
            byScanner.forEach { (scannerId, pair) ->
                val (room, sightings) = pair
                sightings.forEach { s ->
                    val prev = fixes[s.mac]
                    if (prev == null || s.rssi > prev.rssi) {
                        fixes[s.mac] = DeviceRoomFix(s.mac, s.name, room, scannerId, s.rssi)
                    }
                }
            }
        }
        val list = fixes.values.sortedBy { it.room }
        main.post { onSnapshot(list) }
    }

    private fun postStatus(msg: String) {
        main.post { onStatus(msg) }
    }

    companion object {
        const val TOPIC_ALL = "bleradar/scan/#"
    }
}
