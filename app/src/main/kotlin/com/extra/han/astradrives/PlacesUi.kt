package com.extra.han.astradrives

import android.app.Activity
import android.util.Log
import dev.emassey0135.braillesense.input.Key
import dev.emassey0135.braillesense.reading.ControlRole
import dev.emassey0135.braillesense.ui.*
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

internal class PlacesUi(
    activity: Activity,
    private val ui: BrailleSenseUi,
    private val open: (Boolean) -> Unit,
) {
    private val context = activity.applicationContext
    private val store = Places(context)
    private val pool = Executors.newFixedThreadPool(2)
    private var places = emptyList<Place>()
    private var network: Screen? = null
    private var resumed = false
    private var pending: (() -> Unit)? = null
    private var destroyed = false
    private var connecting: Screen? = null
    private val current get() = Mounts.connection
    private val selected get() = (ui.frame as? ListFrame)?.current?.key
    private val connectedId get() = current?.place?.id
    private val listener: (String?) -> Unit = { status(it) }
    fun resume() {
        resumed = true
        Mounts.listener = listener
        Mounts.trigger = { open(false) }
        val notice = Mounts.lastNotice
        Mounts.lastNotice = null
        status(notice)
        val run = pending
        pending = null
        run?.invoke()
    }
    fun pause() {
        resumed = false
        if (Mounts.listener === listener) { Mounts.listener = null; Mounts.trigger = null }
    }
    fun destroy() {
        destroyed = true
        pause()
        pending = null
        pool.shutdownNow()
    }
    private fun status(message: String?) {
        ui.batch {
            if (current == null || current?.mounted == true) {
                connecting?.let { ui.close(it) }
                connecting = null
            }
            if (ui.top === network && network != null) ui.refresh()
            if (message != null) ui.announce(message)
        }
    }
    private fun button(id:String, name:String, letter:Char?=null, action:()->Unit) =
        Item(id,name,open=action,role=ControlRole.BUTTON,letter=letter)
    private fun help() {
        val lines = listOfNotNull(
            if (deviceProfile == SenseProfile.SEVEN)
                "BrailleSense 7 preview. Press Enter on AstraNetwork, or find it under Flashdisk in File Manager."
            else null,
            "Space 1 and Space 4 move through saved places. Enter opens a place.",
            "Tab, F3 or Space 4 5 moves to Discover shares, Add, and the other buttons.",
            "Discover shares checks local announcements and saved guest servers. Add quiet servers under Discovery servers.",
            "Enter I opens actions on a saved place. Space D removes its shortcut.",
            "For guest folders leave Anonymous access checked. Space toggles a check box. Tab moves between fields.",
            "Enter a server name or an address followed by slash and the share name. You can include a subfolder.",
            "Use computer braille for exact punctuation or passwords. Password entry has no speech echo.",
            "Allow changes enables writing. Only enable it for a trusted writable share.",
            "File Manager can write when changes are allowed. Media Player, Notepad and Word Processor have read only access.",
            "To edit a document, copy it to Flashdisk, edit the copy, then use File Manager to copy it back.",
            "One share can be connected at a time. Reopen Astra Drives and choose Disconnect when finished.",
            "Mounts stop with Wi-Fi loss or restart. A saved name never starts a connection by itself.",
            "SMB 1 is for trusted older guest servers and is read only. Start with SMB 2 or 3.",
        )
        ui.list("Network places help", { lines.mapIndexed { i,text -> Item("line$i",text) } })
    }
    fun unhandled(key: Key) {
        if (key==Key.Help && ui.top===network && network!=null) { help();return }
        if (ui.top!==network || network==null || (key!=Key.Tab && key!=Key.ShiftTab)) return
        val ids=buildList {
            places.firstOrNull()?.let { add(it.id) }
            add("discover"); add("add")
            if (current!=null) add("disconnect")
            if (places.isNotEmpty()) add("manage")
            add("servers")
            add("help")
        }
        val index=ids.indexOf(selected).coerceAtLeast(0)
        ui.land(ids[Math.floorMod(index + if(key==Key.Tab)1 else -1,ids.size)])
    }
    fun show() {
        try { places = store.all() }
        catch (_: Exception) { ui.announce("Could not read saved places. No changes made.");return }
        network=ui.list("Network places", items = { rows() }, actions = {
            buildList {
                add(Action("Discover shares",'d') { discover() })
                add(Action("Add network place",'a',true) { edit() })
                if(current!=null) add(Action("Disconnect",'x') { disconnect() })
                if(places.isNotEmpty())add(Action("Manage places",'m') { manage() })
                add(Action("Discovery servers",'s') { servers() })
                add(Action("Help",'h') { help() })
            }
        })
    }
    private fun rows():List<Item> = buildList {
        for(p in places) {
            val active=p.id==connectedId
            val state=if(!active)"" else if(current?.mounted==true)"Connected" else "Connecting"
            add(Item(p.id,p.name,detail=state,open={connect(p)},delete={removePlace(p)},actions=buildList {
                add(Action("Open",'o'){connect(p)})
                if(active)add(Action("Disconnect",'x'){disconnect()})
                add(Action("Details",'i'){details(p)})
                add(Action("Edit",'e',true){edit(old=p)})
                add(Action("Remove",'r',true){removePlace(p)})
            }))
        }
        add(button("discover","Discover shares",'d') { discover() })
        add(button("add","Add network place",'a') { edit() })
        if(current!=null)add(button("disconnect","Disconnect "+current!!.place.name,'x'){disconnect()})
        if(places.isNotEmpty())add(button("manage","Manage places",'m'){manage()})
        add(button("servers","Discovery servers",'s'){servers()})
        add(button("help","Network help",'h'){help()})
    }
    private fun servers() {
        fun update(names:List<String>,message:String) {
            ui.launch {
                if(work("Saving servers",false) {store.setServers(names);true}==true) {
                    ui.land()
                    ui.announce(message)
                }
            }
        }
        ui.list("Discovery servers",items={
            val hosts=store.servers()
            val defaults=places.filter {it.guest&&!it.legacy}.map {it.path.host}.distinct().sorted()
            buildList {
                add(button("new","Add server",'a') {
                    if(hosts.size+defaults.size>=24)ui.announce("Remove a server before adding another.")
                    else ui.askLine("Server name or IPv4 address") { value ->
                        val host=value?.trim()?.lowercase() ?: return@askLine
                        when {
                            !SharePath.validHost(host)->ui.announce("Enter only the server name or address.")
                            host in defaults || host in hosts ->ui.announce("Already included in discovery.")
                            else->update(hosts+host,"Server added. Run Discover shares to find folders.")
                        }
                    }
                })
                for(host in hosts) {
                    val forget:()->Unit={
                        ui.confirm("Forget discovery server $host?") {
                            if(it)update(hosts-host,"Server removed. Saved places are unchanged.")
                        }
                    }
                    add(Item("extra:$host",host,detail="Enter to forget",open=forget,delete=forget))
                }
                for(host in defaults-hosts.toSet()) {
                    add(Item("saved:$host",host,detail="From guest places",open={
                        ui.announce("Included while a guest place uses this server.")
                    }))
                }
                add(button("search","Discover shares",'d') {
                    ui.top?.let { ui.close(it) }
                    discover()
                })
            }
        })
    }
    private fun manage() {
        ui.choose("Choose a place",places.map { it.name }) { at ->
            val place = places.getOrNull(at ?: -1) ?: return@choose
            ui.choose("Manage "+place.name,listOf("Details","Edit","Remove")) {
                when(it) {0->details(place);1->edit(old=place);2->removePlace(place)}
            }
        }
    }
    private fun details(p:Place) {
        ui.list(p.name, {
            listOf(Item("host","Server "+p.path.host),Item("folder","Folder "+p.path.folder),
                Item("login",p.access),Item("version",if(p.legacy)"Legacy SMB 1" else "SMB 2 or 3"),
                Item("auto","Manual connection only"))
        })
    }
    private fun disconnect() {
        val conn=current ?: return
        if (conn.mounted && conn.place.writable) {
            ui.confirm("Finish copying files before disconnecting. Disconnect now?") {
                if(it)Mounts.stop("Disconnected.")
            }
        } else Mounts.stop("Disconnected.")
    }
    private fun editable(p:Place?):Boolean {
        if (p!=null && p.id==connectedId) {
            ui.announce("Disconnect this place first.")
            return false
        }
        return true
    }
    private fun removePlace(p: Place) {
        if (!editable(p)) return
        ui.launch {
            if (!ui.confirm("Remove "+p.name+" from saved places? Files on the server stay where they are.")) return@launch
            val keep=places.filterNot { it.id==p.id }
            if (work("Removing place",false) { store.save(keep);true }==true) {
                places=keep
                ui.land()
                ui.announce("Place removed.")
            }
        }
    }

    /** Cancellable work. A hidden or dismissed screen must never launch a new dialog or mount. */
    private suspend fun <T:Any> work(title:String,cancel:Boolean=true,task:()->T):T? =
        suspendCoroutine { done ->
            var finished=false
            var job:Future<*>?=null
            lateinit var screen:Screen
            fun finish(answer:T?,message:String?=null) {
                if (finished || destroyed) return
                finished=true
                ui.batch {
                    ui.close(screen)
                    if(message!=null)ui.announce(message)
                    done.resume(answer)
                }
            }
            fun stop() {
                if(cancel && !finished){job?.cancel(true);finish(null,"Cancelled.")}
            }
            screen=object: Screen(){
                override val title=title
                override fun frame():Frame=object:Frame("work"+System.identityHashCode(this)){
                    override val rendered=Rendered(if(cancel)"Enter or Escape to cancel" else "Please wait")
                    override fun key(key:Key):Boolean {
                        if(key==Key.Enter||key==Key.Escape)stop()
                        return key!=Key.Exit
                    }
                }
                override fun back():Boolean {stop();return true}
            }
            ui.push(screen)
            job=pool.submit {
                val result=runCatching{task()}
                Mounts.main.post {
                    if (destroyed || finished) return@post
                    val showResult={
                        if (ui.top===screen) {
                            val error=result.exceptionOrNull()
                            val note=when(error){
                                null -> null
                                is LanError -> error.note
                                is java.security.GeneralSecurityException -> "Saved sign-in unavailable. Edit this place and sign in again."
                                is java.io.IOException -> SmbShare.message(error)
                                else -> "Could not finish. Check the settings and try again."
                            }
                            if(error!=null)Log.w("AstraDrives","Place operation failed ("+error.javaClass.simpleName+")")
                            finish(result.getOrNull(),note)
                        }
                    }
                    if(resumed)showResult() else pending=showResult
                }
            }
        }

    private fun discover() {
        ui.launch {
            val known=places
            val found=work("Searching for shares") {Lan.current(context).discover(context,known,store.servers())} ?: return@launch
            Log.i("AstraDrives","Discovery completed. Shares "+found.count { it.folder!=null }+", other servers "+found.count { it.folder==null })
            val count=found.count { it.folder!=null }
            val title=when(count){0->"No advertised shares. Try a network folder.";1->"One share found";else->"$count shares found"}
            lateinit var results:Screen
            results=ui.list(title,items = {
                buildList {
                    found.forEachIndexed { i,item ->
                        val saved=places.firstOrNull { it.path.host==item.host && it.path.folder.equals(item.folder,true) }
                        add(Item("result$i",item.label,detail=if(saved==null)"" else "Saved as "+saved.name,open={
                            ui.close(results)
                            if(saved!=null){ui.land(saved.id);connect(saved)}
                            else edit(suggested=item)
                        }))
                    }
                    add(button("manual","Enter network folder") { ui.close(results); edit() })
                }
            })
        }
    }
    private suspend fun login(canSave:Boolean):Pair<Login,Boolean>? {
        val fields=buildList {
            add(Field.Line("user","User name",hint="Include domain if needed"))
            add(Field.Line("password","Password",secret=true))
            if(canSave)add(Field.Check("save","Remember sign-in",false))
        }
        val values=ui.form("Sign in",fields) ?: return null
        val user=values.text("user").trim()
        if(user.isBlank() || user.length>256 || user.any { it.isISOControl() }) {
            ui.announce("Enter a user name or choose anonymous access.");return null
        }
        return Login(user,values.text("password")) to (canSave && values.checked("save"))
    }
    private fun edit(old:Place?=null,suggested:Found?=null) {
        if(!editable(old))return
        ui.launch {
            val initial=old?.path?.toString() ?: suggested?.let { if(it.folder==null)it.host else it.host+"/"+it.folder } ?: ""
            val values=ui.form(if(old==null)"New network place" else "Edit place",listOf(
                Field.Line("path","Server or network folder",initial,hint="Enter server slash share"),
                Field.Check("guest","Anonymous access",old?.guest ?: true),
                Field.Check("write","Allow changes",old?.writable ?: false),
                Field.Check("legacy","Legacy SMB 1, guest read only",old?.legacy ?: false),
            )) ?: return@launch
            val guest=values.checked("guest")
            val write=values.checked("write")
            val legacy=values.checked("legacy")
            if(legacy && (!guest || write)) {ui.announce("For SMB 1 check anonymous access and turn off changes.");return@launch}
            if(legacy && !ui.confirm("SMB 1 is insecure. Use guest read only on a trusted network?"))return@launch
            val text=values.text("path").trim().replace('\\','/')
            val input=(if(text.startsWith("smb://",true))text.drop(6) else text.removePrefix("//")).trimEnd('/')
            val host=input.substringBefore('/').lowercase()
            if(!SharePath.validHost(host)){ui.announce("Enter a valid server name or IPv4 address.");return@launch}
            val sign=if(guest)null else login(true) ?: return@launch
            var folder=input.substringAfter('/',"")
            if(folder.isEmpty()) {
                val available=work("Looking for folders") {
                    val lan=Lan.current(context)
                    val ip=lan.ip(host)
                    if(!lan.same(context))throw LanError("Wi-Fi changed. Try again.")
                    try { SmbShare(ip,"",lan.local,sign?.first?.user,sign?.first?.password,legacy,false).use { it.shares() } }
                    catch(_:java.io.IOException){ emptyList<String>() }
                } ?: return@launch
                if(available.isNotEmpty()){
                    val result=ui.choose("Network folder",available+"Enter a folder") ?: return@launch
                    folder=available.getOrNull(result).orEmpty()
                }
                if(folder.isEmpty())folder=ui.askLine("Network folder",hint="Share or share slash subfolder") ?: return@launch
            }
            val path=try{SharePath(host,folder)}catch(_:IllegalArgumentException){
                ui.announce("Invalid network folder. Use a share name and optional subfolders.");return@launch
            }
            val default=old?.name ?: path.folder.substringAfterLast('/').take(64)
            val name=ui.askLine("Network place name",initial=default)?.trim() ?: return@launch
            if(name.isEmpty() || name.length>64 || name.any{it.isISOControl()}){ui.announce("Use a name with 1 to 64 characters.");return@launch}
            if(places.any{it.id!=old?.id && it.name.equals(name,true)}){ui.announce("That name is already saved.");return@launch}
            val newPlace=Place(old?.id ?: UUID.randomUUID().toString(),name,path,guest,legacy,write)
            val original=places
            val changed=work("Saving place",false) {
                val saved=if(sign?.second==true)store.remember(newPlace,sign.first) else newPlace
                val list=if(old==null)original+saved else original.map{ if(it.id==saved.id)saved else it }
                store.save(list)
                list
            } ?: return@launch
            places=changed
            ui.land(newPlace.id)
            if(ui.confirm("$name saved. Open now?",true))connect(places.first{it.id==newPlace.id},sign?.first)
        }
    }
    private fun connect(place:Place,supplied:Login?=null) {
        val active=current
        if(active?.place?.id==place.id) {
            if(active.mounted)open(true) else ui.announce("Already connecting.")
            return
        }
        ui.launch {
            if(active!=null){
                if(!ui.confirm("Disconnect "+active.place.name+" and open "+place.name+"?"))return@launch
                Mounts.stop("Disconnected.")
                val ended=work("Disconnecting") {
                    var count=0
                    while(active.worker?.isAlive==true && count++<100)Thread.sleep(60)
                    active.worker?.isAlive!=true
                }
                if(ended!=true || current!=null){ui.announce("Still disconnecting. Try again.");return@launch}
            }
            val credentials=when {
                place.guest -> null
                supplied!=null -> supplied
                place.sealedLogin.isEmpty() -> login(false)?.first ?: return@launch
                else -> {
                    if(!ui.confirm("Use saved sign-in for "+place.path.host+" on this Wi-Fi?",true))return@launch
                    work("Opening saved sign-in"){store.unlock(place)} ?: return@launch
                }
            }
            if(!resumed || current!=null)return@launch
            connecting=object : Screen() {
                override val title="Connecting to "+place.name
                override fun back():Boolean {Mounts.stop("Cancelled.");return true}
                override fun frame():Frame=object:Frame("connecting:"+place.id){
                    override val rendered=Rendered("Cancel connection button")
                    override fun routed(at:Int){Mounts.stop("Cancelled.")}
                    override fun key(key:Key):Boolean {
                        if (key==Key.Enter || key==Key.Escape) Mounts.stop("Cancelled.")
                        if (key==Key.Exit) Mounts.stop("Cancelled.")
                        return key!=Key.Exit
                    }
                }
            }.also(ui::push)
            Mounts.connect(context,place,credentials)
        }
    }
}
