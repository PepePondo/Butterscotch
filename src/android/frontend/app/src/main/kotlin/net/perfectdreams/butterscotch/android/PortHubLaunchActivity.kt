package net.perfectdreams.butterscotch.android

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.widget.TextView
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.perfectdreams.butterscotch.android.layouts.GamepadElement
import net.perfectdreams.butterscotch.android.layouts.GamepadLayout
import net.perfectdreams.butterscotch.android.layouts.LayoutLibrary
import net.perfectdreams.butterscotch.android.library.GameEntry
import java.io.File
import java.util.UUID
import kotlin.concurrent.thread

/**
 * Started by PortHub (https://github.com/PepePondo/PortHub) with the folder of a GameMaker game it prepared:
 *  - porthub_game_path: folder holding data.win (e.g. /storage/emulated/0/PortHub/Boneraiser Minions)
 *  - porthub_title: name shown in Butterscotch's library (optional)
 *  - porthub_saves_path: save folder (optional; default <game folder>/Saves), kept outside the app so saves
 *    survive a reinstall and Steam Cloud saves PortHub downloads land where the game reads them
 *  - porthub_steam_id: the player's SteamID64 (optional), returned by steam_get_user_steam_id
 *  - porthub_layout: the game's on-screen controls (optional), a JSON list of layout elements as in Butterscotch's
 *    layout files; id, opacity, label and trigger may be left out. Replaces the default layout for this game
 *    (a layout the player picked themselves is kept)
 *  - porthub_pad_mouse: the controller drives the mouse (optional), for games played with the mouse
 *  - porthub_display: the game is told the device's screen size (optional), for games that fit their picture to it
 *  - porthub_pad_keys: the keys and mouse buttons the controller presses (optional), see [PadKeys]
 *
 * The first launch copies the game into Butterscotch's library like a normal import; later launches go straight
 * in, and a changed data.win (game update) is copied again over the same entry.
 */
