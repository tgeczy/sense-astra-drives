package com.extra.han.astradrives
import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.content.Intent
import android.view.KeyEvent
import dev.emassey0135.braillesense.session.BrailleSenseSession
import dev.emassey0135.braillesense.ui.BrailleSenseUi
import dev.emassey0135.braillesense.ui.Item

internal val deviceProfile: SenseProfile
    get() = SenseProfile.forDevice(Build.MODEL, Build.VERSION.SDK_INT)

// These destinations carry no caller-provided path or command.
abstract class Destination : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Handler(Looper.getMainLooper()).postDelayed({ finish() }, 3500)
    }
    override fun onStop() { super.onStop(); if (!isFinishing) finish() }
}
class OpenAstra : Destination()
class OpenFlash : Destination()
class OpenSD : Destination()
class OpenNetwork : Destination()
class OpenMounted : Destination()

class MainActivity : Activity() {
    private val session by lazy { BrailleSenseSession(this, BuildConfig.VERSION_NAME) }
    private lateinit var ui: BrailleSenseUi
    private lateinit var places: PlacesUi
    private fun go(c: Class<out Activity>) = startActivity(Intent(this,c))
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val profile = try { deviceProfile } catch (_: IllegalArgumentException) {
            android.widget.Toast.makeText(this, "Unsupported BrailleSense firmware", android.widget.Toast.LENGTH_LONG).show()
            finish()
            return
        }
        ui = BrailleSenseUi.on(session)
        ui.onEmpty = ::finish
        places = PlacesUi(this, ui) { go(if (it) OpenMounted::class.java else OpenNetwork::class.java) }
        ui.onUnhandled = places::unhandled
        session.created()
        ui.list("Drives", items = {
            buildList {
                if (profile == SenseProfile.SIX && BuildConfig.SCRATCH) {
                    add(Item("astra", "Astra Disk", open = { go(OpenAstra::class.java) }))
                }
                add(Item("network", "Network places", open = places::show, letter = 'n'))
                if (profile == SenseProfile.SIX) {
                    add(Item("flash", "Flashdisk", open = { go(OpenFlash::class.java) }))
                    val storage = getSystemService(android.os.storage.StorageManager::class.java)
                    if (storage.storageVolumes.any { it.isRemovable && it.state == "mounted" && it.directory?.path == "/storage/0" })
                        add(Item("sd", "SD card", open = { go(OpenSD::class.java) }))
                }
                add(Item("other", "File Manager", open = {
                    try {
                        startActivity(Intent(Intent.ACTION_MAIN).setClassName(profile.fileManager, profile.entryPoint))
                    } catch (_: android.content.ActivityNotFoundException) {
                        ui.announce("The expected File Manager is unavailable.")
                    } catch (_: SecurityException) {
                        ui.announce("File Manager refused to open.")
                    }
                }))
            }
        })
    }

    override fun onResume() {
        super.onResume()
        if (!::places.isInitialized) return
        session.resumed()
        places.resume()
    }

    override fun onPause() {
        if (!::places.isInitialized) { super.onPause(); return }
        // First: whatever else leaving does, the keys and the display are the next app's.
        session.paused()
        places.pause()
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (::places.isInitialized) session.windowFocus(hasFocus)
    }

    override fun onDestroy() {
        if (::places.isInitialized) {
            places.destroy()
            session.destroyed()
        }
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean =
        (::places.isInitialized && session.keyEvent(event)) || super.dispatchKeyEvent(event)
}
