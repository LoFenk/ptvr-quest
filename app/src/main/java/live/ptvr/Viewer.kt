package live.ptvr

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.Surface
import android.view.View
import android.widget.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.meta.spatial.core.*
import com.meta.spatial.runtime.ReferenceSpace
import com.meta.spatial.runtime.SessionState
import com.meta.spatial.runtime.StereoMode
import com.meta.spatial.toolkit.*
import com.meta.spatial.vr.VRFeature
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

class Viewer : AppSystemActivity() {
    companion object {
        init { System.loadLibrary("ptvr") }
        private val running = AtomicBoolean(false)
    }

    private external fun serve(root: String): String
    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private val surfaces = mutableMapOf<Int, Surface>()
    private val panels = mutableMapOf<Int, Entity>()
    private var menu: Entity? = null
    private var player: ExoPlayer? = null
    private var root: View? = null
    private var generation = 0
    private var selected: Int? = null
    private var ready = false
    private var busy = false
    private var active = false
    private var lastList = ""
    private var selection = ""

    override fun registerFeatures(): List<SpatialFeature> = listOf(VRFeature(this))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startNode()
    }

    private fun startNode() {
        val dir = filesDir.absolutePath
        if (running.compareAndSet(false, true)) {
            Thread({
                try {
                    val error = serve(dir)
                    if (error.isNotBlank()) handler.post { if (!isDestroyed) status(error) }
                } finally { running.set(false) }
            }, "ptvr-node").start()
        }
    }

    private fun call(body: JSONObject): JSONObject {
        val api = JSONObject(File(filesDir, "api.json").readText())
        val conn = URL("http://127.0.0.1:${api.getInt("port")}/api")
            .openConnection(Proxy.NO_PROXY) as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 1500
            conn.readTimeout = 3000
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Authorization", "Bearer " + api.getString("token"))
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val input = if (conn.responseCode == 200) conn.inputStream else conn.errorStream
            val result = JSONObject(input.bufferedReader().use { it.readText() })
            if (result.has("error")) error(result.getString("error"))
            return result
        } finally { conn.disconnect() }
    }

    private fun send(op: JSONObject, done: (JSONObject) -> Unit = {}) {
        if (io.isShutdown) return
        io.execute {
            val result = runCatching { call(op) }
            handler.post {
                if (!isDestroyed) result.fold(done) { status(it.message ?: "Connection lost") }
            }
        }
    }

    private fun status(text: String) { root?.findViewById<TextView>(R.id.status)?.text = text }

    private fun surface(id: Int, hemisphere: Boolean, stereo: Boolean = false) =
        VideoSurfacePanelRegistration(id,
            surfaceConsumer = { _, surface ->
                surfaces[id] = surface
                if (selected == id) player?.setVideoSurface(surface)
            },
            settingsCreator = {
                MediaPanelSettings(
                    shape = when {
                        id == R.id.flat -> QuadShapeOptions(width = 2.4f, height = 1.35f)
                        hemisphere -> Equirect180ShapeOptions(radius = 60f)
                        else -> Equirect360ShapeOptions(radius = 60f)
                    },
                    display = if (id == R.id.flat) PixelDisplayOptions(width = 1920, height = 1080)
                              else PixelDisplayOptions(width = 3840, height = 1920),
                    rendering = MediaPanelRenderOptions(
                        stereoMode = if (stereo) StereoMode.LeftRight else StereoMode.None,
                        zIndex = -1
                    )
                )
            }
        )

    override fun registerPanels(): List<PanelRegistration> = listOf(
        surface(R.id.flat, false), surface(R.id.sphere, false), surface(R.id.hemi, true), surface(R.id.stereo, true, true),
        LayoutXMLPanelRegistration(R.id.menu, layoutIdCreator = { R.layout.menu },
            settingsCreator = {
                UIPanelSettings(shape = QuadShapeOptions(width = 1.8f, height = 1.14f),
                    display = DpDisplayOptions(width = 900f, height = 570f))
            },
            panelSetupWithRootView = { view, _, _ ->
                root = view
                view.findViewById<Button>(R.id.connect).setOnClickListener {
                    val address = view.findViewById<EditText>(R.id.peer).text.toString().trim()
                    send(JSONObject().put("op", "add").put("addr", address)) { status("Connecting…") }
                }
                view.findViewById<Button>(R.id.search).setOnClickListener {
                    selection = view.findViewById<EditText>(R.id.query).text.toString()
                    lastList = ""
                    refresh()
                }
                view.findViewById<Button>(R.id.stop).setOnClickListener { stopVideo() }
                handler.removeCallbacks(poll)
                handler.post(poll)
            })
    )

    private val poll = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            // A previous activity may still be finishing its asynchronous shutdown.
            if (active && ready && selected == null) {
                if (!running.get()) startNode()
                refresh()
            }
            handler.postDelayed(this, 3500)
        }
    }

    private fun refresh() {
        if (busy || io.isShutdown) return
        busy = true
        val q = selection
        io.execute {
            val result = runCatching {
                val stats = call(JSONObject().put("op", "status"))
                val rows = call(JSONObject().put("op", "search").put("q", q)).getJSONArray("streams")
                stats to rows
            }
            handler.post {
                busy = false
                val view = root ?: return@post
                if (selected != null || !active || q != selection) return@post
                result.fold({ (stats, rows) ->
                    val count = stats.getJSONArray("peers").length()
                    val credit = stats.getLong("credit_bytes") / 1_000_000_000.0
                    view.findViewById<TextView>(R.id.wallet).text = getString(R.string.headset, stats.getString("wallet"))
                    status(getString(R.string.live_status, count, rows.length(), credit))
                    val signature = (0 until rows.length()).map {
                        val item = rows.getJSONObject(it)
                        item.optString("id") + (item.optInt("segments") >= 3) + item.optBoolean("lan")
                    }.joinToString()
                    if (lastList == signature && signature.isNotEmpty()) return@post
                    lastList = signature
                    val list = view.findViewById<LinearLayout>(R.id.results)
                    list.removeAllViews()
                    for (i in 0 until rows.length()) {
                        val row = rows.getJSONObject(i)
                        list.addView(Button(view.context).apply {
                            isAllCaps = false
                            val owner = row.getString("nickname") + " · " + row.getString("publisher").takeLast(8)
                            val projection = row.getInt("projection")
                            val format = if (projection == 0) "2D"
                                else context.getString(R.string.video_format, projection, row.getString("layout"))
                            isEnabled = row.optInt("segments") >= 3
                            val local = row.optBoolean("lan")
                            val state = when {
                                !isEnabled -> R.string.buffering
                                local -> R.string.lan
                                else -> R.string.internet
                            }
                            text = context.getString(R.string.stream_row, context.getString(state),
                                format, row.getString("title"), owner, row.getString("description"),
                                row.getJSONArray("tags").join(" "))
                            setOnClickListener { watch(row.getString("id"), local) }
                        })
                    }
                }) { status("Node starting or unavailable. Retrying…") }
            }
        }
    }

    override fun onSceneReady() {
        super.onSceneReady()
        scene.setReferenceSpace(ReferenceSpace.LOCAL_FLOOR)
        menu = Entity.create(Panel(R.id.menu), Transform(Pose(Vector3(0f, 1.45f, 1.65f))), Visible(true))
        ready = true
    }

    private fun watch(id: String, local: Boolean) {
        if (!active || selected != null) return
        val request = ++generation
        send(JSONObject().put("op","watch").put("id",id).put("max", if (local) 0 else 1_000_000_000)) { info ->
            if (request != generation || !active) return@send
            val panel = when {
                info.getInt("projection") == 0 -> R.id.flat
                info.getInt("projection") == 360 -> R.id.sphere
                info.getString("layout") == "sbs-lr" -> R.id.stereo
                else -> R.id.hemi
            }
            selected = panel
            if (!panels.containsKey(panel)) {
                val pose = if (panel == R.id.flat) Transform(Pose(Vector3(0f, 1.45f, 2.0f))) else Transform()
                panels[panel] = Entity.create(Panel(panel), pose, Visible(true))
            }
            panels[panel]?.setComponent(Visible(true))
            menu?.setComponent(Visible(false))
            player?.release()
            player = ExoPlayer.Builder(this).build().apply {
                addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        if (generation == request) {
                            stopVideo()
                            status("Stream ended, unavailable or out of credit")
                        }
                    }
                })
                surfaces[panel]?.let { setVideoSurface(it) }
                setMediaItem(MediaItem.fromUri(info.getString("playlist")))
                prepare()
                play()
            }
        }
    }

    private fun stopVideo() {
        generation++
        player?.release()
        player = null
        selected?.let { panels[it]?.setComponent(Visible(false)) }
        selected = null
        menu?.setComponent(Visible(true))
        send(JSONObject().put("op","close"))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (selected != null && keyCode in listOf(KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B)) {
            stopVideo()
            return true
        }
        return super.onKeyDown(keyCode,event)
    }

    override fun onSessionStateChanged(state: SessionState) {
        super.onSessionStateChanged(state)
        if (state == SessionState.VISIBLE && selected != null) handler.post { stopVideo() }
    }

    override fun onResume() {
        super.onResume()
        active = true
        if (!running.get()) startNode()
    }

    override fun onPause() {
        active = false
        stopVideo()
        super.onPause()
    }

    override fun onDestroy() {
        active = false
        generation++
        handler.removeCallbacks(poll)
        player?.release()
        root = null
        io.execute { runCatching { call(JSONObject().put("op","shutdown")) } }
        io.shutdown()
        super.onDestroy()
    }
}
