package io.leancast.phone

import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.IBinder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.AbsListView
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Switch
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val ink = Color.rgb(28, 35, 46)
    private val muted = Color.rgb(108, 117, 132)
    private val blue = Color.rgb(36, 89, 224)
    private val io = Executors.newFixedThreadPool(2)
    private val preferences by lazy { getSharedPreferences("phone", MODE_PRIVATE) }
    private var service: CastService? = null
    private var bound = false
    private var scanning = false
    private var loading = false
    private var loaded = false
    private var permissionPending = false
    private var access = MediaAccess(false, false, false)
    private var generation = 0
    private var query: CancellationSignal? = null
    private var after: MediaCursor? = null
    private var hasMore = true
    private var items = emptyList<LocalMedia>()
    private var pendingItem: Uri? = null
    private val castHandler = Handler(Looper.getMainLooper())
    private val pendingCast = Runnable { castPending() }
    private var nextCastAt = 0L
    private var folder: Uri? = null
    private var folderName = "文件夹"
    private var albumId: String? = null
    private var showingAlbums = false
    private var albums = emptyList<MediaAlbum>()
    private var mediaPosition = 0
    private var albumBackCallback: android.window.OnBackInvokedCallback? = null
    private lateinit var root: LinearLayout
    private lateinit var folderButton: Button
    private lateinit var device: Button
    private lateinit var status: TextView
    private lateinit var grid: GridView
    private lateinit var adapter: MediaGridAdapter
    private lateinit var empty: LinearLayout
    private lateinit var emptyText: TextView
    private lateinit var accessButton: Button
    private lateinit var controls: LinearLayout
    private lateinit var title: TextView
    private lateinit var autoPlay: Switch
    private lateinit var previous: Button
    private lateinit var pause: Button
    private lateinit var next: Button
    private lateinit var stop: Button

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val connected = (binder as CastService.LocalBinder).service
            service = connected
            var renderer = connected.state.renderer
            connected.listener = {
                if (renderer != null && it.renderer == null) clearPendingCast()
                renderer = it.renderer
                renderState(it)
                pruneFolderGrants()
            }
        }
        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            clearPendingCast()
            renderState(CastState(message = "投屏服务已断开，请重新打开应用"))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        folder = preferences.getString("folderUri", null)?.let(Uri::parse)
            ?.takeIf { it.scheme == "content" && DocumentsContract.isTreeUri(it) }
        folderName = preferences.getString("folderName", "文件夹").orEmpty()
        albumId = preferences.getString("albumId", null)?.takeIf { folder == null }
        buildUi()
        configureWindow()
        if (savedInstanceState?.getBoolean("showingAlbums") == true) showAlbums()
    }

    override fun onStart() {
        super.onStart()
        bound = bindService(Intent(this, CastService::class.java), connection, BIND_AUTO_CREATE)
    }

    override fun onResume() {
        super.onResume()
        if (permissionPending) return
        if (showingAlbums) {
            access = currentAccess()
            if (access.granted) {
                if (!loading) loadAlbums()
            } else showAccessState()
            return
        }
        if (folder != null) {
            if (!loaded && !loading) load(reset = true)
            return
        }
        val updated = currentAccess()
        val changed = updated != access
        access = updated
        if (access.granted) {
            if (!loaded || changed || access.limited) load(reset = true)
        }
        else if (!preferences.getBoolean("mediaAsked", false)) requestMediaAccess()
        else showAccessState()
    }

    override fun onStop() {
        clearPendingCast()
        service?.listener = null
        service = null
        if (bound) unbindService(connection)
        bound = false
        super.onStop()
    }

    override fun onDestroy() {
        generation++
        query?.cancel()
        if (Build.VERSION.SDK_INT >= 33) {
            albumBackCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
        }
        adapter.close()
        io.shutdownNow()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("showingAlbums", showingAlbums)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Framework back callback")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (showingAlbums) closeAlbums() else super.onBackPressed()
    }

    private fun buildUi() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        setContentView(root, android.view.ViewGroup.LayoutParams(-1, -1))
        root.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), 0, dp(4), 0)
            folderButton = button("") { if (showingAlbums) closeAlbums() else showAlbums() }.apply {
                textSize = 17f
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(ink)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            renderFolder()
            addView(folderButton, LinearLayout.LayoutParams(0, dp(48), 1f))
            device = button("连接电视") { discover() }.apply {
                setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_cast, 0, 0, 0)
                compoundDrawablePadding = dp(6)
            }
            renderDevice()
            addView(device, LinearLayout.LayoutParams(-2, dp(48)))
            addView(button("⋮") { menu(it) }.apply { contentDescription = "更多选项" },
                LinearLayout.LayoutParams(dp(48), dp(48)))
        }, LinearLayout.LayoutParams(-1, dp(52)))
        status = label("连接电视后，点照片或视频即可投屏", 12, muted).apply {
            setPadding(dp(16), dp(4), dp(16), dp(8))
            maxLines = 2
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        root.addView(status, LinearLayout.LayoutParams(-1, -2))
        val content = FrameLayout(this).apply { setBackgroundColor(Color.WHITE) }
        root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
        adapter = MediaGridAdapter(this)
        grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(108)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dp(2)
            verticalSpacing = dp(2)
            setPadding(dp(2), 0, dp(2), dp(2))
            clipToPadding = false
            setBackgroundColor(Color.WHITE)
            this.adapter = this@MainActivity.adapter
            setOnItemClickListener { _, _, position, _ ->
                if (showingAlbums) albums.getOrNull(position)?.let { openAlbum(it.id, it.name) }
                else castItem(position)
            }
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit
                override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                    if (!showingAlbums && loaded && total > 0 && first + visible >= total - 18) load(reset = false)
                }
            })
        }
        content.addView(grid, FrameLayout.LayoutParams(-1, -1))
        empty = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        emptyText = label("正在读取媒体库", 15, muted).apply { gravity = Gravity.CENTER }
        empty.addView(emptyText)
        accessButton = button("授权媒体访问") { requestMediaAccess() }
        empty.addView(accessButton, LinearLayout.LayoutParams(-2, dp(48)).apply { topMargin = dp(12) })
        content.addView(empty, FrameLayout.LayoutParams(-1, -1))
        controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(246, 247, 249))
            setPadding(dp(12), dp(8), dp(12), 0)
            visibility = View.GONE
        }
        title = label("", 13, ink).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        controls.addView(LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, -2, 1f))
            autoPlay = Switch(this@MainActivity).apply {
                text = "自动播放"
                textSize = 12f
                minHeight = dp(48)
                setOnCheckedChangeListener { _, checked ->
                    service?.let { if (it.state.autoPlay != checked) it.setAutoPlay(checked) }
                }
            }
            addView(autoPlay, LinearLayout.LayoutParams(-2, dp(48)))
        })
        controls.addView(LinearLayout(this).apply {
            previous = button("上一项") { castAdjacent(-1) }
            pause = button("暂停") { service?.toggle() }
            next = button("下一项") { castAdjacent(1) }
            stop = button("停止") { clearPendingCast(); service?.stop() }
            listOf(previous, pause, next, stop).forEach {
                addView(it, LinearLayout.LayoutParams(0, dp(48), 1f))
            }
        })
        root.addView(controls, LinearLayout.LayoutParams(-1, -2))
    }

    private fun configureWindow() {
        window.setBackgroundDrawable(ColorDrawable(Color.WHITE))
        window.decorView.setBackgroundColor(Color.WHITE)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            root.post {
                window.insetsController?.setSystemBarsAppearance(
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        root.requestApplyInsets()
    }

    private fun currentAccess(): MediaAccess = MediaAccess.resolve(Build.VERSION.SDK_INT,
        MediaAccess.permissions(Build.VERSION.SDK_INT).filter {
            checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
        }.toSet())

    private fun requestMediaAccess() {
        if (permissionPending) return
        val permissions = MediaAccess.permissions(Build.VERSION.SDK_INT)
        val current = currentAccess()
        val asked = preferences.getBoolean("mediaAsked", false)
        if (asked && !current.limited && (current.granted || permissions.all {
                checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED && !shouldShowRequestPermissionRationale(it)
            })) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            return
        }
        preferences.edit().putBoolean("mediaAsked", true).apply()
        permissionPending = true
        requestPermissions(permissions, 10)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 10) {
            permissionPending = false
            access = currentAccess()
            if (showingAlbums) {
                if (access.granted) loadAlbums() else showAccessState()
            } else if (folder != null || access.granted) load(reset = true) else showAccessState()
        }
        if (requestCode == 20 && grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
            status.text = "通知未授权，请回到应用停止投屏"
        }
    }

    private fun showAccessState() {
        query?.cancel()
        generation++
        loading = false
        if (showingAlbums) adapter.submitAlbums(emptyList()) else {
            loaded = false
            items = emptyList()
            clearPendingCast()
            adapter.submit(items)
        }
        grid.visibility = View.GONE
        empty.visibility = View.VISIBLE
        emptyText.text = "允许读取媒体后，这里会直接显示照片和视频。"
        accessButton.visibility = View.VISIBLE
        accessButton.text = "授权媒体访问"
        accessButton.setOnClickListener { requestMediaAccess() }
    }

    private fun load(reset: Boolean) {
        if (showingAlbums || (folder == null && !access.granted) || (loading && !reset) || (!reset && !hasMore)) return
        if (reset) {
            query?.cancel()
            generation++
            after = null
            hasMore = true
            loaded = false
            items = emptyList()
            clearPendingCast()
            adapter.submit(items)
        }
        val version = generation
        val permission = access
        val cursor = after
        val tree = folder
        val selectedAlbum = albumId
        val signal = CancellationSignal()
        query = signal
        loading = true
        if (items.isEmpty()) {
            empty.visibility = View.VISIBLE
            emptyText.text = "正在读取媒体库"
            accessButton.visibility = View.GONE
        }
        io.execute {
            val result = runCatching {
                if (tree == null) null to MediaCatalog(contentResolver).page(permission, cursor, signal, selectedAlbum)
                else DocumentCatalog(contentResolver).read(tree, signal).let { (name, media) ->
                    name to MediaPage(media, null)
                }
            }
            runOnUiThread {
                if (isDestroyed || version != generation) return@runOnUiThread
                loading = false
                loaded = true
                result.fold(onSuccess = { (name, page) ->
                    if (name != null) {
                        folderName = name
                        preferences.edit().putString("folderName", name).apply()
                        renderFolder()
                    }
                    after = page.next
                    hasMore = page.next != null
                    items = if (reset) page.items else items + page.items
                    adapter.submit(items)
                    grid.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
                    empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                    emptyText.text = if (tree != null) "这个文件夹没有可直接读取的照片或视频。\n只显示当前目录，不包含子目录；云端文件请先下载。"
                        else if (access.limited) "当前授权范围内没有照片或视频"
                        else if (selectedAlbum != null) "这个相册没有可读取的照片或视频"
                        else "手机上没有可读取的照片或视频"
                    accessButton.visibility = if (tree != null || access.limited) View.VISIBLE else View.GONE
                    accessButton.text = if (tree != null) "选择其他文件夹" else "管理媒体访问"
                    accessButton.setOnClickListener { if (tree != null) chooseFolder() else requestMediaAccess() }
                    if (reset) grid.setSelection(0)
                    renderState(service?.state ?: CastState())
                    if (items.isEmpty() && hasMore) load(reset = false)
                }, onFailure = {
                    if (signal.isCanceled) return@fold
                    status.text = it.message ?: "无法读取媒体库，请重试"
                    if (items.isEmpty()) {
                        emptyText.text = "无法读取媒体库"
                        accessButton.visibility = View.VISIBLE
                        accessButton.text = if (tree != null) "重新选择文件夹" else "重试"
                        accessButton.setOnClickListener {
                            if (tree != null) chooseFolder() else { access = currentAccess(); load(reset = true) }
                        }
                    }
                })
            }
        }
    }

    private fun configureGrid(albumMode: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) {
            if (albumMode && albumBackCallback == null) {
                albumBackCallback = android.window.OnBackInvokedCallback { closeAlbums() }.also {
                    onBackInvokedDispatcher.registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, it)
                }
            } else if (!albumMode) {
                albumBackCallback?.let { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
                albumBackCallback = null
            }
        }
        grid.numColumns = if (albumMode) 2 else GridView.AUTO_FIT
        grid.horizontalSpacing = dp(if (albumMode) 12 else 2)
        grid.verticalSpacing = dp(if (albumMode) 12 else 2)
        val padding = dp(if (albumMode) 12 else 2)
        grid.setPadding(padding, if (albumMode) padding else 0, padding, padding)
    }

    private fun showAlbums() {
        mediaPosition = grid.firstVisiblePosition
        query?.cancel()
        generation++
        loading = false
        showingAlbums = true
        clearPendingCast()
        configureGrid(true)
        adapter.submitAlbums(emptyList())
        renderFolder()
        access = currentAccess()
        if (access.granted) loadAlbums() else { showAccessState(); requestMediaAccess() }
    }

    private fun loadAlbums() {
        query?.cancel()
        val version = ++generation
        val signal = CancellationSignal()
        query = signal
        loading = true
        grid.visibility = View.GONE
        empty.visibility = View.VISIBLE
        emptyText.text = "正在读取相册"
        accessButton.visibility = View.GONE
        val permission = access
        io.execute {
            val result = runCatching { MediaCatalog(contentResolver).albums(permission, signal) }
            runOnUiThread {
                if (isDestroyed || version != generation) return@runOnUiThread
                loading = false
                result.fold(onSuccess = {
                    albums = it
                    adapter.submitAlbums(it)
                    grid.visibility = View.VISIBLE
                    empty.visibility = View.GONE
                    grid.setSelection(0)
                    renderState(service?.state ?: CastState())
                }, onFailure = {
                    if (signal.isCanceled) return@fold
                    grid.visibility = View.GONE
                    emptyText.text = it.message ?: "无法读取相册，请重试"
                    accessButton.visibility = View.VISIBLE
                    accessButton.text = "重试"
                    accessButton.setOnClickListener {
                        access = currentAccess()
                        if (access.granted) loadAlbums() else requestMediaAccess()
                    }
                })
            }
        }
    }

    private fun closeAlbums() {
        query?.cancel()
        generation++
        loading = false
        showingAlbums = false
        configureGrid(false)
        adapter.submit(items)
        renderFolder()
        access = currentAccess()
        if (folder == null && !access.granted) showAccessState()
        else if (!loaded || items.isEmpty() || (folder == null && access.limited)) load(reset = true)
        else {
            grid.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
            empty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            emptyText.text = "当前目录没有可读取的照片或视频"
            accessButton.visibility = View.GONE
            grid.setSelection(mediaPosition)
            renderState(service?.state ?: CastState())
        }
    }

    private fun openAlbum(id: String?, name: String) {
        folder = null
        albumId = id
        folderName = name
        showingAlbums = false
        preferences.edit().remove("folderUri").putString("albumId", id).putString("folderName", name).apply()
        configureGrid(false)
        renderFolder()
        pruneFolderGrants()
        access = currentAccess()
        if (access.granted) load(reset = true) else showAccessState()
    }

    private fun chooseFolder() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            folder?.let {
                putExtra(DocumentsContract.EXTRA_INITIAL_URI,
                    DocumentsContract.buildDocumentUriUsingTree(it, DocumentsContract.getTreeDocumentId(it)))
            }
        }
        try {
            startActivityForResult(intent, 30)
        } catch (_: android.content.ActivityNotFoundException) {
            status.text = "系统文件夹选择器不可用，请启用系统“文件”应用"
        }
    }

    @Deprecated("Framework activity result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 30 || resultCode != RESULT_OK || data == null) return
        val uri = data.data ?: return
        runCatching {
            require(uri.scheme == "content" && DocumentsContract.isTreeUri(uri)) { "请选择有效的文件夹" }
            val flags = data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
            require(flags != 0) { "未获得文件夹读取权限，请重新选择" }
            contentResolver.takePersistableUriPermission(uri, flags)
        }.onFailure {
            status.text = it.message ?: "无法获得文件夹权限，请选择本地文件夹"
            return
        }
        folder = uri
        albumId = null
        showingAlbums = false
        folderName = "文件夹"
        preferences.edit().remove("albumId").putString("folderUri", uri.toString()).putString("folderName", folderName).apply()
        configureGrid(false)
        renderFolder()
        pruneFolderGrants()
        load(reset = true)
    }

    private fun renderFolder() {
        val name = if (folder == null && albumId == null) "全部媒体" else folderName
        folderButton.text = if (showingAlbums) "‹ 返回" else "$name ▾"
        folderButton.contentDescription = if (showingAlbums) "返回当前媒体" else "选择相册，当前为$name"
    }

    private fun pruneFolderGrants() {
        val current = service?.state ?: return
        if (current.busy) return
        val retained = listOfNotNull(folder, current.items.getOrNull(current.index)?.uri?.takeIf { current.active })
            .filter { DocumentsContract.isTreeUri(it) }
            .map { it.authority to DocumentsContract.getTreeDocumentId(it) }.toSet()
        contentResolver.persistedUriPermissions.filter { DocumentsContract.isTreeUri(it.uri) }.forEach {
            if ((it.uri.authority to DocumentsContract.getTreeDocumentId(it.uri)) !in retained) {
                runCatching { contentResolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
        }
    }

    private fun castItem(position: Int) {
        val item = items.getOrNull(position) ?: return
        pendingItem = item.uri
        adapter.select(item.uri.toString())
        service?.state?.let { renderNavigation(it) }
        if (service?.state?.renderer == null) {
            discover()
            return
        }
        castPending()
    }

    private fun castPending() {
        castHandler.removeCallbacks(pendingCast)
        val connected = service ?: return
        if (connected.stopping) {
            clearPendingCast()
            return
        }
        if (connected.state.renderer == null || connected.state.busy) return
        val index = items.indexOfFirst { it.uri == pendingItem }
        if (index < 0) {
            pendingItem = null
            return
        }
        val now = SystemClock.uptimeMillis()
        val delay = nextCastAt - now
        if (delay > 0) {
            castHandler.postDelayed(pendingCast, delay)
            return
        }
        pendingItem = null
        nextCastAt = now + 150L
        connected.cast(items, index, CastQueueContext(albumId, folder,
            if (folder == null && hasMore) after else null, access))
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !preferences.getBoolean("notificationAsked", false)) {
            preferences.edit().putBoolean("notificationAsked", true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 20)
        }
    }

    private fun clearPendingCast() {
        castHandler.removeCallbacks(pendingCast)
        pendingItem = null
    }

    private fun castAdjacent(delta: Int) {
        val uri = pendingItem ?: service?.state?.let { it.items.getOrNull(it.index)?.uri } ?: return
        val index = items.indexOfFirst { it.uri == uri }
        if (index >= 0 && index + delta in items.indices) castItem(index + delta)
    }

    private fun renderState(state: CastState) {
        if (service?.stopping == true) clearPendingCast()
        renderDevice(state)
        status.text = if (showingAlbums) {
            if (access.limited) "选择相册，仅显示已授权媒体" else "选择相册"
        } else if (!state.active && !state.busy &&
            (state.message == CastState().message || state.message.startsWith("已选择"))) {
            if (folder == null && access.limited) "仅显示已授权媒体；连接电视后点击即可投屏"
            else if (state.renderer != null) "点照片或视频，直接投到 ${state.renderer.name}"
            else "连接电视后，点照片或视频即可投屏"
        } else state.message
        val current = state.items.getOrNull(state.index)
        if (!state.busy || pendingItem != null) {
            adapter.select((pendingItem ?: current?.uri?.takeIf { state.active })?.toString())
        }
        controls.visibility = if (state.active || state.busy) View.VISIBLE else View.GONE
        title.text = if (state.busy) "正在切换…" else current?.title.orEmpty()
        renderNavigation(state)
        pause.isEnabled = state.active && !state.busy && current?.mime?.startsWith("video/") == true
        pause.text = if (state.playing) "暂停" else "继续"
        stop.isEnabled = state.active || state.busy
        autoPlay.isEnabled = state.active && service?.stopping != true
        autoPlay.isChecked = state.autoPlay
        if (!state.busy && state.renderer != null && pendingItem != null) castPending()
        val context = state.queue
        if (!showingAlbums && state.autoPlay && state.active && context != null &&
            context.folder == folder && context.albumId == albumId && current != null &&
            items.none { it.uri == current.uri } && hasMore && !loading) load(reset = false)
    }

    private fun renderNavigation(state: CastState) {
        val uri = pendingItem ?: state.items.getOrNull(state.index)?.uri
        val index = items.indexOfFirst { it.uri == uri }
        previous.isEnabled = state.active && !state.busy && index > 0
        next.isEnabled = state.active && !state.busy && index >= 0 && index < items.lastIndex
    }

    private fun renderDevice(state: CastState = service?.state ?: CastState()) {
        device.text = if (scanning) "查找中…" else state.renderer?.name ?: "连接电视"
        device.isEnabled = !scanning
        device.alpha = if (scanning) 0.5f else 1f
        val color = if (!scanning && state.renderer != null) blue else muted
        device.setTextColor(color)
        device.compoundDrawableTintList = ColorStateList.valueOf(color)
        device.contentDescription = if (scanning) "正在查找电视"
            else state.renderer?.let { "投屏设备：${it.name}，点击更换" } ?: "连接电视"
        device.maxWidth = dp(160)
        device.maxLines = 1
        device.ellipsize = TextUtils.TruncateAt.END
    }

    private fun select(renderer: Renderer) {
        val connected = service ?: return
        connected.select(renderer)
        if (connected.state.renderer == renderer && pendingItem != null) castPending()
    }

    private fun discover() {
        if (scanning) return
        scanning = true
        renderDevice()
        io.execute {
            val result = runCatching { DlnaClient(this).discover() }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                scanning = false
                renderDevice()
                val discovery = result.getOrNull()
                val devices = discovery?.devices.orEmpty()
                val builder = AlertDialog.Builder(this).setTitle("连接电视")
                    .setNeutralButton("输入地址") { _, _ -> manualDevice() }
                    .setNegativeButton("取消") { _, _ -> clearPendingCast(); adapter.select(null) }
                if (discovery == null) {
                    val detail = result.exceptionOrNull()?.localizedMessage
                    builder.setMessage(if (detail.isNullOrBlank()) "扫描失败，请重试。" else "扫描失败：$detail")
                } else if (devices.isEmpty()) {
                    builder.setMessage(
                        "没有找到电视。请确认电视已打开接收端，并与手机连接同一个 Wi-Fi。\n\n" +
                            "收到 UDP 包：${discovery.receivedPackets}\n" +
                            "通过校验的设备地址：${discovery.acceptedLocations}\n" +
                            "成功下载的设备描述：${discovery.downloadedDescriptions}",
                    )
                } else {
                    builder.setItems(devices.map { "${it.name}\n${java.net.URI(it.controlUrl).host}" }.toTypedArray()) { _, index ->
                        select(devices[index])
                    }
                }
                builder.show()
            }
        }
    }

    private fun manualDevice() {
        val renderer = service?.state?.renderer
        val input = EditText(this).apply {
            hint = "192.168.1.20:49152"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            setPadding(dp(24), dp(16), dp(24), dp(16))
            renderer?.descriptionUrl?.let { setText(it) }
        }
        AlertDialog.Builder(this).setTitle("电视地址").setView(input)
            .apply {
                if (renderer != null) {
                    setMessage(if (renderer.descriptionUrl != null) "当前设备：${renderer.name}"
                        else "当前设备：${renderer.name}\n控制地址：${renderer.controlUrl}")
                }
            }
            .setNegativeButton("取消", null).setPositiveButton("连接") { _, _ ->
                val value = input.text.toString().trim()
                status.text = "正在连接电视"
                io.execute {
                    val result = runCatching {
                        val location = (if (value.startsWith("http://")) value else "http://$value")
                            .let { address ->
                                val uri = java.net.URI(address)
                                if (uri.rawPath.isNullOrEmpty() && uri.rawQuery == null && uri.rawFragment == null) {
                                    "$address/desc.xml"
                                } else address
                            }
                        DlnaClient(this).describe(location)
                    }
                    runOnUiThread {
                        if (!isDestroyed) result.fold(onSuccess = { select(it) },
                            onFailure = { status.text = it.message ?: "连接失败，请检查地址" })
                    }
                }
            }.show()
    }

    private fun menu(anchor: View) {
        PopupMenu(this, anchor).apply {
            if (folder != null || albumId != null || showingAlbums) menu.add("全部媒体").setOnMenuItemClickListener {
                openAlbum(null, "全部媒体")
                true
            }
            menu.add("打开其他目录…").setOnMenuItemClickListener { chooseFolder(); true }
            menu.add("刷新媒体库").setOnMenuItemClickListener {
                access = currentAccess()
                if (showingAlbums) {
                    if (access.granted) loadAlbums() else requestMediaAccess()
                } else if (folder != null || access.granted) load(reset = true) else requestMediaAccess()
                true
            }
            menu.add("媒体访问权限").setOnMenuItemClickListener { requestMediaAccess(); true }
            menu.add("电视地址").setOnMenuItemClickListener { manualDevice(); true }
            if (service?.state?.renderer != null) menu.add("断开电视").setOnMenuItemClickListener {
                clearPendingCast()
                service?.disconnect()
                true
            }
            show()
        }
    }

    private fun label(text: String, size: Int, color: Int) = TextView(this).apply {
        this.text = text
        textSize = size.toFloat()
        setTextColor(color)
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun button(text: String, action: (View) -> Unit) = Button(this).apply {
        this.text = text
        textSize = 14f
        isAllCaps = false
        minWidth = 0
        minimumWidth = 0
        minHeight = dp(48)
        setPadding(dp(12), 0, dp(12), 0)
        setTextColor(android.content.res.ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(muted, blue)))
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x222459E0), ColorDrawable(Color.TRANSPARENT), null)
        setOnClickListener { action(it) }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
