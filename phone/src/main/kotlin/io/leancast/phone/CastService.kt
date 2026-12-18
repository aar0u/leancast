package io.leancast.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.CancellationSignal
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Executors

data class CastQueueContext(
    val albumId: String?,
    val folder: Uri?,
    val after: MediaCursor?,
    val access: MediaAccess,
)

data class CastState(
    val renderer: Renderer? = null,
    val items: List<LocalMedia> = emptyList(),
    val index: Int = 0,
    val queue: CastQueueContext? = null,
    val autoPlay: Boolean = false,
    val active: Boolean = false,
    val playing: Boolean = false,
    val busy: Boolean = false,
    val message: String = "连接电视后，点照片或视频即可投屏",
    val position: String = "0:00:00",
    val duration: String = "0:00:00",
)

class CastService : Service() {
    inner class LocalBinder : Binder() { val service: CastService get() = this@CastService }
    private val binder = LocalBinder()
    private val main = Handler(Looper.getMainLooper())
    private val commands = Executors.newSingleThreadExecutor()
    private lateinit var client: DlnaClient
    private val preferences by lazy { getSharedPreferences("phone", MODE_PRIVATE) }
    private lateinit var wakeLock: PowerManager.WakeLock
    @Volatile private var server: MediaServer? = null
    private val resources = Any()
    private var pollPending = false
    @Volatile private var destroyed = false
    private var stopRequested = false
    private var disconnectRequested = false
    private var generation = 0L
    private var activeUrl: String? = null
    private var remoteState = ""
    private var photoScheduled = false
    @Volatile private var queueQuery: CancellationSignal? = null
    @Volatile var stopping = false
        private set
    @Volatile var state = CastState()
        private set
    var listener: ((CastState) -> Unit)? = null
        set(value) { field = value; value?.invoke(state) }
    private val autoNext = object : Runnable {
        override fun run() {
            if (!state.autoPlay || !state.active || stopping) return
            if (state.busy) main.postDelayed(this, 250) else advanceAuto()
        }
    }
    private val poll = object : Runnable {
        override fun run() {
            if (state.active && !state.busy && !pollPending) {
                pollPending = true
                val version = generation
                commands.execute {
                    try {
                        val renderer = state.renderer ?: return@execute
                        val transport = client.action(renderer, "GetTransportInfo")
                        val position = client.action(renderer, "GetPositionInfo")
                        val transportState = client.value(transport, "CurrentTransportState").orEmpty()
                        val current = client.value(position, "RelTime") ?: "0:00:00"
                        val duration = client.value(position, "TrackDuration") ?: "0:00:00"
                        val track = client.value(position, "TrackURI")
                        main.post {
                            if (destroyed || version != generation || state.busy || !state.active || stopping) return@post
                            remoteState = transportState
                            update(state.copy(playing = transportState == "PLAYING", position = current, duration = duration))
                            if (version != generation || !state.autoPlay || stopping) return@post
                            if (track != activeUrl) {
                                releaseLostSession()
                            } else handleAutoState(transportState, current, duration)
                        }
                    } catch (error: Exception) {
                        main.post {
                            if (destroyed || version != generation || state.busy || !state.active || stopping) return@post
                            if (error is RendererConnectionException) {
                                connectionLost()
                            } else {
                                finishAuto(if (state.autoPlay) "无法读取电视状态，自动播放已关闭，请检查 Wi-Fi"
                                    else "暂时无法读取电视状态，请检查 Wi-Fi")
                            }
                        }
                    } finally {
                        main.post { pollPending = false }
                    }
                }
            }
            main.postDelayed(this, 3000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        client = DlnaClient(this)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LeanCast:VideoServer")
            .apply { setReferenceCounted(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("cast", "局域网投屏", NotificationManager.IMPORTANCE_LOW)
        )
        preferences.getString("control", null)?.let { url ->
            runCatching { CastProtocol.lanUrl(url) }.onSuccess {
                select(Renderer(preferences.getString("device", "电视").orEmpty(), url, CastProtocol.AV_TRANSPORT,
                    descriptionUrl = preferences.getString("description", null)))
            }
        }
        main.postDelayed(poll, 3000)
    }

    override fun onBind(intent: Intent): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(1, notification())
        if (intent?.action == "stop") stop()
        return START_NOT_STICKY
    }

    fun select(renderer: Renderer) {
        if (stopping || state.busy) return
        if (server != null) {
            update(state.copy(message = "请先停止当前投屏，再切换电视"))
            return
        }
        preferences.edit().putString("control", renderer.controlUrl).putString("device", renderer.name)
            .putString("description", renderer.descriptionUrl).apply()
        update(state.copy(renderer = renderer, message = "已选择 ${renderer.name}"))
    }

    fun cast(items: List<LocalMedia>, index: Int = 0, queue: CastQueueContext? = null) =
        play(items, index, queue, automatic = false)

    private fun play(items: List<LocalMedia>, index: Int, queue: CastQueueContext?, automatic: Boolean) {
        if (stopping || state.busy || items.isEmpty()) return
        if (index !in items.indices && !(index == items.size && queue?.after != null)) return
        val renderer = state.renderer ?: run {
            update(state.copy(message = "请先选择电视"))
            return
        }
        if (!state.active) startForegroundService(Intent(this, CastService::class.java))
        cancelAutoTimer()
        val version = ++generation
        val previousUrl = activeUrl
        val previousMedia = state.items.getOrNull(state.index)
        remoteState = "TRANSITIONING"
        update(state.copy(busy = true, message = "正在发送到 ${renderer.name}"))
        commands.execute {
            try {
                if (automatic) {
                    val transport = client.action(renderer, "GetTransportInfo")
                    val position = client.action(renderer, "GetPositionInfo")
                    val currentState = client.value(transport, "CurrentTransportState").orEmpty()
                    val currentUrl = client.value(position, "TrackURI")
                    val valid = currentUrl == previousUrl &&
                        (if (previousMedia?.mime?.startsWith("image/") == true) currentState == "PLAYING"
                        else CastProtocol.playbackCompleted(currentState,
                            client.value(position, "RelTime").orEmpty(), client.value(position, "TrackDuration").orEmpty()))
                    if (!valid || !state.autoPlay || stopping) {
                        main.post {
                            if (version != generation || destroyed) return@post
                            if (currentUrl != previousUrl) {
                                releaseLostSession()
                            } else if (state.autoPlay && currentState in listOf("STOPPED", "NO_MEDIA_PRESENT")) {
                                finishAuto("电视已停止或切换媒体，自动播放已关闭")
                            }
                            update(state.copy(busy = false))
                        }
                        return@execute
                    }
                }
                var resolvedItems = items
                var resolvedQueue = queue
                while (index >= resolvedItems.size && resolvedQueue?.after != null) {
                    val context = requireNotNull(resolvedQueue)
                    check(context.folder == null)
                    val signal = CancellationSignal()
                    queueQuery = signal
                    val page = try {
                        MediaCatalog(contentResolver).page(context.access, context.after, signal, context.albumId)
                    } finally {
                        queueQuery = null
                    }
                    check(page.next == null || page.next != context.after) { "媒体分页未推进" }
                    resolvedItems = resolvedItems + page.items
                    resolvedQueue = context.copy(after = page.next)
                }
                if (index !in resolvedItems.indices || automatic && (!state.autoPlay || stopping)) {
                    main.post {
                        if (version != generation || destroyed) return@post
                        if (index !in resolvedItems.indices) finishAuto("已到最后一项，自动播放已结束")
                        update(state.copy(items = resolvedItems, queue = resolvedQueue, busy = false))
                    }
                    return@execute
                }
                if (server == null) {
                    val address = DatagramSocket().use {
                        it.connect(InetAddress.getByName(java.net.URI(renderer.controlUrl).host), 9)
                        it.localAddress
                    }
                    check(address.isSiteLocalAddress) { "请连接与电视相同的 Wi-Fi" }
                    synchronized(resources) {
                        check(!destroyed)
                        server = MediaServer(contentResolver, address)
                    }
                }
                val media = resolvedItems[index]
                val url = server!!.publish(media)
                client.action(renderer, "SetAVTransportURI", mapOf(
                    "CurrentURI" to url,
                    "CurrentURIMetaData" to CastProtocol.metadata(url, media.title, media.mime),
                ))
                client.action(renderer, "Play", mapOf("Speed" to "1"))
                main.post {
                    if (destroyed || version != generation) return@post
                    activeUrl = url
                    update(state.copy(items = resolvedItems, index = index, queue = resolvedQueue,
                        active = true, playing = true, busy = false,
                        message = "正在 ${renderer.name} 上播放", position = "0:00:00", duration = "0:00:00"))
                }
            } catch (error: Exception) {
                server?.close()
                server = null
                main.post {
                    if (destroyed || version != generation) return@post
                    if (error is RendererConnectionException) {
                        connectionLost()
                    } else {
                        cancelAutoTimer()
                        activeUrl = null
                        endForeground()
                        update(state.copy(busy = false, active = false, playing = false, autoPlay = false,
                            message = if (stopping) "已停止投屏" else error.message ?: "投屏失败，请重试"))
                    }
                }
            }
        }
    }

    fun setAutoPlay(enabled: Boolean) {
        cancelAutoTimer()
        val selected = enabled && state.active && !stopping
        if (state.autoPlay != selected) update(state.copy(autoPlay = selected))
    }

    private fun cancelAutoTimer() {
        main.removeCallbacks(autoNext)
        photoScheduled = false
    }

    private fun finishAuto(message: String) {
        cancelAutoTimer()
        update(state.copy(autoPlay = false, message = message))
    }

    private fun releaseLostSession() {
        cancelAutoTimer()
        generation++
        server?.close()
        server = null
        activeUrl = null
        remoteState = "STOPPED"
        endForeground()
        update(state.copy(active = false, playing = false, autoPlay = false,
            message = "电视上的媒体已变化，自动播放已关闭"))
    }

    private fun handleAutoState(transport: String, position: String, duration: String) {
        when (transport) {
            "PLAYING" -> if (state.items.getOrNull(state.index)?.mime?.startsWith("image/") == true && !photoScheduled) {
                photoScheduled = true
                main.postDelayed(autoNext, 5000)
            }
            "PAUSED_PLAYBACK" -> cancelAutoTimer()
            "STOPPED" -> if (state.items.getOrNull(state.index)?.mime?.startsWith("video/") == true &&
                CastProtocol.playbackCompleted(transport, position, duration)) advanceAuto()
                else finishAuto("电视已停止，自动播放已关闭")
            "NO_MEDIA_PRESENT" -> finishAuto("电视已停止，自动播放已关闭")
        }
    }

    private fun advanceAuto() {
        if (!state.autoPlay || !state.active || state.busy || stopping) return
        if (state.index < state.items.lastIndex || state.queue?.after != null) {
            play(state.items, state.index + 1, state.queue, automatic = true)
        } else finishAuto("已到最后一项，自动播放已结束")
    }

    fun toggle() {
        val renderer = state.renderer ?: return
        if (state.busy || server == null) return
        val playing = state.playing
        command {
            client.action(renderer, if (playing) "Pause" else "Play", if (playing) emptyMap() else mapOf("Speed" to "1"))
            main.post { update(state.copy(playing = !playing, message = if (playing) "已暂停" else "正在播放")) }
        }
    }

    private fun forgetRenderer() {
        preferences.edit().remove("control").remove("device").remove("description").apply()
    }

    private fun connectionLost() {
        forgetRenderer()
        cancelAutoTimer()
        generation++
        server?.close()
        server = null
        activeUrl = null
        remoteState = "STOPPED"
        endForeground()
        update(CastState(message = "无法连接电视，请检查网络后重新连接"))
    }

    fun disconnect() {
        forgetRenderer()
        disconnectRequested = true
        stop()
    }

    fun stop() {
        stopping = true
        setAutoPlay(false)
        queueQuery?.cancel()
        if (state.busy) { stopRequested = true; return }
        val renderer = state.renderer
        command {
            try {
                if (renderer != null && server != null) client.action(renderer, "Stop")
            } finally {
                server?.close()
                server = null
                main.post {
                    val disconnect = disconnectRequested
                    disconnectRequested = false
                    update(state.copy(
                        renderer = if (disconnect) null else state.renderer,
                        items = emptyList(), index = 0, queue = null,
                        active = false, playing = false,
                        message = if (disconnect) "已断开电视" else "已停止投屏，本地媒体地址已失效"))
                    endForeground()
                }
            }
        }
    }

    private fun command(block: () -> Unit) {
        update(state.copy(busy = true))
        commands.execute {
            val error = try {
                block()
                null
            } catch (error: Exception) {
                error
            }
            main.post {
                if (destroyed) return@post
                if (error is RendererConnectionException) {
                    stopping = false
                    connectionLost()
                } else {
                    if (!state.active) stopping = false
                    update(state.copy(busy = false,
                        message = if (error == null) state.message else error.message ?: "操作失败，请重试"))
                }
            }
        }
    }

    private fun update(value: CastState) {
        if (destroyed) return
        state = value
        val videoActive = value.active && value.items.getOrNull(value.index)?.mime?.startsWith("video/") == true &&
            remoteState != "STOPPED" && remoteState != "NO_MEDIA_PRESENT"
        if (value.autoPlay || videoActive) {
            if (!wakeLock.isHeld) wakeLock.acquire()
        } else if (wakeLock.isHeld) wakeLock.release()
        listener?.invoke(value)
        if (server != null) getSystemService(NotificationManager::class.java).notify(1, notification())
        if (!value.busy && stopRequested) {
            stopRequested = false
            stop()
        }
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, CastService::class.java).setAction("stop"),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, "cast")
            .setSmallIcon(R.drawable.ic_cast).setContentTitle("LeanCast · ${state.renderer?.name ?: "投屏"}")
            .setContentText(state.items.getOrNull(state.index)?.title ?: "正在准备本地媒体")
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止投屏", stop).build()).build()
    }

    private fun endForeground() {
        if (wakeLock.isHeld) wakeLock.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        synchronized(resources) {
            destroyed = true
            server?.close()
            server = null
        }
        listener = null
        queueQuery?.cancel()
        if (wakeLock.isHeld) wakeLock.release()
        main.removeCallbacksAndMessages(null)
        commands.shutdownNow()
        super.onDestroy()
    }
}
