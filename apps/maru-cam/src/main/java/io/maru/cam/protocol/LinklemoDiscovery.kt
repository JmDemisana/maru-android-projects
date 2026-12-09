package io.maru.cam.protocol

import android.content.Context
import android.net.wifi.WifiManager
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.zip.GZIPInputStream

data class DiscoveredCamera(
    val did: String,
    val ip: String,
    val port: Int,
    val firmware: String,
    val secret: String,
    val hasMic: Boolean,
    val hasNightVision: Boolean,
    val hasFlip: Boolean,
    val hasBattery: Boolean
)

object LinklemoDiscovery {
    fun discover(
        context: Context?,
        directIp: String? = null,
        timeoutMs: Long = 2600L,
        rounds: Int = 2,
        prekey: String = PprpcProtocol.DEFAULT_PREKEY
    ): List<DiscoveredCamera> {
        val wifi = context?.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val mcastLock = try {
            wifi?.createMulticastLock("maru_cam_discovery")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
            null
        }

        val found = LinkedHashMap<String, DiscoveredCamera>()
        val targets = buildTargets(directIp)
        val ping = PprpcProtocol.buildDiscoveryPing()

        var sock: DatagramSocket? = null
        try {
            sock = DatagramSocket()
            sock.broadcast = true
            sock.soTimeout = 250
            val rxBuf = ByteArray(65535)

            for (round in 0 until rounds) {
                for (addr in targets) {
                    try {
                        val pkt = DatagramPacket(ping, ping.size, addr, PprpcProtocol.DEFAULT_PORT)
                        sock.send(pkt)
                    } catch (_: Exception) {
                    }
                }
                if (round == 0) {
                    sweepLocalSubnets(sock, ping)
                }
                val deadline = System.currentTimeMillis() + (timeoutMs / rounds.coerceAtLeast(1))
                while (System.currentTimeMillis() < deadline) {
                    val rx = DatagramPacket(rxBuf, rxBuf.size)
                    try {
                        sock.receive(rx)
                        val data = rxBuf.copyOfRange(0, rx.length)
                        val srcIp = rx.address?.hostAddress ?: continue
                        val cam = parseDiscoveryReply(data, srcIp, prekey)
                        if (cam != null) {
                            found[cam.did] = cam
                        }
                    } catch (_: SocketTimeoutException) {
                        // continue until deadline
                    }
                }
            }
        } finally {
            try {
                sock?.close()
            } catch (_: Exception) {
            }
            try {
                if (mcastLock?.isHeld == true) mcastLock.release()
            } catch (_: Exception) {
            }
        }

        return found.values.sortedBy { it.ip }
    }

    internal fun parseDiscoveryReply(
        data: ByteArray,
        sourceIp: String,
        prekey: String = PprpcProtocol.DEFAULT_PREKEY
    ): DiscoveredCamera? {
        if (data.size < 6) return null
        if (data[0] != PprpcProtocol.UDP_PREFIX[0] || data[1] != PprpcProtocol.UDP_PREFIX[1]) return null
        if (((data[2].toInt() and 0xFF) ushr 4) != 4) return null

        return try {
            val lenRes = PprpcProtocol.decodeVarint(data, 3)
            val bodyEnd = lenRes.nextIndex + lenRes.value.toInt()
            if (bodyEnd > data.size || bodyEnd <= lenRes.nextIndex) return null
            val body = data.copyOfRange(lenRes.nextIndex, bodyEnd)
            val hdr = PprpcProtocol.parseCtrlExhdr(body)
            val pt = PprpcProtocol.ctrlDecrypt(hdr.cmd, hdr.seq, hdr.rpc, hdr.ciphertext, prekey)
                ?: return null
            val fields = PprpcProtocol.pbParse(pt)

            fun str(f: Int): String =
                (fields[f]?.firstOrNull() as? ByteArray)?.toString(StandardCharsets.UTF_8).orEmpty()

            val did = str(1)
            val secret = str(8)
            if (did.isBlank() || secret.isBlank()) return null

            val port = (fields[4]?.firstOrNull() as? Long)?.toInt() ?: PprpcProtocol.DEFAULT_PORT
            val fw = str(5)

            var hasMic = true
            var hasNight = true
            var hasFlip = true
            var hasBattery = false

            val skillRaw = fields[9]?.firstOrNull() as? ByteArray
            if (skillRaw != null && skillRaw.size >= 2 &&
                skillRaw[0] == 0x1F.toByte() && skillRaw[1] == 0x8B.toByte()
            ) {
                try {
                    val jsonStr = GZIPInputStream(ByteArrayInputStream(skillRaw))
                        .bufferedReader(StandardCharsets.UTF_8)
                        .use { it.readText() }
                    val root = JSONObject(jsonStr)
                    hasBattery = root.optJSONObject("base")?.optInt("battery", 0) == 1
                    val mconf = root.optJSONArray("mconf")
                    if (mconf != null && mconf.length() > 0) {
                        val conf = mconf.optJSONObject(0)?.optJSONObject("conf")
                        if (conf != null) {
                            hasMic = conf.optInt("mic", 1) != 0
                            hasNight = conf.optInt("ircut_level", 1) != 0
                            hasFlip = conf.optInt("flip", 1) != 0
                        }
                    }
                } catch (_: Exception) {
                }
            }

            DiscoveredCamera(
                did = did,
                ip = sourceIp,
                port = port,
                firmware = fw,
                secret = secret,
                hasMic = hasMic,
                hasNightVision = hasNight,
                hasFlip = hasFlip,
                hasBattery = hasBattery
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun buildTargets(directIp: String?): List<InetAddress> {
        val targets = LinkedHashSet<InetAddress>()
        if (!directIp.isNullOrBlank()) {
            try {
                targets.add(InetAddress.getByName(directIp.trim()))
            } catch (_: Exception) {
            }
        }
        try {
            targets.add(InetAddress.getByName("255.255.255.255"))
        } catch (_: Exception) {
        }
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    val bcast = ia.broadcast
                    if (bcast is Inet4Address) {
                        targets.add(bcast)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return targets.toList()
    }

    private fun sweepLocalSubnets(sock: DatagramSocket, ping: ByteArray) {
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            val swept = HashSet<String>()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                for (ia in iface.interfaceAddresses) {
                    val addr = ia.address
                    if (addr !is Inet4Address) continue
                    val raw = addr.address
                    if (raw.size != 4) continue
                    val prefix = "${raw[0].toInt() and 0xFF}.${raw[1].toInt() and 0xFF}.${raw[2].toInt() and 0xFF}"
                    if (!swept.add(prefix)) continue
                    val selfLast = raw[3].toInt() and 0xFF
                    for (host in 1..254) {
                        if (host == selfLast) continue
                        try {
                            val dst = InetAddress.getByAddress(
                                byteArrayOf(raw[0], raw[1], raw[2], host.toByte())
                            )
                            sock.send(DatagramPacket(ping, ping.size, dst, PprpcProtocol.DEFAULT_PORT))
                        } catch (_: Exception) {
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
    }
}
