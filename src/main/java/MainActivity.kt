package com.alpha.studio

import android.Manifest
import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.*
import android.graphics.BitmapFactory
import android.graphics.Color
import com.pedro.encoder.input.gl.render.filters.`object`.TextObjectFilterRender
import kotlin.math.abs
import android.view.*
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.facebook.*
import com.facebook.login.LoginBehavior
import com.facebook.login.LoginManager
import com.facebook.login.LoginResult
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.gl.render.filters.`object`.ImageObjectFilterRender
import com.pedro.encoder.input.sources.audio.MicrophoneSource
import com.pedro.encoder.input.sources.video.Camera2Source
import com.pedro.encoder.utils.gl.TranslateTo
import com.pedro.library.generic.GenericStream

class MainActivity : ComponentActivity(), ConnectChecker {
    private lateinit var stream: GenericStream
    private lateinit var surface: SurfaceView
    private lateinit var web: WebView
    private lateinit var status: TextView
    private lateinit var liveButton: Button
    private val callbacks = CallbackManager.Factory.create()
    private val handler = Handler(Looper.getMainLooper())
    private var overlay: ImageObjectFilterRender? = null
    private var prepared = false
    private var width = 1280
    private var height = 720
    private var bitrate = 2_500_000
    private var page = 0
    private var textOverlay: TextObjectFilterRender? = null
    private var imageOverlay: ImageObjectFilterRender? = null

