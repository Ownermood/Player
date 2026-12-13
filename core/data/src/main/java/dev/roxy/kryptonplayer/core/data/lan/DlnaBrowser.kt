package dev.roxy.kryptonplayer.core.data.lan

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI

/** Finds DLNA / UPnP media servers on the Wi-Fi and browses their folders. */
object DlnaBrowser {
    private const val TAG = "VillanDlna"
    private const val CONTENT_DIRECTORY = "urn:schemas-upnp-org:service:ContentDirectory:1"

    /** Blocking: call off the main thread. */
    fun discover(context: Context, timeoutMs: Long = 4000): List<DlnaServer> {
        val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = wifi?.createMulticastLock("villan-dlna")?.apply { setReferenceCounted(false) }
        val locations = linkedSetOf<String>()
        try {
            runCatching { lock?.acquire() }
            DatagramSocket().use { socket ->
                socket.soTimeout = 600
                val group = InetAddress.getByName("239.255.255.250")
                for (st in listOf(CONTENT_DIRECTORY, "urn:schemas-upnp-org:device:MediaServer:1", "ssdp:all")) {
                    val msg = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $st\r\n\r\n"
                    val bytes = msg.toByteArray()
                    repeat(2) { socket.send(DatagramPacket(bytes, bytes.size, group, 1900)) }
                }
                val deadline = System.currentTimeMillis() + timeoutMs
                val buf = ByteArray(4096)
                while (System.currentTimeMillis() < deadline) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    val text = String(packet.data, 0, packet.length)
                    text.lineSequence()
                        .firstOrNull { it.startsWith("location:", ignoreCase = true) }
                        ?.substringAfter(':')?.trim()
                        ?.takeIf { it.startsWith("http://", ignoreCase = true) }
                        ?.let { locations += it }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "discover failed", t)
        } finally {
            runCatching { lock?.release() }
        }
        return locations.mapNotNull { loc -> runCatching { describe(loc) }.getOrNull() }
            .distinctBy { it.controlUrl }
    }

    private fun describe(location: String): DlnaServer? {
        val xml = LanHttp.request(location)
        val parser = Xml.newPullParser().apply { setInput(StringReader(xml)) }
        var friendly: String? = null
        var urlBase: String? = null
        var inService = false
        var serviceType: String? = null
        var controlUrl: String? = null
        var found: String? = null
        var tag = ""
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    tag = parser.name
                    if (tag == "service") { inService = true; serviceType = null; controlUrl = null }
                }
                XmlPullParser.TEXT -> {
                    val t = parser.text.trim()
                    if (t.isNotEmpty()) when {
                        tag == "friendlyName" && friendly == null -> friendly = t
                        tag == "URLBase" -> urlBase = t
                        inService && tag == "serviceType" -> serviceType = t
                        inService && tag == "controlURL" -> controlUrl = t
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "service") {
                        if (serviceType?.startsWith("urn:schemas-upnp-org:service:ContentDirectory") == true && found == null) {
                            found = controlUrl
                        }
                        inService = false
                    }
                    tag = ""
                }
            }
            parser.next()
        }
        val control = found ?: return null
        val absolute = URI(urlBase ?: location).resolve(control).toString()
        return DlnaServer(name = friendly ?: URI(location).host, controlUrl = absolute)
    }

    /** Lists one folder. [objectId] "0" is the server's root. Blocking: call off the main thread. */
    fun browse(server: DlnaServer, objectId: String = "0"): List<LanEntry> {
        val soap = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
<s:Body><u:Browse xmlns:u="$CONTENT_DIRECTORY">
<ObjectID>${escape(objectId)}</ObjectID><BrowseFlag>BrowseDirectChildren</BrowseFlag><Filter>*</Filter>
<StartingIndex>0</StartingIndex><RequestedCount>500</RequestedCount><SortCriteria></SortCriteria>
</u:Browse></s:Body></s:Envelope>"""
        val response = LanHttp.request(
            server.controlUrl,
            method = "POST",
            headers = mapOf(
                "Content-Type" to "text/xml; charset=\"utf-8\"",
                "SOAPACTION" to "\"$CONTENT_DIRECTORY#Browse\"",
            ),
            body = soap.toByteArray(Charsets.UTF_8),
        )
        val didl = extractResult(response) ?: return emptyList()
        return parseDidl(didl)
    }

    private fun extractResult(soapResponse: String): String? {
        val parser = Xml.newPullParser().apply { setInput(StringReader(soapResponse)) }
        var inResult = false
        val sb = StringBuilder()
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> if (parser.name == "Result") inResult = true
                XmlPullParser.TEXT -> if (inResult) sb.append(parser.text)
                XmlPullParser.END_TAG -> if (parser.name == "Result") return sb.toString()
            }
            parser.next()
        }
        return sb.toString().ifEmpty { null }
    }

    private fun parseDidl(didl: String): List<LanEntry> {
        val parser = Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            setInput(StringReader(didl))
        }
        val folders = mutableListOf<LanEntry>()
        val videos = mutableListOf<LanEntry>()
        var id = ""
        var title = ""
        var upnpClass = ""
        var resUrl: String? = null
        var resIsVideo = false
        var resProto = ""
        var tag = ""
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            when (parser.eventType) {
                XmlPullParser.START_TAG -> {
                    tag = parser.name
                    when (tag) {
                        "container", "item" -> {
                            id = parser.getAttributeValue(null, "id").orEmpty()
                            title = ""; upnpClass = ""; resUrl = null; resIsVideo = false
                        }
                        "res" -> resProto = parser.getAttributeValue(null, "protocolInfo").orEmpty()
                    }
                }
                XmlPullParser.TEXT -> {
                    val t = parser.text.trim()
                    if (t.isNotEmpty()) when (tag) {
                        "dc:title" -> title += t
                        "upnp:class" -> upnpClass = t
                        "res" -> {
                            val isVideo = resProto.contains("video", true)
                            if (resUrl == null || (isVideo && !resIsVideo)) { resUrl = t; resIsVideo = isVideo }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    when (parser.name) {
                        "container" -> if (id.isNotEmpty()) folders += LanEntry(title.ifBlank { id }, id, isFolder = true)
                        "item" -> {
                            val url = resUrl
                            val video = upnpClass.contains("videoItem", true) || resIsVideo
                            if (url != null && video) videos += LanEntry(title.ifBlank { url.substringAfterLast('/') }, url, isFolder = false)
                        }
                    }
                    tag = ""
                }
            }
            parser.next()
        }
        return folders + videos
    }

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
}
