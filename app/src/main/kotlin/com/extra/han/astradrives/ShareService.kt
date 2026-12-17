package com.extra.han.astradrives

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.*
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import android.util.Log
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** All fields on this object belong to the main looper. No credentials ever enter an Intent. */
internal object Mounts {
    val main = Handler(Looper.getMainLooper())
    var connection: Connection? = null
        private set
    var listener: ((String?) -> Unit)? = null
    var trigger: (() -> Unit)? = null
    var lastNotice: String? = null
    fun connect(context: Context, place: Place, login: Login?) {
        if (connection != null) return
        val conn = Connection(place, login)
        connection = conn
        try {
            context.startForegroundService(Intent(context, ShareService::class.java))
            main.postDelayed({
                if (connection === conn && !conn.mounted) stop("Connection timed out. Check Wi-Fi and the drive helper.")
            }, 24000)
        } catch (_: Exception) {
            connection = null
            notice("Could not start the drive service.")
        }
    }
    fun notice(text: String?) {
        if (listener != null) listener?.invoke(text) else if (text != null) lastNotice = text
    }
    fun stop(message: String) {
        val conn = connection ?: return
        if (conn.cancelled.compareAndSet(false,true)) {
            conn.reason = message
            conn.login = null
            conn.socket?.let { socket ->
                runCatching { socket.shutdownOutput() }
                runCatching { socket.shutdownInput() }
            }
            conn.server?.let { runCatching { Os.shutdown(it.fileDescriptor,OsConstants.SHUT_RDWR) } }
            conn.worker?.interrupt()
            if (conn.worker == null) { connection = null; notice(message) }
        }
    }
    fun done(conn: Connection, message: String) {
        if (connection === conn) {
            connection=null
            notice(conn.reason ?: message)
        }
    }
}
internal class Connection(val place: Place, @Volatile var login: Login?) {
    @Volatile var server: LocalServerSocket? = null
    @Volatile var socket: LocalSocket? = null
    var worker: Thread? = null
    val cancelled = AtomicBoolean(false)
    var reason: String? = null
    var mounted = false
    fun active() {
        if(cancelled.get() || Thread.currentThread().isInterrupted) throw IOException("Closed")
    }
}

/** Foreground only during an explicit mount. No boot receiver, wake lock, restart or network retry. */
class ShareService : Service() {
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var current: Connection? = null
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "disconnect") {
            Mounts.stop("Disconnected.")
            if (current == null) stopSelf()
            return START_NOT_STICKY
        }
        val conn = Mounts.connection
        if (conn == null) { stopSelf(); return START_NOT_STICKY }
        if (current!=null) return START_NOT_STICKY
        current=conn
        try {
            notifyState("Connecting to " + conn.place.name)
            val lan=Lan.current(this)
            val cb=object:ConnectivityManager.NetworkCallback() {
                fun changed() {
                    if (Mounts.connection === conn) Mounts.stop("Wi-Fi changed. Network place disconnected.")
                }
                override fun onLost(network: Network) { if (network==lan.network) changed() }
                override fun onAvailable(network: Network) { if (network!=lan.network) changed() }
                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    if (network==lan.network && !lan.same(this@ShareService)) changed()
                }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (network==lan.network && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) changed()
                }
            }
            cm.registerDefaultNetworkCallback(cb,Mounts.main)
            callback=cb
            conn.worker=thread(start=true,name="AstraShare") { work(conn,lan) }
        } catch (e:Exception) { finish(conn,(e as? LanError)?.note ?: "Could not start the network drive.") }
        return START_NOT_STICKY
    }
    private fun notifyState(text: String) {
        val mgr=getSystemService(NotificationManager::class.java)
        val channel="network_places"
        mgr.createNotificationChannel(NotificationChannel(channel,"Network places", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val open=PendingIntent.getActivity(this,1,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(this,2,Intent(this,ShareService::class.java).setAction("disconnect"),PendingIntent.FLAG_IMMUTABLE)
        val notification=Notification.Builder(this,channel).setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Astra Drives").setContentText(text).setOngoing(true).setOnlyAlertOnce(true)
            .setContentIntent(open).setVisibility(Notification.VISIBILITY_PRIVATE)
            .addAction(Notification.Action.Builder(null,"Disconnect",stop).build()).build()
        startForeground(3101,notification)
    }
    private fun work(conn: Connection, lan: Lan) {
        var reason="Network place disconnected."
        var phase="login"
        try {
            conn.active()
            val login=conn.login
            conn.login=null
            val profile = deviceProfile
            val fm = packageManager.getPackageUid(profile.fileManager, 0)
            val player = packageManager.getPackageUid(profile.player, 0)
            val share=lan.connect(applicationContext,conn.place,login)
            NetworkDisk(share, fm, player).use { disk ->
                share.check()
                conn.active()
                if(!lan.same(this))throw LanError("Wi-Fi changed. Try again.")
                phase="helper"
                LocalServerSocket(packageName+".net.v1").use { server ->
                    conn.server=server
                    Mounts.main.post {
                        if (Mounts.connection === conn && !conn.cancelled.get()) {
                            val request=Mounts.trigger
                            if (request==null)Mounts.stop("Open Astra Drives and try again.") else request()
                        }
                    }
                    Os.setsockoptTimeval(server.fileDescriptor,OsConstants.SOL_SOCKET,OsConstants.SO_RCVTIMEO,
                        android.system.StructTimeval.fromMillis(12000))
                    val start=SystemClock.elapsedRealtime()
                    while(SystemClock.elapsedRealtime()-start<12000) {
                        conn.active()
                        val peer=server.accept()
                        if(peer.peerCredentials.uid!=0) {peer.close(); continue}
                        conn.socket=peer
                        peer.use { sock ->
                            conn.active()
                            sock.soTimeout=10000
                            disk.run(sock.inputStream,sock.outputStream) {
                                sock.soTimeout=0
                                phase="mounted"
                                Mounts.main.post {
                                    if (Mounts.connection === conn && !conn.cancelled.get()) {
                                        conn.mounted=true
                                        notifyState(conn.place.name+" connected")
                                        Mounts.notice(null)
                                    }
                                }
                            }
                        }
                        break
                    }
                }
            }
        } catch(e:Throwable) {
            if(e is VirtualMachineError || e is ThreadDeath)throw e
            if(!conn.cancelled.get()) {
                Log.w("AstraDrives","$phase stopped ("+e.javaClass.simpleName+", "+SmbShare.errno(e)+")")
                reason=when {
                    e is LanError -> e.note
                    e is NetworkDisk.MountException && e.reason == -17 -> "AstraNetwork folder is busy. Leave it empty and try again."
                    e is NetworkDisk.MountException && e.reason == -16 -> "Another network folder is closing. Try again."
                    phase=="helper" -> "File Manager could not mount the share. Check the Astra Drives helper."
                    phase=="login" -> SmbShare.message(e)
                    else -> "Network place disconnected. Open it again to reconnect."
                }
            }
        } finally {
            conn.server=null
            conn.socket=null
            Mounts.main.post { finish(conn,reason) }
        }
    }
    private fun finish(conn:Connection, reason:String) {
        if(current!==conn)return
        current=null
        callback?.let{runCatching{cm.unregisterNetworkCallback(it)}}
        callback=null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        Mounts.done(conn,reason)
    }
    override fun onDestroy() {
        current?.let { conn ->
            if (Mounts.connection===conn) Mounts.stop("Network place disconnected.")
            callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
            callback=null
        }
        super.onDestroy()
    }
}
