package dev.emassey0135.braillesense.braille

import android.content.Context
import android.util.Base64
import java.io.File
import java.security.MessageDigest

/** Only install the selected tables. A compact build can share Switchboard's table assets. */
internal object AstraTables {
    private lateinit var app: Context
    private lateinit var index: Map<String, List<String>>
    private lateinit var hashes: Map<String, String>
    private lateinit var directory: File
    private val ready = mutableSetOf<String>()
    private var installed = false
    private val shared by lazy {
        runCatching { app.packageManager.getResourcesForApplication("com.extra.han.switchboard").assets }.getOrNull()
    }

    // Both the SDK's translator and installation use this lock. The SDK waits
    // for initial installation BEFORE taking it, so the first line cannot deadlock.
    fun install(context: Context, selected: String) = synchronized(Louis) {
        if (installed) return@synchronized
        app = context.applicationContext
        fun lines(name: String) = app.assets.open(name).bufferedReader().use { it.readLines() }
        index = lines("table-index.txt").associate { it.substringBefore(' ') to it.substringAfter(' ').split(' ') }
        hashes = lines("table-hashes.txt").associate { it.substringBefore(' ') to it.substringAfter(' ') }
        val data = File(app.filesDir, "compact-louis")
        directory = File(data, "liblouis/tables")
        check(directory.isDirectory || directory.mkdirs())
        Louis.setDataPath(data.absolutePath)
        check(ensure("en-us-comp8.ctb"))
        resolve(selected)
        installed = true
    }

    private fun valid(name: String, value: ByteArray): Boolean {
        val digest = MessageDigest.getInstance("SHA-256").digest(value)
        return Base64.encodeToString(digest, Base64.NO_WRAP) == hashes[name]
    }

    private fun ensure(table: String): Boolean {
        if (table in ready) return true
        val files = index[table] ?: return false
        return try {
            for (name in files) {
                val dest = File(directory, name)
                if (dest.isFile && valid(name, dest.readBytes())) continue
                val bytes = try {
                    app.assets.open("bundled/$name").use { it.readBytes() }
                } catch (_: java.io.FileNotFoundException) {
                    shared?.open("louis/liblouis/tables/$name")?.use { it.readBytes() } ?: return false
                }
                if (!valid(name, bytes)) return false
                val temp = File(directory, "$name.tmp")
                temp.writeBytes(bytes)
                check(temp.renameTo(dest))
            }
            ready.add(table)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun resolve(table: String): String {
        if (ensure(table)) return table
        // Computer braille and US English are available in both builds.
        val substitute = if (table.contains("g2")) "en-us-g2.ctb" else "en-us-g1.ctb"
        check(ensure(substitute))
        return substitute
    }
}