class PortHubLaunchActivity : Activity() {
    private lateinit var status: TextView
    private var askedForAccess = false
    private var working = false
    private var portrait = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        status = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 18f
            setPadding(48, 48, 48, 48)
        }
        setContentView(status)
    }

    override fun onResume() {
        super.onResume()
        if (working) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager() && !readable()) {
            if (askedForAccess) {
                status.text = "Butterscotch needs All files access to read the game PortHub prepared.\n\nAllow it, then start the game from PortHub again."
                askedForAccess = false
                return
            }
            askedForAccess = true
            status.text = "Allow All files access for Butterscotch, then come back."
            runCatching {
                startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
            }.onFailure { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            return
        }
        val path = intent.getStringExtra(EXTRA_GAME_PATH)
        if (path.isNullOrBlank()) {
            status.text = "No game given. Start this game from PortHub."
            return
        }
        val gameDir = shared(path)
        working = true
        status.text = "Preparing the game…"
        thread(name = "porthub-launch") {
            val result = runCatching { prepare(gameDir).also { id -> portrait = isPortrait(id); runCatching { applyLayout(id, gameDir) }.onFailure { Log.w(TAG, "Couldn't apply PortHub's layout", it) } } }
            runOnUiThread {
                result.onSuccess { id -> launch(id, gameDir) }
                    .onFailure {
                        Log.e(TAG, "Couldn't prepare $gameDir", it)
                        status.text = "Couldn't prepare the game:\n${it.message}"
                        working = false
                    }
            }
        }
    }

    private fun shared(path: String) = File(path).let { if (it.isAbsolute) it else File(Environment.getExternalStorageDirectory(), path) }

    /** The game's folder can be used without All files access, like one in this app's own storage. */
    private fun readable(): Boolean = intent.getStringExtra(EXTRA_GAME_PATH)?.takeIf { it.isNotBlank() }?.let { p ->
        val dir = shared(p)
        dir.canWrite() && GameImporter.WAD_FILENAMES.any { File(dir, it).canRead() }
    } == true

    /** Wide games start sideways: on a phone held upright their sides were cut off. */
    private fun isPortrait(id: UUID): Boolean {
        val library = Libraries.loadGameLibrary(applicationContext)
        val wad = library.findById(id)?.let { library.wadPath(it) } ?: return false
        val prefs = getSharedPreferences("porthub", MODE_PRIVATE)
        val key = "portrait:$id:${wad.length()}:${wad.lastModified()}"
        if (key !in prefs) prefs.edit().putBoolean(key, ParsedDataWin.parseLight(wad.absolutePath)?.use { it.portrait } == true).apply()
        return prefs.getBoolean(key, false)
    }

    /** Returns the library entry id for [gameDir], importing or refreshing it first when needed. */
    private fun prepare(gameDir: File): UUID {
        val wadName = GameImporter.WAD_FILENAMES.firstOrNull { File(gameDir, it).isFile }
            ?: throw IllegalStateException("No data.win in ${gameDir.path}. Run Set up again in PortHub.")
        val wad = File(gameDir, wadName)
        val stamp = "${wad.length()}:${wad.lastModified()}"
        val prefs = getSharedPreferences("porthub", MODE_PRIVATE)
        val key = gameDir.canonicalPath
        val library = Libraries.loadGameLibrary(applicationContext)

        val known = prefs.getString("id:$key", null)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val entry = known?.let { library.findById(it) }
        if (entry != null && prefs.getString("stamp:$key", null) == stamp && library.wadPath(entry).isFile) return entry.id

        val bundle: File
        val staged = if (entry == null) library.beginStaging() else null
        bundle = staged?.bundleDir ?: library.bundleDir(entry!!)
        bundle.deleteRecursively()
        bundle.mkdirs()
        val skip = savesDirFor(gameDir).canonicalFile
        copyFolder(gameDir, bundle, skip)

        val id: UUID
        if (staged != null) {
            val parsed = ParsedDataWin.parseLight(File(bundle, wadName).absolutePath)
            val (name, version) = parsed?.use { dw -> ((dw.displayName ?: dw.name)?.takeIf { it.isNotBlank() }) to dw.wadVersion } ?: (null to -1)
            val title = intent.getStringExtra(EXTRA_TITLE) ?: name ?: gameDir.name
            runOnUiThreadBlocking { library.commit(staged, title, GameEntry.GameType.GameMakerStudio(version, wadName)) }
            id = staged.id
        } else {
            id = entry!!.id
        }
        prefs.edit().putString("id:$key", id.toString()).putString("stamp:$key", stamp).apply()
        return id
    }

    /** Puts PortHub's on-screen controls for this game in the layout library and picks them for the game. */
    private fun applyLayout(id: UUID, gameDir: File) {
        val raw = intent.getStringExtra(EXTRA_LAYOUT)?.takeIf { it.isNotBlank() } ?: return
        val layoutId = UUID.nameUUIDFromBytes("porthub-layout:${gameDir.canonicalPath}".toByteArray())
        val elements = Json.parseToJsonElement(raw).jsonArray.mapIndexed { i, element ->
            val o = element.jsonObject.toMutableMap()
            o.putIfAbsent("id", JsonPrimitive(UUID.nameUUIDFromBytes("$layoutId:$i".toByteArray()).toString()))
            o.putIfAbsent("opacity", JsonPrimitive(1.0))
            if (o["type"]?.jsonPrimitive?.content == "Key") {
                o.putIfAbsent("label", JsonNull)
                o.putIfAbsent("trigger", buildJsonObject { put("type", "Press") })
            }
            JsonObject(o)
        }
        val layout = GamepadLayout(
            id = layoutId,
            fancyName = "PortHub: " + (intent.getStringExtra(EXTRA_TITLE) ?: gameDir.name),
            orientation = GamepadLayout.GamepadTargetOrientation.LANDSCAPE,
            elements = layoutJson.decodeFromJsonElement(ListSerializer(GamepadElement.serializer()), JsonArray(elements)),
        )
        val layouts = Libraries.loadLayoutLibrary(applicationContext)
        val library = Libraries.loadGameLibrary(applicationContext)
        runOnUiThreadBlocking {
            layouts.upsert(layout)
            val entry = library.findById(id)
            if (entry != null && (entry.landscapeLayout == LayoutLibrary.DEFAULT_LANDSCAPE_LAYOUT || entry.landscapeLayout == layoutId))
                library.update(id) { it.copy(landscapeLayout = layoutId) }
        }
    }

    private fun copyFolder(src: File, dest: File, skip: File) {
        dest.mkdirs()
        for (child in src.listFiles() ?: emptyArray()) {
            if (child.canonicalFile == skip) continue
            val target = File(dest, child.name)
            if (child.isDirectory) copyFolder(child, target, skip)
            else {
                runOnUiThread { status.text = "Preparing the game…\n${child.name}" }
                child.copyTo(target, overwrite = true)
            }
        }
    }

    private fun savesDirFor(gameDir: File): File =
        intent.getStringExtra(EXTRA_SAVES_PATH)?.let { p -> File(p).let { if (it.isAbsolute) it else File(Environment.getExternalStorageDirectory(), p) } }
            ?: File(gameDir, "Saves")

    private fun launch(id: UUID, gameDir: File) {
        val saves = savesDirFor(gameDir).apply { mkdirs() }
        // The game already running is brought back as it is; another one is closed first
        val running = GameActivity.current?.takeUnless { it.isFinishing }
        val same = running?.intent?.getStringExtra(GameActivity.EXTRA_GAME_ID) == id.toString()
        if (!same) running?.closeForAnother()
        startActivity(
            Intent(this, GameActivity::class.java)
                .putExtra(GameActivity.EXTRA_GAME_ID, id.toString())
                .putExtra(GameActivity.EXTRA_PORTHUB_SAVES_DIR, saves.absolutePath)
                .apply { steamId(saves)?.let { putExtra(GameActivity.EXTRA_PORTHUB_STEAM_ID, it) } }
                .putExtra(GameActivity.EXTRA_PORTHUB_LANDSCAPE, !portrait)
                .putExtra(GameActivity.EXTRA_PORTHUB_PAD_MOUSE, intent.getBooleanExtra(GameActivity.EXTRA_PORTHUB_PAD_MOUSE, false))
                .putExtra(GameActivity.EXTRA_PORTHUB_DISPLAY, intent.getBooleanExtra(GameActivity.EXTRA_PORTHUB_DISPLAY, false))
                .putExtra(GameActivity.EXTRA_PORTHUB_PAD_KEYS, intent.getStringExtra(GameActivity.EXTRA_PORTHUB_PAD_KEYS))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or if (same) Intent.FLAG_ACTIVITY_SINGLE_TOP else Intent.FLAG_ACTIVITY_CLEAR_TASK)
        )
        finish()
    }

    /** From PortHub; offline, the SteamID64-named folder Steam Cloud saves came in (only when there is just one). */
    private fun steamId(saves: File): String? =
        intent.getStringExtra(EXTRA_STEAM_ID)?.takeIf { it.isNotBlank() }
            ?: saves.listFiles { f -> f.isDirectory && f.name.length == 17 && f.name.startsWith("7656") && f.name.all { it.isDigit() } }
                ?.singleOrNull()?.name

    private fun runOnUiThreadBlocking(block: () -> Unit) {
        val lock = Object()
        var done = false
        var error: Throwable? = null
        runOnUiThread {
            try { block() } catch (t: Throwable) { error = t }
            synchronized(lock) { done = true; lock.notifyAll() }
        }
        synchronized(lock) { while (!done) lock.wait() }
        error?.let { throw it }
    }

    companion object {
        private const val TAG = "PortHubLaunch"
        const val EXTRA_GAME_PATH = "porthub_game_path"
        const val EXTRA_TITLE = "porthub_title"
        const val EXTRA_SAVES_PATH = "porthub_saves_path"
        const val EXTRA_STEAM_ID = "porthub_steam_id"
        const val EXTRA_LAYOUT = "porthub_layout"
        private val layoutJson = Json { ignoreUnknownKeys = true }
    }
}
