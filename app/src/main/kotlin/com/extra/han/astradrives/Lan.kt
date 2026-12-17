package com.extra.han.astradrives

import android.content.Context
import android.net.*
import android.net.wifi.WifiManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.SystemClock
import java.io.IOException
import java.net.*
import java.util.UUID
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicBoolean

internal class LanError(val note: String) : IOException(note)

/** Capture a specific Wi-Fi network, local interface and address. Never chase it onto mobile data or a VPN. */
internal class Lan private constructor(
    val network: Network,
    private val source: LinkAddress,
    private val device: String?,
    private val gateway: InetAddress?,
) {
    val local: String get() = source.address.hostAddress!!
    private fun localPeer(peer: InetAddress): Boolean {
        if (peer !is Inet4Address || peer.isLoopbackAddress || peer.isMulticastAddress ||
            peer.isAnyLocalAddress || peer == source.address || source.prefixLength !in 1..32) return false
        return IpPrefix(source.address, source.prefixLength).contains(peer) &&
            (source.prefixLength >= 31 || peer != NetworkInterface.getByInetAddress(source.address)
                ?.interfaceAddresses?.firstOrNull { it.address == source.address }?.broadcast)
    }
    fun ip(host: String): String {
        if (!SharePath.validHost(host)) throw LanError("Enter a server name or IPv4 address.")
        val addresses = network.getAllByName(host)
        return addresses.firstOrNull { localPeer(it) }?.hostAddress
            ?: throw LanError("This server is outside the current Wi-Fi subnet.")
    }
    fun same(context: Context): Boolean {
        val other = runCatching { current(context) }.getOrNull() ?: return false
        return other.network == network && other.device == device && source == other.source && other.gateway == gateway
    }
    fun connect(context: Context, place: Place, login: Login?): SmbShare {
        if (place.guest != (login == null)) throw LanError("Sign in again.")
        val address = ip(place.path.host)
        if (!same(context)) throw LanError("Wi-Fi changed. Open the place again.")
        return SmbShare(address, place.path.folder, local, login?.user, login?.password, place.legacy, place.writable)
    }

    // Discovery is only run on demand. Query announcements and known guest servers, never sweep a subnet.
    @Suppress("DEPRECATION")
    fun discover(context: Context, known: List<Place>, extra: List<String>): List<Found> {
        val seen = ConcurrentHashMap.newKeySet<String>()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val wifi = context.getSystemService(WifiManager::class.java)
        val lock = wifi.createMulticastLock("AstraDiscovery").apply { setReferenceCounted(false) }
        val nsd = context.getSystemService(NsdManager::class.java)
        val stopped = AtomicBoolean(false)
        val queue = LinkedBlockingQueue<NsdServiceInfo>(24)
        fun add(peer: InetAddress?) {
            if (!stopped.get() && peer != null && seen.size < 24 && localPeer(peer)) seen.add(peer.hostAddress!!)
        }
        val listener = object: NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { if (!stopped.get()) queue.offer(info) }
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) {}
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
        }
        val workers = Executors.newFixedThreadPool(4)
        val jobs = mutableListOf<Future<*>>()
        var listening = false
        try {
            runCatching { lock.acquire() }
            listening = runCatching { nsd.discoverServices("_smb._tcp.", NsdManager.PROTOCOL_DNS_SD, listener) }.isSuccess
            val end = SystemClock.elapsedRealtime() + 3200
            jobs += workers.submit {
                val servers=known.filter { it.guest && !it.legacy }.map { it.path.host }+extra
                for (host in servers.distinct().take(24)) {
                    if (stopped.get() || Thread.currentThread().isInterrupted) break
                    runCatching { add(network.getAllByName(host).firstOrNull { localPeer(it) }) }
                }
            }
            jobs += workers.submit {
                // WS-Discovery Computer/Device replies. Never fetch untrusted XAddrs or follow redirects.
                runCatching {
                    DatagramSocket(null).use { sock ->
                        network.bindSocket(sock)
                        sock.bind(InetSocketAddress(source.address, 0))
                        sock.soTimeout = 320
                        val id = UUID.randomUUID().toString()
                        val query = ("""<?xml version="1.0" encoding="UTF-8"?>""" +
                            """<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:a="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:w="http://schemas.xmlsoap.org/ws/2006/02/devprof">""" +
                            "<s:Header><a:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</a:Action><a:MessageID>urn:uuid:$id</a:MessageID>" +
                            "<a:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</a:To></s:Header><s:Body><d:Probe><d:Types>w:Device</d:Types></d:Probe></s:Body></s:Envelope>").toByteArray()
                        val packet = DatagramPacket(query,query.size,InetAddress.getByName("239.255.255.250"),3702)
                        sock.send(packet)
                        var repeated = false
                        val buf = ByteArray(16384)
                        while (!stopped.get() && !Thread.currentThread().isInterrupted && SystemClock.elapsedRealtime() < end) {
                            val d = DatagramPacket(buf, buf.size)
                            try {
                                sock.receive(d)
                                val xml = String(buf,0,d.length,Charsets.UTF_8)
                                if (xml.contains(id) && xml.contains("ProbeMatch") &&
                                    (xml.contains("Computer") || xml.contains("FileService") || xml.contains("NetworkAttachedStorage"))) add(d.address)
                            } catch (_: SocketTimeoutException) {
                                if (!repeated) { sock.send(packet); repeated = true }
                            }
                        }
                    }
                }
            }
            while (SystemClock.elapsedRealtime()<end) {
                if(cm.activeNetwork!=network) throw LanError("Wi-Fi changed. Search again.")
                val item=queue.poll(180,TimeUnit.MILLISECONDS)?:continue
                val latch=CountDownLatch(1)
                runCatching { nsd.resolveService(item, object: NsdManager.ResolveListener{
                    override fun onResolveFailed(info: NsdServiceInfo, code: Int){latch.countDown()}
                    override fun onServiceResolved(info: NsdServiceInfo){
                        try{if(info.port==445)add(info.host)}finally{latch.countDown()}
                    }
                }) }
                latch.await(550,TimeUnit.MILLISECONDS)
            }
            stopped.set(true)
            if(listening){runCatching{nsd.stopServiceDiscovery(listener)};listening=false}
            if(lock.isHeld)lock.release()
            if(!same(context)) throw LanError("Wi-Fi changed. Search again.")
            val tasks = seen.sorted().map { host -> Callable {
                if (!same(context)) return@Callable emptyList<Found>()
                val folders=runCatching { SmbShare(host, "", local, null, null, false, false).use { it.shares() } }.getOrDefault(emptyList())
                if (folders.isEmpty()) listOf(Found(host, null)) else folders.map { Found(host,it) }
            } }
            val results = workers.invokeAll(tasks, 8500, TimeUnit.MILLISECONDS).flatMap {
                runCatching { it.get() }.getOrDefault(emptyList())
            }
            if (!same(context)) throw LanError("Wi-Fi changed. Search again.")
            return results.sortedWith(compareBy<Found> { it.folder == null }.thenBy { it.label.lowercase() })
        } finally {
            stopped.set(true)
            if(listening)runCatching{nsd.stopServiceDiscovery(listener)}
            if(lock.isHeld)lock.release()
            jobs.forEach{it.cancel(true)}
            workers.shutdownNow()
        }
    }
    companion object {
        fun current(context: Context): Lan {
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val net = cm.activeNetwork ?: throw LanError("Connect to Wi-Fi first.")
            val caps=cm.getNetworkCapabilities(net)
            if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)!=true || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN))
                throw LanError("Connect directly to your Wi-Fi network first.")
            val lp = cm.getLinkProperties(net) ?: throw LanError("Waiting for a Wi-Fi address.")
            val source = lp.linkAddresses.firstOrNull { it.address is Inet4Address && !it.address.isLinkLocalAddress }
                ?: throw LanError("This Wi-Fi connection needs an IPv4 address.")
            return Lan(net, source, lp.interfaceName, lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway)
        }
    }
}
internal data class Found(val host:String, val folder:String?) {
    val label get() = if (folder==null) "$host, enter a folder" else "$folder on $host"
}
