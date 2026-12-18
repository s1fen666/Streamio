package com.example.telegramplayer

import com.lagradost.cloudstream3.R
import com.lagradost.cloudstream3.utils.PlaybackSleepTimer
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.Gravity
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.NumberPicker
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import org.json.JSONObject
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.lifecycle.lifecycleScope
import androidx.preference.PreferenceManager
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

@androidx.media3.common.util.UnstableApi
class FullscreenPlayerActivity : ComponentActivity() {
    private var player: ExoPlayer? = null
    private lateinit var overlay: FrameLayout
    private lateinit var playButton: TextView
    private var cloudPlayButton: ImageView? = null
    private lateinit var progressIndicator: ProgressBar
    private lateinit var lockBadge: TextView
    private var screenLocked = false
    private lateinit var seekBar: SeekBar
    private lateinit var timeLabel: TextView
    private lateinit var speedButton: TextView
    private lateinit var timerButton: TextView
    private lateinit var titleView: TextView
    private var queueUris = arrayListOf<String>()
    private var queueTitles = arrayListOf<String>()
    private var queueIndex = 0
    private var lastPositionSaveAt = 0L
    private lateinit var videoView: PlayerView
    private lateinit var firstFrameCover: View
    private var speedIndex = 2
    private val speeds = floatArrayOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
    private var sleepTimer: PlaybackSleepTimer? = null
    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() { updateProgress(); if (player?.isPlaying == true) savePlaybackPosition(); handler.postDelayed(this, 500) }
    }
    private val hideTask = Runnable { if (player?.isPlaying == true) hideControls() }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Start in portrait and keep orientation fixed until the user presses Rotate.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.setBackgroundDrawableResource(android.R.color.black)
        window.statusBarColor = 0xFF100B20.toInt()
        window.navigationBarColor = 0xFF100B20.toInt()
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        val uri = intent.data ?: run { finish(); return }
        queueUris = intent.getStringArrayListExtra("queue_uris") ?: arrayListOf()
        queueTitles = intent.getStringArrayListExtra("queue_titles") ?: arrayListOf()
        queueIndex = intent.getIntExtra("queue_index", 0).coerceAtLeast(0)
        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            clipToPadding = true
            clipChildren = true
        }
        // Video may use the full canvas, but interactive controls stay inside
        // the status/navigation bar and display-cutout safe areas.

        videoView = layoutInflater.inflate(R.layout.player_view_texture, root, false) as PlayerView
        // The shared CloudStream controller includes a download-progress card that is not used by Telegram playback.
        // Hide it here so its empty dark card and blue progress line do not cover the video.
        videoView.findViewById<View>(R.id.download_both_header)?.visibility = View.GONE
        videoView.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        videoView.setBackgroundColor(Color.BLACK)
        videoView.setShutterBackgroundColor(Color.BLACK)
        videoView.setKeepContentOnPlayerReset(true)
        // Use the native SurfaceView surface: it avoids TextureView's extra composition layer.
        // Keep the shutter and parent backgrounds black while the decoder initializes.
        val videoGestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (screenLocked) return true
                if (overlay.visibility == View.VISIBLE) hideControls() else showControls()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (screenLocked) return true
                when {
                    e.x < videoView.width / 3f -> seekBy(-10)
                    e.x > videoView.width * 2f / 3f -> seekBy(10)
                    else -> togglePlay()
                }
                return true
            }
        })
        videoView.setOnTouchListener { _, event ->
            if (screenLocked) {
                if (event.action == MotionEvent.ACTION_UP) showUnlockBadge()
                true
            } else {
                videoGestures.onTouchEvent(event)
                false
            }
        }
        root.addView(videoView, FrameLayout.LayoutParams(-1, -1))
        // Mask the SurfaceView while its first Telegram frame is being composed.
        // This prevents a transient white surface from flashing over the video.
        firstFrameCover = View(this).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = false
            isFocusable = false
        }
        root.addView(firstFrameCover, FrameLayout.LayoutParams(-1, -1))
        overlay = FrameLayout(this)

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(18))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xE91A1030.toInt(), 0x00100B20)).apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), 0x554F3A70)
            }
        }
        top.addView(roundIcon("‹", 32f) { finish() },
            LinearLayout.LayoutParams(dp(42), dp(42)).apply { rightMargin = dp(12) })
        val titleBlock = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        val title = intent.getStringExtra("video_title")?.takeIf { it.isNotBlank() } ?: "Зараз відтворюється"
        titleView = label(title, 15f, Color.WHITE, true).apply {
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }
        titleBlock.addView(titleView)
        titleBlock.addView(label("STREAMIO PLAYER", 9f, 0xFFD4C8F5.toInt(), true).apply { setPadding(0, dp(3), 0, 0) })
        top.addView(titleBlock, LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(roundIcon("⋮", 24f) { showMoreOptions() }, LinearLayout.LayoutParams(dp(42), dp(42)))
        overlay.addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP).apply {
            setMargins(dp(10), dp(8), dp(10), 0)
        })

        val center = LinearLayout(this).apply { gravity = Gravity.CENTER }
        center.addView(roundIcon("↶10", 15f) { seekBy(-10) },
            LinearLayout.LayoutParams(dp(58), dp(58)).apply { rightMargin = dp(24) })
        playButton = roundIcon("Ⅱ", 30f) { togglePlay() }
        center.addView(playButton, LinearLayout.LayoutParams(dp(78), dp(78)))
        center.addView(roundIcon("10↷", 15f) { seekBy(10) },
            LinearLayout.LayoutParams(dp(58), dp(58)).apply { leftMargin = dp(24) })
        overlay.addView(center, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))

        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(12))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xF51D1233.toInt(), 0xF5100B20.toInt())).apply {
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), 0x665F478A)
            }
        }
        seekBar = SeekBar(this).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(0xFFB18CFF.toInt())
            thumbTintList = android.content.res.ColorStateList.valueOf(Color.WHITE)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x66FFFFFF)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, user: Boolean) {}
                override fun onStartTrackingTouch(s: SeekBar?) { handler.removeCallbacks(hideTask) }
                override fun onStopTrackingTouch(s: SeekBar?) {
                    val d = player?.duration ?: 0L
                    if (d > 0 && d != C.TIME_UNSET) player?.seekTo(d * (s?.progress ?: 0) / 1000)
                    savePlaybackPosition(true)
                    scheduleHide()
                }
            })
        }
        bottom.addView(seekBar, LinearLayout.LayoutParams(-1, dp(34)))
        val info = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        timeLabel = label("00:00 / 00:00", 11f, Color.WHITE)
        info.addView(timeLabel, LinearLayout.LayoutParams(0, dp(28), 1f))
        info.addView(label("HD", 10f, 0xFFD4C8F5.toInt(), true))
        bottom.addView(info)
        val options = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(12), 0, 0) }
        speedButton = option("1.0×") { chooseSpeed() }
        timerButton = option("Таймер") { chooseSleepTimer() }
        options.addView(speedButton, LinearLayout.LayoutParams(0, dp(42), 1f).apply { rightMargin = dp(8) })
        options.addView(timerButton, LinearLayout.LayoutParams(0, dp(42), 1.1f).apply { rightMargin = dp(8) })
        options.addView(option("Повернути") { toggleOrientation() },
            LinearLayout.LayoutParams(0, dp(42), 1.15f).apply { rightMargin = dp(8) })
        options.addView(option("Кадр") { toggleResize() }, LinearLayout.LayoutParams(0, dp(42), .8f))
        bottom.addView(options)
        // Telegram now uses CloudStream's actual controller layout; keep the legacy overlay hidden.
        top.visibility = View.GONE
        center.visibility = View.GONE
        bottom.visibility = View.GONE
        overlay.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
            setMargins(dp(10), 0, dp(10), dp(10))
        })
        // Position the actual control bars above Android system UI. Applying
        // explicit child margins is reliable with edge-to-edge FrameLayouts.
        ViewCompat.setOnApplyWindowInsetsListener(overlay) { _, insets ->
            val safe = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            (top.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                params.setMargins(dp(10) + safe.left, dp(8) + safe.top, dp(10) + safe.right, 0)
                top.layoutParams = params
            }
            (bottom.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
                params.setMargins(dp(10) + safe.left, 0, dp(10) + safe.right, dp(10) + safe.bottom)
                bottom.layoutParams = params
            }
            insets
        }
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        progressIndicator = ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(0xFFD8C5FF.toInt())
            visibility = View.GONE
            isClickable = false
        }
        root.addView(progressIndicator, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER))
        lockBadge = TextView(this).apply {
            text = "🔓  РОЗБЛОКУВАТИ"
            textSize = 10f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = GradientDrawable().apply {
                setColor(0xE91B1230.toInt())
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), 0x997D5AD0.toInt())
            }
            visibility = View.GONE
            setOnClickListener { toggleScreenLock() }
        }
        root.addView(lockBadge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = dp(22)
        })
        setContentView(root)
        hideSystemBars()
        videoView.setControllerShowTimeoutMs(0)
        videoView.setControllerHideOnTouch(false)
        videoView.showController()
        cloudPlayButton = videoView.findViewById<ImageView>(R.id.player_pause_play)
        cloudPlayButton?.setOnClickListener { togglePlay() }
        speedButton = videoView.findViewById<TextView>(R.id.player_speed_btt) ?: speedButton
        timerButton = videoView.findViewById<TextView>(R.id.player_sleep_timer_btt) ?: timerButton
        sleepTimer = PlaybackSleepTimer(
            this, "telegram",
            onTimerTick = { remaining ->
                timerButton.text = remaining
                videoView.findViewById<TextView>(R.id.player_sleep_timer_btt)?.text = remaining
            },
            onTimerFinished = {
                player?.pause()
                val screenLocked = StreamioScreenLocker.lockNow(this@FullscreenPlayerActivity)
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                timerButton.text = "Таймер"
                videoView.findViewById<TextView>(R.id.player_sleep_timer_btt)?.text = getString(R.string.player_sleep_timer)
                sleepTimer = null
                if (!screenLocked) {
                    showControls()
                    Toast.makeText(this@FullscreenPlayerActivity,
                        "Відео зупинено. Щоб вимикати екран, дозволь Streamio блокувати пристрій у налаштуваннях адміністратора.",
                        Toast.LENGTH_LONG).show()
                }
            }
        ).also { it.restore() }
        titleView = videoView.findViewById<TextView>(R.id.player_video_title) ?: titleView
        titleView.text = intent.getStringExtra("video_title")?.takeIf { it.isNotBlank() } ?: "Зараз відтворюється"
        speedButton.text = "1.0×"
        videoView.findViewById<View>(R.id.player_rew)?.setOnClickListener { seekBy(-10) }
        videoView.findViewById<View>(R.id.player_ffwd)?.setOnClickListener { seekBy(10) }
        videoView.findViewById<View>(R.id.player_lock)?.setOnClickListener { toggleScreenLock() }
        videoView.findViewById<View>(R.id.player_speed_btt)?.setOnClickListener { chooseSpeed() }
        videoView.findViewById<View>(R.id.player_sleep_timer_btt)?.setOnClickListener { chooseSleepTimer() }
        videoView.findViewById<View>(R.id.player_rotate_btt)?.setOnClickListener { toggleOrientation() }
        videoView.findViewById<View>(R.id.player_resize_btt)?.setOnClickListener { toggleResize() }
        videoView.findViewById<View>(R.id.player_tracks_btt)?.setOnClickListener { chooseSubtitleTrack() }
        listOf(
            R.id.player_compressor_btt,
            R.id.player_skip_op,
            R.id.player_skip_episode,
            R.id.player_subtitle_offset_btt
        ).forEach { id -> videoView.findViewById<View>(id)?.visibility = View.GONE }
        videoView.findViewById<View>(R.id.player_rotate_btt)?.visibility = View.VISIBLE
        videoView.findViewById<View>(R.id.player_resize_btt)?.visibility = View.VISIBLE
        videoView.findViewById<View>(R.id.player_speed_btt)?.visibility = View.VISIBLE
        videoView.findViewById<View>(R.id.player_sources_btt)?.apply {
            (this as? TextView)?.text = "⋮"
            setOnClickListener { showMoreOptions() }
        }
        ViewCompat.requestApplyInsets(root)

        val subtitleArray = runCatching {
            org.json.JSONArray(intent.getStringExtra("video_subtitles") ?: "[]")
        }.getOrElse { org.json.JSONArray() }
        val requestHeaders = runCatching {
            val json = JSONObject(intent.getStringExtra("video_headers") ?: "{}")
            buildMap {
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    put(key, json.optString(key))
                }
                for (index in 0 until subtitleArray.length()) {
                    val subtitle = subtitleArray.optJSONObject(index) ?: continue
                    val headers = subtitle.optJSONObject("headers") ?: continue
                    val headerKeys = headers.keys()
                    while (headerKeys.hasNext()) {
                        val key = headerKeys.next()
                        if (!containsKey(key)) put(key, headers.optString(key))
                    }
                }
            }
        }.getOrDefault(emptyMap())
        val httpFactory = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(requestHeaders)
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)
        val mediaSourceFactory = if (intent.getBooleanExtra("offline_media3", false)) {
            DefaultMediaSourceFactory(StreamioMediaDownloads.offlineDataSourceFactory(this))
        } else {
            DefaultMediaSourceFactory(dataSourceFactory)
        }
        val subtitleConfigurations = runCatching {
            buildList {
                for (index in 0 until subtitleArray.length()) {
                    val subtitle = subtitleArray.optJSONObject(index) ?: continue
                    val subtitleUrl = subtitle.optString("url")
                    if (!subtitleUrl.startsWith("https://", true) && !subtitleUrl.startsWith("http://", true)) continue
                    val path = android.net.Uri.parse(subtitleUrl).lastPathSegment.orEmpty().lowercase()
                    val mimeType = when {
                        path.endsWith(".srt") -> MimeTypes.APPLICATION_SUBRIP
                        path.endsWith(".ssa") || path.endsWith(".ass") -> "text/x-ssa"
                        path.endsWith(".ttml") || path.endsWith(".xml") -> MimeTypes.APPLICATION_TTML
                        else -> MimeTypes.TEXT_VTT
                    }
                    add(
                        MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(subtitleUrl))
                            .setMimeType(mimeType)
                            .setLanguage(subtitle.optString("language").ifBlank { "und" })
                            .setSelectionFlags(0)
                            .build()
                    )
                }
            }
        }.getOrDefault(emptyList())

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .build().also { p ->
            videoView.player = p
            p.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    if (firstFrameCover.visibility == View.VISIBLE) {
                        firstFrameCover.animate().alpha(0f).setDuration(140L).withEndAction {
                            firstFrameCover.visibility = View.GONE
                            firstFrameCover.alpha = 1f
                        }.start()
                    }
                }
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    playButton.text = if (isPlaying) "Ⅱ" else "▶"
                    cloudPlayButton?.setImageResource(
                        if (isPlaying) R.drawable.netflix_pause else R.drawable.netflix_play
                    )
                    if (!isPlaying) savePlaybackPosition(true)
                    updatePlaybackIndicator()
                    updatePictureInPictureParams()
                    if (isPlaying) scheduleHide() else showControls()
                }
                override fun onPlayerError(error: PlaybackException) {
                    AlertDialog.Builder(this@FullscreenPlayerActivity)
                        .setTitle("Помилка відтворення")
                        .setMessage("Не вдалося продовжити потік: ${error.errorCodeName}. Можна спробувати підключитися ще раз.")
                        .setNegativeButton("Закрити", null)
                        .setPositiveButton("Повторити") { _, _ ->
                            player?.prepare()
                            player?.play()
                            showControls()
                        }.show()
                    showControls()
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    updatePlaybackIndicator()
                    if (playbackState == Player.STATE_ENDED) playNext()
                }
            })
            if (uri.scheme == "tdstream") {
                p.setMediaSource(ProgressiveMediaSource.Factory(TdStreamDataSource.Factory())
                    .createMediaSource(MediaItem.fromUri(uri)))
            } else {
                val mediaItem = MediaItem.Builder()
                    .setUri(uri)
                    .setSubtitleConfigurations(subtitleConfigurations)
                    .build()
                p.setMediaItem(mediaItem)
            }
            p.prepare()
            val savedPosition = getSharedPreferences("playback_positions", MODE_PRIVATE)
                .getLong("pos_${uri.toString().hashCode()}", 0L)
            if (savedPosition > 5000L) p.seekTo(savedPosition)
            p.playWhenReady = true
        }
        LocalVideoLibrary.record(this, uri.toString(), title, intent.getStringExtra("chat_title") ?: "Telegram")
        handler.post(tick)
        showControls()
        updatePictureInPictureParams()
    }

    private fun seekBy(seconds: Int) {
        player?.let { p ->
            val target = (p.currentPosition + seconds * 1000L).coerceAtLeast(0)
            p.seekTo(if (p.duration > 0 && p.duration != C.TIME_UNSET) target.coerceAtMost(p.duration) else target)
        }
        showControls()
    }
    private fun togglePlay() {
        player?.let { if (it.isPlaying) it.pause() else it.play() }
        showControls()
    }

    private fun updatePlaybackIndicator() {
        val buffering = player?.playbackState == Player.STATE_BUFFERING
        progressIndicator.visibility = if (buffering) View.VISIBLE else View.GONE
        playButton.visibility = if (buffering) View.INVISIBLE else View.VISIBLE
        cloudPlayButton?.visibility = if (buffering) View.INVISIBLE else View.VISIBLE
        if (!buffering) {
            playButton.text = if (player?.isPlaying == true) "Ⅱ" else "▶"
            cloudPlayButton?.setImageResource(if (player?.isPlaying == true) R.drawable.netflix_pause else R.drawable.netflix_play)
        }
    }

    private val hideUnlockBadgeTask = Runnable {
        if (screenLocked) lockBadge.visibility = View.GONE
    }

    private fun showUnlockBadge() {
        if (!screenLocked) return
        handler.removeCallbacks(hideUnlockBadgeTask)
        lockBadge.text = "🔓  РОЗБЛОКУВАТИ"
        lockBadge.visibility = View.VISIBLE
        lockBadge.bringToFront()
        handler.postDelayed(hideUnlockBadgeTask, 2500L)
    }

    private fun toggleScreenLock() {
        screenLocked = !screenLocked
        handler.removeCallbacks(hideUnlockBadgeTask)
        if (screenLocked) {
            savePlaybackPosition(true)
            handler.removeCallbacks(hideTask)
            videoView.hideController()
            overlay.visibility = View.GONE
            overlay.alpha = 1f
            lockBadge.visibility = View.GONE
            Toast.makeText(this, "Керування заблоковано. Торкнися екрана, щоб показати кнопку розблокування.", Toast.LENGTH_SHORT).show()
        } else {
            lockBadge.visibility = View.GONE
            showControls()
            Toast.makeText(this, "Керування розблоковано", Toast.LENGTH_SHORT).show()
        }
    }
    private fun chooseSubtitleTrack() {
        val p = player ?: return
        val groups = p.currentTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT && it.length > 0 }
        if (groups.isEmpty()) {
            Toast.makeText(this, "Для цього відео немає доступних субтитрів.", Toast.LENGTH_SHORT).show()
            return
        }
        data class TrackChoice(val group: androidx.media3.common.Tracks.Group?, val index: Int, val title: String)
        val choices = mutableListOf(TrackChoice(null, -1, "Вимкнути субтитри"))
        groups.forEach { group ->
            for (index in 0 until group.length) {
                val format = group.getTrackFormat(index)
                val language = format.language?.takeIf { it.isNotBlank() } ?: "Невідома мова"
                val label = format.label?.takeIf { it.isNotBlank() }
                choices += TrackChoice(group, index, listOfNotNull(language, label).distinct().joinToString(" · "))
            }
        }
        val selected = choices.indexOfFirst { choice ->
            choice.group?.isTrackSelected(choice.index) == true
        }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Субтитри")
            .setSingleChoiceItems(choices.map { it.title }.toTypedArray(), selected) { dialog, which ->
                val choice = choices[which]
                val builder = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, choice.group == null)
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                if (choice.group != null) {
                    builder.addOverride(
                        androidx.media3.common.TrackSelectionOverride(
                            choice.group.mediaTrackGroup,
                            listOf(choice.index)
                        )
                    )
                }
                p.trackSelectionParameters = builder.build()
                dialog.dismiss()
                Toast.makeText(this, if (choice.group == null) "Субтитри вимкнено" else "Субтитри: ${choice.title}", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Закрити", null)
            .show()
    }

    private fun chooseSpeed() {
        val names = arrayOf("0,5×", "0,75×", "1,0×", "1,25×", "1,5×", "1,75×", "2,0×")
        AlertDialog.Builder(this).setTitle("Швидкість відтворення")
            .setSingleChoiceItems(names, speedIndex) { dialog, which ->
                speedIndex = which
                player?.setPlaybackParameters(PlaybackParameters(speeds[which]))
                speedButton.text = names[which]
                videoView.findViewById<TextView>(R.id.player_speed_btt)?.text = names[which]
                dialog.dismiss()
            }.setNegativeButton("Закрити", null).show()
    }
    private fun toggleOrientation() {
        requestedOrientation = if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        showControls()
    }
    private fun toggleResize() {
        videoView.resizeMode = if (videoView.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_FIT)
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
        Toast.makeText(this, if (videoView.resizeMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
            "Заповнення екрана" else "Вписати відео", Toast.LENGTH_SHORT).show()
    }
    private fun showMoreOptions() {
        val uriText = intent.data?.toString().orEmpty()
        val prefs = getSharedPreferences("player_settings", MODE_PRIVATE)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xFF21143D.toInt(), 0xFF100B20.toInt())).apply {
                cornerRadius = dp(26).toFloat()
                setStroke(dp(1), 0x885F478A.toInt())
            }
        }
        panel.addView(label("ДОДАТКОВІ ФУНКЦІЇ", 11f, 0xFFBFA8FF.toInt(), true))
        panel.addView(label(titleView.text.toString(), 16f, Color.WHITE, true).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(5), 0, dp(14))
        })
        val dialog = AlertDialog.Builder(this).create()
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val items = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(items)
        panel.addView(scroll, LinearLayout.LayoutParams(-1, -2))
        fun item(symbol: String, title: String, subtitle: String, action: () -> Unit) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(13), dp(11), dp(13), dp(11))
                background = GradientDrawable().apply {
                    setColor(0x332F2250)
                    cornerRadius = dp(17).toFloat()
                    setStroke(dp(1), 0x445F478A)
                }
                isClickable = true
                isFocusable = true
                setOnClickListener { dialog.dismiss(); action() }
            }
            val glyph = TextView(this).apply {
                text = symbol
                textSize = 21f
                gravity = Gravity.CENTER
                setTextColor(0xFFE0D2FF.toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0x665F43A0)
                }
            }
            row.addView(glyph, LinearLayout.LayoutParams(dp(42), dp(42)).apply { rightMargin = dp(12) })
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(label(title, 14f, Color.WHITE, true))
            texts.addView(label(subtitle, 11f, 0xFFB9ACD2.toInt()).apply { setPadding(0, dp(3), 0, 0) })
            row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
            items.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        item("▣", "Плаваюче вікно (PIP)", "Продовжити перегляд поверх інших програм") { enterPictureInPicture() }
        item("CC", "Субтитри", "Вибрати доріжку або вимкнути субтитри") { chooseSubtitleTrack() }
        item("🔒", "Заблокувати екран", "Вимкнути випадкові натискання під час перегляду") { toggleScreenLock() }
        val currentUri = intent.data
        val alreadyDownloaded = LocalVideoLibrary.downloads(this).any { it.uri == uriText }
        item("⬇", if (alreadyDownloaded) "Відео завантажено" else "Завантажити відео",
            if (alreadyDownloaded) "Доступне в розділі «Завантажені»" else "Зберегти повний файл для перегляду офлайн") {
            if (!alreadyDownloaded) downloadForOffline(currentUri)
            else Toast.makeText(this, "Відео вже є в «Завантажених»", Toast.LENGTH_SHORT).show()
        }
        item("▤", "Статистика відтворення", "Кодек, роздільність, FPS і буфер") { showPlaybackStats() }
        val isFavorite = LocalVideoLibrary.isFavorite(this, uriText)
        item("★", if (isFavorite) "Видалити з обраного" else "Додати до обраного", "Зберегти відео у твоїй бібліотеці") {
            val added = LocalVideoLibrary.toggleFavorite(this, uriText, titleView.text.toString(),
                intent.getStringExtra("chat_title") ?: "Telegram")
            Toast.makeText(this, if (added) "Додано до обраного" else "Видалено з обраного", Toast.LENGTH_SHORT).show()
        }
        item("ⓘ", "Інформація про відео", "Назва, тривалість і джерело") { showVideoInfo() }
        item("↻", "Почати спочатку", "Перемотати відео на початок") {
            player?.seekTo(0)
            player?.play()
            showControls()
        }
        val autoplay = prefs.getBoolean("autoplay_next", true)
        item("⇥", "Автовідтворення наступного", if (autoplay) "Увімкнено" else "Вимкнено") {
            prefs.edit().putBoolean("autoplay_next", !autoplay).apply()
            Toast.makeText(this, if (!autoplay) "Автовідтворення увімкнено" else "Автовідтворення вимкнено", Toast.LENGTH_SHORT).show()
        }
        val repeat = player?.repeatMode == Player.REPEAT_MODE_ONE
        item("⟲", "Повторювати це відео", if (repeat) "Увімкнено" else "Вимкнено") {
            player?.repeatMode = if (repeat) Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE
            Toast.makeText(this, if (!repeat) "Повтор увімкнено" else "Повтор вимкнено", Toast.LENGTH_SHORT).show()
        }
        val muted = (player?.volume ?: 1f) == 0f
        item("♫", if (muted) "Увімкнути звук" else "Вимкнути звук", "Керування звуком плеєра") {
            player?.volume = if (muted) 1f else 0f
            Toast.makeText(this, if (muted) "Звук увімкнено" else "Звук вимкнено", Toast.LENGTH_SHORT).show()
        }
        item("◷", "Таймер сну", "Зупинити відтворення через заданий час") { chooseSleepTimer() }
        item("×", "Закрити плеєр", "Повернутися до списку відео") { finish() }
        dialog.setView(panel)
        dialog.setOnShowListener {
            dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
            dialog.window?.setLayout(
                (resources.displayMetrics.widthPixels - dp(28)).coerceAtLeast(dp(280)),
                WindowManager.LayoutParams.WRAP_CONTENT
            )
            dialog.window?.setGravity(Gravity.BOTTOM)
            dialog.window?.attributes = dialog.window?.attributes?.apply { dimAmount = 0.62f }
        }
        dialog.show()
    }



    private fun formatDownloadBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 Б"
        val units = arrayOf("Б", "КБ", "МБ", "ГБ", "ТБ")
        var value = bytes.toDouble()
        var unit = 0
        while (value >= 1024.0 && unit < units.lastIndex) {
            value /= 1024.0
            unit++
        }
        return String.format(Locale.getDefault(), "%.1f %s", value, units[unit])
    }

    private fun downloadForOffline(uri: android.net.Uri?) {
        if (uri == null || uri.scheme != "tdstream") {
            Toast.makeText(this, "Це відео вже не є потоком Telegram", Toast.LENGTH_SHORT).show()
            return
        }
        val fileId = uri.lastPathSegment?.toIntOrNull()
        if (fileId == null) {
            Toast.makeText(this, "Некоректний Telegram file ID", Toast.LENGTH_LONG).show()
            return
        }
        val client = TelegramSession.client
        if (client == null) {
            Toast.makeText(this, "Спочатку підключи Telegram", Toast.LENGTH_LONG).show()
            return
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(8))
        }
        val percentView = TextView(this).apply {
            text = "Підготовка завантаження…"
            textSize = 15f
            setTextColor(Color.WHITE)
        }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            max = 1000
            this.progress = 0
        }
        val detailsView = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFFB9ACD2.toInt())
            setPadding(0, dp(10), 0, 0)
        }
        panel.addView(percentView)
        panel.addView(progress, LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(12) })
        panel.addView(detailsView)
        val dialog = AlertDialog.Builder(this)
            .setTitle("Завантаження відео")
            .setView(panel)
            .setNegativeButton("Згорнути", null)
            .create()
        dialog.setCancelable(false)
        dialog.show()

        lifecycleScope.launch {
            try {
                var current = client.send(org.drinkless.tdlib.TdApi.DownloadFile(fileId, 32, 0, 0, false))
                var previousBytes = current.local?.downloadedSize ?: 0L
                var previousAt = android.os.SystemClock.elapsedRealtime()
                var speedBytesPerSecond = 0.0
                val deadline = android.os.SystemClock.elapsedRealtime() + 900_000L

                while (current.local?.isDownloadingCompleted != true) {
                    val local = current.local
                    val downloaded = local?.downloadedSize ?: 0L
                    val total = current.size.takeIf { it > 0L }
                    val now = android.os.SystemClock.elapsedRealtime()
                    val elapsed = (now - previousAt).coerceAtLeast(1L)
                    if (downloaded >= previousBytes) {
                        val instantSpeed = (downloaded - previousBytes) * 1000.0 / elapsed
                        speedBytesPerSecond = if (speedBytesPerSecond == 0.0) instantSpeed
                            else speedBytesPerSecond * 0.65 + instantSpeed * 0.35
                    }
                    previousBytes = downloaded
                    previousAt = now

                    if (total != null) {
                        val percent = ((downloaded * 1000L) / total).coerceIn(0L, 1000L).toInt()
                        progress.isIndeterminate = false
                        progress.progress = percent
                        percentView.text = "Завантажено ${percent / 10.0}%"
                    } else {
                        progress.isIndeterminate = true
                        percentView.text = "Завантаження…"
                    }
                    val speedText = "${formatDownloadBytes(speedBytesPerSecond.toLong())}/с"
                    val remaining = if (total != null && total > downloaded && speedBytesPerSecond > 1.0) {
                        val seconds = ((total - downloaded) / speedBytesPerSecond).toLong()
                        val minutes = seconds / 60
                        val secs = seconds % 60
                        if (minutes > 0) " · залишилось ${minutes} хв ${secs} с" else " · залишилось ${secs} с"
                    } else ""
                    detailsView.text = "${formatDownloadBytes(downloaded)}${total?.let { " / ${formatDownloadBytes(it)}" } ?: ""}\nШвидкість: ${speedText}${remaining}"

                    if (current.local?.isDownloadingCompleted == true) break
                    if (android.os.SystemClock.elapsedRealtime() > deadline) {
                        throw IllegalStateException("Завантаження триває надто довго. Перевір інтернет і спробуй ще раз.")
                    }
                    delay(500)
                    current = client.send(org.drinkless.tdlib.TdApi.GetFile(fileId))
                    if (current.local?.isDownloadingActive != true && current.local?.isDownloadingCompleted != true) {
                        client.send(org.drinkless.tdlib.TdApi.DownloadFile(fileId, 32, 0, 0, false))
                    }
                }

                val completed = client.send(org.drinkless.tdlib.TdApi.GetFile(fileId))
                val source = completed.local?.path?.takeIf { it.isNotBlank() }?.let(::File)
                    ?: throw IllegalStateException("TDLib не повернула локальний файл")
                if (!source.isFile || source.length() <= 0L) throw IllegalStateException("Завантажений файл порожній")
                percentView.text = "Завантаження завершено · збереження у бібліотеку…"
                detailsView.text = formatDownloadBytes(source.length())
                progress.isIndeterminate = true

                val prefs = PreferenceManager.getDefaultSharedPreferences(this@FullscreenPlayerActivity)
                val selectedPath = prefs.getString(getString(R.string.download_path_key), null)
                val extension = source.extension.takeIf { it.isNotBlank() }?.let { ".$it" } ?: ".mp4"
                val baseName = titleView.text.toString()
                    .replace(Regex("[\\\\/:*?\"<>|]"), "_")
                    .trim()
                    .take(100)
                    .ifBlank { "Telegram_video" }
                val fileName = "${baseName}_${fileId}${extension}"
                val savedPath = withContext(Dispatchers.IO) {
                    if (!selectedPath.isNullOrBlank() && selectedPath.startsWith("content://")) {
                        val treeUri = Uri.parse(selectedPath)
                        val directory = DocumentFile.fromTreeUri(this@FullscreenPlayerActivity, treeUri)
                            ?: throw IllegalStateException("Не вдалося відкрити вибрану папку завантажень")
                        if (!directory.canWrite()) throw IllegalStateException("Немає дозволу на запис у вибрану папку")
                        directory.findFile(fileName)?.delete()
                        val mime = android.webkit.MimeTypeMap.getSingleton()
                            .getMimeTypeFromExtension(extension.removePrefix(".")) ?: "video/mp4"
                        val target = directory.createFile(mime, fileName)
                            ?: throw IllegalStateException("Не вдалося створити файл у вибраній папці")
                        val output = contentResolver.openOutputStream(target.uri, "w")
                            ?: throw IllegalStateException("Не вдалося відкрити файл для запису")
                        source.inputStream().use { input -> output.use { input.copyTo(it) } }
                        target.uri.toString()
                    } else {
                        val folder = if (!selectedPath.isNullOrBlank()) {
                            File(selectedPath)
                        } else {
                            File(filesDir, "offline")
                        }
                        if (!folder.exists() && !folder.mkdirs()) {
                            throw IllegalStateException("Не вдалося створити папку завантажень")
                        }
                        if (!folder.isDirectory || !folder.canWrite()) {
                            throw IllegalStateException("Немає доступу до вибраної папки завантажень")
                        }
                        val destination = File(folder, fileName)
                        source.copyTo(destination, overwrite = true)
                        destination.absolutePath
                    }
                }
                LocalVideoLibrary.addDownload(this@FullscreenPlayerActivity, uri.toString(),
                    savedPath, titleView.text.toString(),
                    intent.getStringExtra("chat_title") ?: "Telegram")
                dialog.dismiss()
                Toast.makeText(this@FullscreenPlayerActivity, "Збережено для офлайн-перегляду", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                dialog.dismiss()
                Toast.makeText(this@FullscreenPlayerActivity,
                    "Не вдалося завантажити: ${e.message ?: "помилка TDLib"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showPlaybackStats() {
        val p = player ?: return
        val video = p.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.length > 0 }
            ?.getTrackFormat(0)
        val audio = p.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }
            ?.getTrackFormat(0)
        val resolution = if (video != null && video.width > 0 && video.height > 0) "${video.width} × ${video.height}" else "Невідомо"
        val fps = video?.frameRate?.takeIf { it > 0f }?.let { String.format(Locale.US, "%.1f FPS", it) } ?: "Невідомо"
        val codec = video?.codecs ?: video?.sampleMimeType ?: "Невідомо"
        val bitrate = video?.bitrate?.takeIf { it > 0 }?.let { String.format(Locale.US, "%.2f Мбіт/с", it / 1_000_000.0) } ?: "Автоматично / невідомо"
        val audioCodec = audio?.codecs ?: audio?.sampleMimeType ?: "Невідомо"
        val buffer = String.format(Locale.US, "%.1f с", p.totalBufferedDuration / 1000.0)
        val state = when (p.playbackState) {
            Player.STATE_BUFFERING -> "Буферизація"
            Player.STATE_READY -> if (p.isPlaying) "Відтворюється" else "Пауза"
            Player.STATE_ENDED -> "Завершено"
            else -> "Очікування"
        }
        AlertDialog.Builder(this)
            .setTitle("Статистика відтворення")
            .setMessage("Стан: $state\nРоздільність: $resolution\nКадрова частота: $fps\nВідеокодек: $codec\nБітрейт відео: $bitrate\nАудіокодек: $audioCodec\nБуфер: $buffer\nЗавантаження: ${if (p.isLoading) "так" else "ні"}")
            .setPositiveButton("Оновити") { _, _ -> showPlaybackStats() }
            .setNegativeButton("Закрити", null)
            .show()
    }

    private fun playNext() {
        val p = player ?: return
        val enabled = getSharedPreferences("player_settings", MODE_PRIVATE).getBoolean("autoplay_next", true)
        val next = queueIndex + 1
        if (!enabled || next !in queueUris.indices) {
            Toast.makeText(this, if (enabled) "Черга завершена" else "Автовідтворення вимкнено", Toast.LENGTH_SHORT).show()
            return
        }
        queueIndex = next
        val nextUri = android.net.Uri.parse(queueUris[next])
        val nextTitle = queueTitles.getOrNull(next) ?: "Наступне відео"
        titleView.text = nextTitle
        intent.data = nextUri
        intent.putExtra("video_title", nextTitle)
        val item = MediaItem.fromUri(nextUri)
        if (nextUri.scheme == "tdstream") {
            p.setMediaSource(ProgressiveMediaSource.Factory(TdStreamDataSource.Factory()).createMediaSource(item))
        } else {
            p.setMediaItem(item)
        }
        p.prepare()
        p.playWhenReady = true
        LocalVideoLibrary.record(this, nextUri.toString(), nextTitle, intent.getStringExtra("chat_title") ?: "Telegram")
        showControls()
    }

    private fun savePlaybackPosition(force: Boolean = false) {
        val uri = intent.data?.toString() ?: return
        val p = player ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - lastPositionSaveAt < 2500L) return
        lastPositionSaveAt = now
        if (p.duration > 0L && p.duration != C.TIME_UNSET && p.currentPosition >= p.duration - 1500L) {
            getSharedPreferences("playback_positions", MODE_PRIVATE).edit()
                .remove("pos_${uri.hashCode()}").apply()
            return
        }
        if (p.currentPosition > 0L) {
            getSharedPreferences("playback_positions", MODE_PRIVATE).edit()
                .putLong("pos_${uri.hashCode()}", p.currentPosition).apply()
        }
    }

    private fun showVideoInfo() {
        val p = player
        val title = intent.getStringExtra("video_title")?.takeIf { it.isNotBlank() } ?: "Відео"
        val duration = p?.duration?.takeIf { it > 0 && it != C.TIME_UNSET }?.let { clock(it) } ?: "Невідомо"
        val source = if (intent.data?.scheme == "tdstream") "Потік Telegram" else "Локальний файл / зовнішнє джерело"
        val details = "Назва: $title\nТривалість: $duration\nДжерело: $source"
        AlertDialog.Builder(this)
            .setTitle("Інформація про відео")
            .setMessage(details)
            .setPositiveButton("Гаразд", null)
            .show()
    }
    private fun chooseSleepTimer() {
        val picker = NumberPicker(this).apply {
            minValue = 1
            maxValue = 600
            value = 30
            wrapSelectorWheel = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), 0)
            addView(label(
                "Після завершення таймера відео зупиниться, а екран заблокується. Android попросить дозвіл адміністратора пристрою.",
                13f, 0xFFD4C8F5.toInt()
            ))
            addView(picker, LinearLayout.LayoutParams(-1, dp(148)))
            addView(label("ХВИЛИН", 11f, 0xFFB7A7D8.toInt(), true).apply {
                gravity = Gravity.CENTER
            })
        }
        AlertDialog.Builder(this)
            .setTitle("Таймер сну")
            .setView(content)
            .setNegativeButton("Скасувати", null)
            .setNeutralButton("Вимкнути таймер") { _, _ ->
                sleepTimer?.cancel()
                sleepTimer = null
                timerButton.text = "Таймер"
                videoView.findViewById<TextView>(R.id.player_sleep_timer_btt)?.text = getString(R.string.player_sleep_timer)
            }
            .setPositiveButton("Запустити") { _, _ -> startSleepTimer(picker.value) }
            .show()
    }

    private fun startSleepTimer(minutes: Int) {
        if (minutes <= 0) return
        StreamioScreenLocker.requestAdmin(this)
        sleepTimer?.cancel()
        timerButton.text = String.format(Locale.US, "%02d:00", minutes)
        videoView.findViewById<TextView>(R.id.player_sleep_timer_btt)?.text = timerButton.text
        sleepTimer = PlaybackSleepTimer(
            this, "telegram",
            onTimerTick = { remaining ->
                timerButton.text = remaining
                videoView.findViewById<TextView>(R.id.player_sleep_timer_btt)?.text = remaining
            },
            onTimerFinished = {
                player?.pause()
                val screenLocked = StreamioScreenLocker.lockNow(this@FullscreenPlayerActivity)
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                timerButton.text = "Таймер"
                videoView.findViewById<TextView>(R.id.player_sleep_timer_btt)?.text = getString(R.string.player_sleep_timer)
                sleepTimer = null
                if (!screenLocked) {
                    showControls()
                    Toast.makeText(
                        this@FullscreenPlayerActivity,
                        "Відео зупинено. Щоб вимикати екран, дозволь Streamio блокувати пристрій у налаштуваннях адміністратора.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        ).also { it.start(minutes) }
    }
    private fun updateProgress() {
        val p = player ?: return
        val d = p.duration
        if (d > 0 && d != C.TIME_UNSET && !seekBar.isPressed)
            seekBar.progress = (p.currentPosition * 1000 / d).toInt().coerceIn(0, 1000)
        timeLabel.text = clock(p.currentPosition) + " / " +
            if (d > 0 && d != C.TIME_UNSET) clock(d) else "LIVE"
    }
    private fun clock(ms: Long): String {
        val s = (ms.coerceAtLeast(0) / 1000).toInt()
        return String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
    }
    private fun showControls() {
        if (screenLocked) {
            videoView.hideController()
            overlay.visibility = View.GONE
            return
        }
        videoView.showController()
        overlay.visibility = View.VISIBLE
        overlay.animate().cancel()
        overlay.alpha = 1f
        scheduleHide()
    }
    private fun hideControls() {
        videoView.hideController()
        overlay.animate().alpha(0f).setDuration(220).withEndAction { overlay.visibility = View.GONE }.start()
    }
    private fun scheduleHide() {
        handler.removeCallbacks(hideTask)
        if (player?.isPlaying == true) handler.postDelayed(hideTask, 4000)
    }
    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color); gravity = Gravity.CENTER_VERTICAL
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }
    private fun roundIcon(value: String, size: Float, click: () -> Unit) = TextView(this).apply {
        text = value; textSize = size; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(if (value == "Ⅱ" || value == "▶") 0xFF8152E8.toInt() else 0xCC21183A.toInt())
            setStroke(dp(1), 0x66C7AFFF)
        }
        setOnClickListener { click() }
    }
    private fun option(value: String, click: () -> Unit) = TextView(this).apply {
        text = value; textSize = 12f; gravity = Gravity.CENTER; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
        background = GradientDrawable().apply {
            setColor(0xCC21183A.toInt())
            cornerRadius = dp(14).toFloat()
            setStroke(dp(1), 0x665F478A)
        }
        setOnClickListener { click() }
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun updatePictureInPictureParams() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) return
        val builder = android.app.PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9))
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(player?.isPlaying == true)
            builder.setSeamlessResizeEnabled(true)
        }
        setPictureInPictureParams(builder.build())
    }

    private fun enterPictureInPicture() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O) {
            Toast.makeText(this, "PIP потребує Android 8.0 або новішої версії", Toast.LENGTH_LONG).show()
            return
        }
        try {
            updatePictureInPictureParams()
            enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        } catch (_: IllegalStateException) {
            Toast.makeText(this, "Не вдалося відкрити плаваюче вікно", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && player?.isPlaying == true) enterPictureInPicture()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            handler.removeCallbacks(hideTask)
            overlay.visibility = View.GONE
            videoView.hideController()
        } else if (::overlay.isInitialized) showControls()
    }
    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !isInPictureInPictureMode) hideSystemBars()
    }

    override fun onResume() {
        super.onResume()
        if (!isInPictureInPictureMode) hideSystemBars()
    }
    override fun onPause() { savePlaybackPosition(true); super.onPause() }
    override fun onStop() { savePlaybackPosition(true); super.onStop() }
    override fun onDestroy() {
        savePlaybackPosition(true)
        handler.removeCallbacksAndMessages(null); sleepTimer?.pause(); player?.release(); player = null
        super.onDestroy()
    }
}

class ScreenLockAdminReceiver : android.app.admin.DeviceAdminReceiver()