    private val pickImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val options = BitmapFactory.Options().apply { inSampleSize = 2 }
            val bitmap = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            if (bitmap != null) {
                val filter = imageOverlay ?: ImageObjectFilterRender().also { imageOverlay = it; stream.getGlInterface().addFilter(it) }
                filter.setImage(bitmap)
                filter.setScale(20f, 20f * bitmap.height / bitmap.width * 16 / 9)
                filter.setPosition(TranslateTo.TOP_RIGHT)
            }
        }
    }

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) preview() else say("Camera ar mic permission din")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        stream = GenericStream(this, this)
        val root = FrameLayout(this)
        surface = SurfaceView(this)
        root.addView(surface)

        // score card page, kept off screen and copied into the video
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = WebViewClient()
            setLayerType(View.LAYER_TYPE_SOFTWARE, null)
            translationX = 10000f
        }
        root.addView(web, FrameLayout.LayoutParams(1280, 240))

        val bar = LinearLayout(this)
        fun button(text: String, action: () -> Unit) = Button(this).apply {
            this.text = text
            setOnClickListener { action() }
            bar.addView(this)
        }
        button("Facebook") { facebookLogin() }
        button("YouTube") { ask("YouTube stream key") { start("rtmps://a.rtmps.youtube.com:443/live2/$it") } }
        button("Quality") { chooseQuality() }
        liveButton = button("Stop") { stop() }
        liveButton.isEnabled = false
        status = TextView(this).apply { setPadding(24, 24, 24, 24); text = "Alpha Studio" }
        root.addView(status)
        root.addView(HorizontalScrollView(this).apply { addView(bar) },
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        val more = Button(this).apply { text = "⋮"; setOnClickListener { menu() } }
        root.addView(more, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))

        val studio = LinearLayout(this).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        fun tool(label: String, action: () -> Unit) = studio.addView(Button(this).apply {
            text = label
            setOnClickListener { action() }
        })
        tool("Media") { pickImage.launch("image/*") }
        tool("Text") { ask("Screen e ki lekha thakbe?") { showText(it) } }
        tool("Widget") { ask("Score card URL") { showScore(it) } }
        tool("Clear") { clearOverlays() }
        root.addView(studio, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        setContentView(root)

        // drag right: My Studio, drag left: full screen only
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                if (abs(vx) < abs(vy)) return false
                page = (page + if (vx > 0) 1 else -1).coerceIn(-1, 1)
                studio.visibility = if (page == 1) View.VISIBLE else View.GONE
                val controls = if (page == 0) View.VISIBLE else View.GONE
                bar.visibility = controls
                more.visibility = controls
                status.visibility = if (page == -1) View.GONE else View.VISIBLE
                return true
            }
        })
        surface.setOnTouchListener { _, event -> gestures.onTouchEvent(event); true }

        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {
                permissions.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
            }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) {
                if (stream.isOnPreview) stream.stopPreview()
            }
        })
    }

    private fun preview() {
        if (!prepared) prepared = stream.prepareVideo(width, height, bitrate) && stream.prepareAudio(44100, true, 128_000)
        if (prepared && !stream.isOnPreview && surface.holder.surface.isValid) stream.startPreview(surface)
    }

    private fun chooseQuality() {
        if (stream.isStreaming) return say("Age live bondho korun")
        val names = arrayOf("720p", "1080p", "1440p (2K)", "2160p (4K)")
        val sizes = arrayOf(Triple(1280, 720, 2_500_000), Triple(1920, 1080, 6_000_000),
            Triple(2560, 1440, 15_000_000), Triple(3840, 2160, 30_000_000))
        AlertDialog.Builder(this).setTitle("Quality").setItems(names) { _, i ->
            if (stream.isOnPreview) stream.stopPreview()
            width = sizes[i].first; height = sizes[i].second; bitrate = sizes[i].third
            prepared = false
            try { preview() } catch (e: Exception) { prepared = false }
            if (prepared) say(names[i]) else say("Ei phone e ${names[i]} hobe na, onno quality nin")
        }.show()
    }

    private fun menu() {
        val camera = stream.videoSource as Camera2Source
        val mic = stream.audioSource as MicrophoneSource
        val items = arrayOf("Flash on/off", "Mic on/off", "Camera switch", "Focus auto (AF)", "Focus lock (MF)")
        AlertDialog.Builder(this).setItems(items) { _, i ->
            when (i) {
                0 -> if (camera.isLanternEnabled()) camera.disableLantern()
                     else try { camera.enableLantern() } catch (e: Exception) { say("Flash nei") }
                1 -> if (mic.isMuted()) { mic.unMute(); say("Mic on") } else { mic.mute(); say("Mic off") }
                2 -> camera.switchCamera()
                3 -> camera.enableAutoFocus()
                4 -> camera.disableAutoFocus()
            }
        }.show()
    }

    private fun showText(value: String) {
        val filter = textOverlay ?: TextObjectFilterRender().also { textOverlay = it; stream.getGlInterface().addFilter(it) }
        filter.setText(value, 48f, Color.WHITE)
        filter.setScale((value.length * 2f).coerceIn(10f, 80f), 10f)
        filter.setPosition(TranslateTo.TOP_LEFT)
    }

    private fun clearOverlays() {
        handler.removeCallbacks(snapshot)
        stream.getGlInterface().clearFilters()
        overlay = null
        textOverlay = null
        imageOverlay = null
    }

    private fun facebookLogin() {
        val manager = LoginManager.getInstance()
        manager.setLoginBehavior(LoginBehavior.WEB_ONLY)
        manager.registerCallback(callbacks, object : FacebookCallback<LoginResult> {
            override fun onSuccess(result: LoginResult) = loadTargets(result.accessToken)
            override fun onCancel() = say("Login cancel")
            override fun onError(error: FacebookException) = say("Login error: ${error.message}")
        })
        manager.logIn(this, callbacks, listOf("publish_video", "pages_show_list", "pages_read_engagement", "pages_manage_posts"))
    }

    private fun loadTargets(token: AccessToken) {
        GraphRequest(token, "me/accounts", Bundle().apply { putString("limit", "100") }, HttpMethod.GET, { response ->
            val names = mutableListOf("My Profile")
            val targets = mutableListOf("me" to token.token)
            val pages = response.getJSONObject()?.optJSONArray("data")
            for (i in 0 until (pages?.length() ?: 0)) {
                val page = pages!!.getJSONObject(i)
                names.add(page.getString("name"))
                targets.add(page.getString("id") to page.getString("access_token"))
            }
            AlertDialog.Builder(this).setTitle("Kothay live korben?")
                .setItems(names.toTypedArray()) { _, i ->
                    ask("Live title") { createLive(targets[i].first, targets[i].second, it) }
                }.show()
        }).executeAsync()
    }

    private fun createLive(id: String, token: String, title: String) {
        val data = Bundle().apply {
            putString("access_token", token)
            putString("status", "LIVE_NOW")
            putString("title", title)
        }
        GraphRequest(null, "$id/live_videos", data, HttpMethod.POST, { response ->
            val url = response.getJSONObject()?.optString("secure_stream_url")
            if (url.isNullOrEmpty()) say("Facebook error: ${response.error?.errorMessage}") else start(url)
        }).executeAsync()
    }

    private fun start(url: String) {
        if (!prepared || stream.isStreaming) return say("Ekhon start kora jabe na")
        stream.startStream(url)
        liveButton.isEnabled = true
    }

    private fun stop() {
        if (stream.isStreaming) stream.stopStream()
        liveButton.isEnabled = false
        say("Live bondho")
    }

    private val snapshot = object : Runnable {
        override fun run() {
            if (web.width > 0) {
                val bitmap = Bitmap.createBitmap(web.width, web.height, Bitmap.Config.ARGB_8888)
                web.draw(Canvas(bitmap))
                overlay?.setImage(bitmap)
            }
            handler.postDelayed(this, 2000)
        }
    }

    private fun showScore(url: String) {
        web.loadUrl(url)
        if (overlay == null) {
            overlay = ImageObjectFilterRender().also {
                stream.getGlInterface().addFilter(it)
                it.setScale(100f, 33f)
                it.setPosition(TranslateTo.BOTTOM)
            }
            handler.post(snapshot)
        }
    }

    private fun ask(title: String, done: (String) -> Unit) {
        val input = EditText(this)
        AlertDialog.Builder(this).setTitle(title).setView(input)
            .setPositiveButton("OK") { _, _ -> input.text.toString().trim().let { if (it.isNotEmpty()) done(it) } }
            .show()
    }

    private fun say(message: String) = runOnUiThread { status.text = message }

    override fun onConnectionStarted(url: String) = say("Connecting...")
    override fun onConnectionSuccess() = say("● LIVE")
    override fun onConnectionFailed(reason: String) { runOnUiThread { stop(); say("Failed: $reason") } }
    override fun onDisconnect() = say("Disconnected")
    override fun onAuthError() = say("Auth error")
    override fun onAuthSuccess() {}

    @Deprecated("Facebook callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        callbacks.onActivityResult(requestCode, resultCode, data)
    }

    override fun onDestroy() {
        handler.removeCallbacks(snapshot)
        stream.release()
        super.onDestroy()
    }
}
