package com.camviewtv.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import com.camviewtv.R
import com.camviewtv.data.AppSettings
import com.camviewtv.data.CameraRepository
import com.camviewtv.data.PlaybackSettings
import com.camviewtv.layout.LayoutCatalog
import com.camviewtv.layout.Paging
import com.camviewtv.layout.ScreenLayout
import com.camviewtv.model.Camera
import com.camviewtv.model.camerasForLiveView
import com.camviewtv.player.CameraPlayer
import com.camviewtv.player.QualityMode
import com.camviewtv.security.AppLock

/**
 * The NVR-style live view and the app's home screen.
 *
 * Remote control:
 * - Arrows move between tiles; past the left/right edge they change page, past the top edge they
 *   open the menu.
 * - OK toggles full screen for the focused camera; in full screen left/right switch camera.
 * - Long-press OK opens tile options (move, reconnect, edit, remove from the live view).
 * - Channel up/down (or page up/down) change page; number keys 1-9 open that tile full screen.
 * - Back closes full screen / move mode, then shows the menu; Back again exits.
 *
 * With a PIN set, nothing connects until the PIN is entered (see [AppLock]).
 *
 * Players exist only while the activity is visible and only for cameras on screen, so the app uses
 * nothing in the background (for example when the TV goes to standby).
 */
class LiveActivity : ComponentActivity() {

    private lateinit var repository: CameraRepository
    private lateinit var settings: AppSettings

    private lateinit var grid: TileGridView
    private lateinit var emptyState: View
    private lateinit var emptyTitle: TextView
    private lateinit var emptyBody: TextView
    private lateinit var emptyAddNvr: View
    private lateinit var emptyPrimary: TextView
    private lateinit var emptySecondary: TextView
    private lateinit var menuView: TextView
    private lateinit var menuBar: View
    private lateinit var menuLayout: TextView
    private lateinit var menuQuality: TextView
    private lateinit var menuPage: TextView
    private lateinit var hint: TextView

    private val handler = Handler(Looper.getMainLooper())

    /** The cameras in the live view: those shown, of the groups shown, in group order. */
    private var cameras: List<Camera> = emptyList()
    private var layout: ScreenLayout = LayoutCatalog.DEFAULT
    private var page = 0

    /** Index (in [cameras]) of the camera shown full screen, or -1 for the grid. */
    private var fullScreenIndex = -1

    /** Index of the camera being moved, or -1. */
    private var movingIndex = -1

    /** Tile that had focus when the menu opened, focused again when it closes. */
    private var slotBeforeMenu = 0

    /** Show the menu hint once per launch, when there is something to watch. */
    private var firstStart = false

    /** The menu was opened with Back, so a second Back exits the app. */
    private var menuOpenedByBack = false

    private var playback: PlaybackSettings? = null
    private val players = HashMap<String, CameraPlayer>()

    private val hideMenu = Runnable { setMenuVisible(false) }
    private val hideHint = Runnable { hint.visibility = View.GONE }
    private val tour = object : Runnable {
        override fun run() {
            if (fullScreenIndex < 0 && movingIndex < 0 && !menuBar.isVisible) changePage(+1)
            scheduleTour()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_live)
        // A camera wall should never be interrupted by the screensaver.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        repository = CameraRepository.get(this)
        settings = AppSettings(this)

        grid = findViewById(R.id.grid)
        emptyState = findViewById(R.id.empty_state)
        emptyTitle = findViewById(R.id.empty_title)
        emptyBody = findViewById(R.id.empty_body)
        emptyAddNvr = findViewById(R.id.empty_nvr)
        emptyAddNvr.setOnClickListener { startActivity(Intent(this, NvrEditActivity::class.java)) }
        emptyPrimary = findViewById(R.id.empty_add)
        emptySecondary = findViewById(R.id.empty_settings)
        menuView = findViewById(R.id.menu_view)
        menuBar = findViewById(R.id.menu_bar)
        menuLayout = findViewById(R.id.menu_layout)
        menuQuality = findViewById(R.id.menu_quality)
        menuPage = findViewById(R.id.menu_page)
        hint = findViewById(R.id.hint)

        menuView.setOnClickListener { chooseView() }
        menuLayout.setOnClickListener { chooseLayout() }
        menuQuality.setOnClickListener { chooseQuality() }
        findViewById<View>(R.id.menu_cameras).setOnClickListener { startActivity(Intent(this, CamerasActivity::class.java)) }
        findViewById<View>(R.id.menu_settings).setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = onBack()
        })

        firstStart = savedInstanceState == null
    }

    override fun onStart() {
        super.onStart()
        // The PIN screen is opening on top: connect nothing until the app is unlocked.
        if (AppLock.isLocked(this)) return
        cameras = liveViewCameras()
        val newPlayback = settings.playback()
        if (newPlayback != playback) releaseAllPlayers()
        playback = newPlayback
        layout = LayoutCatalog.byId(settings.layoutId)
        page = Paging.clampPage(settings.page, cameras.size, layout.size)
        if (fullScreenIndex >= cameras.size) fullScreenIndex = -1
        movingIndex = -1
        render(focusSlot = grid.indexOfTile(currentFocus).takeIf { it >= 0 } ?: 0)
        scheduleTour()
        if (firstStart && cameras.isNotEmpty()) showHint(getString(R.string.hint_open_menu))
        firstStart = false
        if (repository.lostPasswords > 0) {
            Toast.makeText(this, resources.getQuantityString(R.plurals.lost_passwords, repository.lostPasswords, repository.lostPasswords), Toast.LENGTH_LONG).show()
        }
    }

    override fun onStop() {
        super.onStop()
        setMenuVisible(false)
        handler.removeCallbacksAndMessages(null)
        grid.tiles().forEach { it.attachPlayer(null) }
        releaseAllPlayers()
    }

    // region Rendering

    private val currentLayout: ScreenLayout get() = if (fullScreenIndex >= 0) LayoutCatalog.SINGLE else layout

    private val firstVisibleIndex: Int
        get() = if (fullScreenIndex >= 0) fullScreenIndex else Paging.firstIndex(page, layout.size)

    private fun pageCount() = Paging.pageCount(cameras.size, layout.size)

    private fun liveViewCameras() = camerasForLiveView(repository.cameras(), repository.groups())

    /** Re-reads which cameras the live view shows, after a change of groups or hidden cameras. */
    private fun reloadCameras(focusSlot: Int = 0) {
        cameras = liveViewCameras()
        fullScreenIndex = -1
        movingIndex = -1
        page = Paging.clampPage(page, cameras.size, layout.size)
        settings.page = page
        render(focusSlot = focusSlot)
    }

    /**
     * Shows the current page (or full-screen camera) and reconciles players with what is on screen:
     * players for cameras that stay visible are kept (so paging back and forth or moving a tile does
     * not reconnect), the rest are released.
     */
    private fun render(focusSlot: Int = 0) {
        val screen = currentLayout
        val playbackSettings = playback ?: return
        emptyState.visibility = if (cameras.isEmpty()) View.VISIBLE else View.GONE
        grid.visibility = if (cameras.isEmpty()) View.GONE else View.VISIBLE
        if (cameras.isEmpty()) bindEmptyState()

        ensureTileCount(if (cameras.isEmpty()) 0 else screen.size)
        grid.screenLayout = screen
        val scaleMode = settings.scaleMode
        val showNames = settings.showNames

        val kept = HashMap<String, CameraPlayer>()
        var startDelay = 0L
        grid.tiles().forEachIndexed { slot, tile ->
            val index = firstVisibleIndex + slot
            val camera = cameras.getOrNull(index)
            tile.scaleMode = scaleMode
            tile.isActivated = index == movingIndex
            tile.showFocusFrame = screen.size > 1
            tile.isFocusable = camera != null
            tile.bind(camera, index + 1, showNames)
            val stream = camera?.resolveStream(playbackSettings.quality.preferredStream(screen.size))
            if (camera == null || stream == null) {
                tile.attachPlayer(null)
                return@forEachIndexed
            }
            val withAudio = playbackSettings.audioInFullScreen && screen.size == 1
            val key = "${camera.id}|$stream|$withAudio"
            var player = players.remove(key)
            if (player != null && player.camera != camera) {
                // The camera was edited: its address or password may have changed.
                tile.attachPlayer(null)
                player.release()
                player = null
            }
            if (player == null) {
                val created = CameraPlayer(applicationContext, camera, stream, playbackSettings, withAudio)
                player = created
                // Stagger connections so a 16-camera NVR is not hit by 16 handshakes at once.
                handler.postDelayed({ if (players[key] === created) created.start() }, startDelay)
                startDelay += CONNECT_STAGGER_MS
            }
            kept[key] = player
            tile.attachPlayer(player)
        }
        releaseAllPlayers()
        players.putAll(kept)

        updateMenuLabels()
        when {
            cameras.isEmpty() -> (if (emptyAddNvr.isVisible) emptyAddNvr else emptyPrimary).requestFocus()
            menuBar.isVisible -> slotBeforeMenu = focusSlot
            else -> focusTile(focusSlot)
        }
    }

    /** Explains an empty live view: no cameras at all, or none in the chosen view. */
    private fun bindEmptyState() {
        val noCameras = repository.cameras().isEmpty()
        emptyAddNvr.visibility = if (noCameras) View.VISIBLE else View.GONE
        if (noCameras) {
            emptyTitle.setText(R.string.empty_title)
            emptyBody.setText(R.string.empty_body)
            emptyPrimary.setText(R.string.add_group)
            emptyPrimary.setOnClickListener {
                startActivity(Intent(this, CamerasActivity::class.java).putExtra(CamerasActivity.EXTRA_ADD_GROUP, true))
            }
            emptySecondary.setText(R.string.menu_settings)
            emptySecondary.setOnClickListener { startActivity(Intent(this, SettingsActivity::class.java)) }
        } else {
            emptyTitle.setText(R.string.empty_view_title)
            emptyBody.setText(R.string.empty_view_body)
            emptyPrimary.setText(R.string.view_show_all)
            emptyPrimary.setOnClickListener { showAllCameras() }
            emptySecondary.setText(R.string.view_choose)
            emptySecondary.setOnClickListener { chooseView() }
        }
    }

    private fun focusTile(slot: Int) {
        val tiles = grid.tiles()
        if (tiles.isEmpty()) return
        (tiles.getOrNull(slot.coerceIn(0, tiles.lastIndex))?.takeIf { it.isFocusable } ?: tiles.first()).requestFocus()
    }

    private fun ensureTileCount(count: Int) {
        while (grid.childCount > count) {
            val tile = grid.getChildAt(grid.childCount - 1) as TileView
            tile.attachPlayer(null)
            grid.removeView(tile)
        }
        while (grid.childCount < count) {
            val tile = TileView(this)
            tile.setOnClickListener { onTileClicked(tile) }
            tile.setOnLongClickListener {
                showTileOptions(tile)
                true
            }
            grid.addView(tile)
        }
    }

    private fun releaseAllPlayers() {
        players.values.forEach { it.release() }
        players.clear()
    }

    private fun updateMenuLabels() {
        val groups = repository.groups()
        val shown = groups.filter { !it.hiddenFromLive }
        val viewLabel = when {
            shown.size == groups.size -> getString(R.string.view_all_cameras)
            shown.isEmpty() -> getString(R.string.view_no_groups_shown)
            shown.size <= 2 -> shown.joinToString(", ") { it.name }
            else -> resources.getQuantityString(R.plurals.view_group_count, shown.size, shown.size)
        }
        menuView.text = getString(R.string.menu_view, viewLabel)
        menuLayout.text = getString(R.string.menu_layout, layout.label)
        menuQuality.text = getString(R.string.menu_quality, getString(settings.quality.labelRes))
        menuPage.text = getString(R.string.page_indicator, page + 1, pageCount())
    }

    // endregion

    // region Navigation

    private fun onTileClicked(tile: TileView) {
        if (movingIndex >= 0) {
            stopMoving()
            return
        }
        val index = firstVisibleIndex + grid.indexOfTile(tile)
        if (fullScreenIndex >= 0) exitFullScreen() else enterFullScreen(index)
    }

    private fun enterFullScreen(index: Int) {
        if (index !in cameras.indices) return
        fullScreenIndex = index
        render()
    }

    private fun exitFullScreen() {
        val index = fullScreenIndex
        fullScreenIndex = -1
        page = Paging.clampPage(index / layout.size, cameras.size, layout.size)
        settings.page = page
        render(focusSlot = index - Paging.firstIndex(page, layout.size))
    }

    private fun changePage(delta: Int, focusSlot: Int? = null) {
        val pages = pageCount()
        if (pages <= 1) return
        page = Math.floorMod(page + delta, pages)
        settings.page = page
        val slot = focusSlot ?: grid.indexOfTile(currentFocus).coerceAtLeast(0)
        render(focusSlot = slot.coerceAtMost(cameras.size - 1 - Paging.firstIndex(page, layout.size)))
        showHint(getString(R.string.page_indicator, page + 1, pages))
    }

    private fun stepFullScreen(delta: Int) {
        if (cameras.isEmpty()) return
        fullScreenIndex = Math.floorMod(fullScreenIndex + delta, cameras.size)
        render()
    }

    /**
     * Runs for keys the focused view did not consume, before the framework moves focus; returning
     * true here stops the default focus move (used at grid edges and in move mode).
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (menuBar.isVisible) restartMenuTimer()
        return handleKeyDown(keyCode) || super.onKeyDown(keyCode, event)
    }

    private fun handleKeyDown(keyCode: Int): Boolean {
        if (cameras.isEmpty()) return false
        val menuOpen = menuBar.isVisible
        when (keyCode) {
            KeyEvent.KEYCODE_MENU -> {
                setMenuVisible(!menuOpen)
                return true
            }
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                if (fullScreenIndex >= 0) stepFullScreen(-1) else changePage(-1)
                return true
            }
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                if (fullScreenIndex >= 0) stepFullScreen(+1) else changePage(+1)
                return true
            }
        }
        if (keyCode in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 && !menuOpen) {
            val slot = keyCode - KeyEvent.KEYCODE_1
            val index = Paging.firstIndex(page, layout.size) + slot
            if (slot < layout.size && index in cameras.indices) enterFullScreen(index)
            return true
        }
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> View.FOCUS_LEFT
            KeyEvent.KEYCODE_DPAD_RIGHT -> View.FOCUS_RIGHT
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            else -> return false
        }
        if (menuOpen) {
            if (direction == View.FOCUS_DOWN) {
                setMenuVisible(false)
                return true
            }
            return false
        }
        if (movingIndex >= 0) {
            moveStep(direction)
            return true
        }
        if (fullScreenIndex >= 0) {
            when (direction) {
                View.FOCUS_LEFT -> stepFullScreen(-1)
                View.FOCUS_RIGHT -> stepFullScreen(+1)
                View.FOCUS_UP -> setMenuVisible(true)
            }
            return true
        }
        val focused = currentFocus ?: return false
        if (FocusFinder.getInstance().findNextFocus(grid, focused, direction) != null) return false
        when (direction) {
            View.FOCUS_LEFT -> changePage(-1, focusSlot = layout.size - 1)
            View.FOCUS_RIGHT -> changePage(+1, focusSlot = 0)
            View.FOCUS_UP -> setMenuVisible(true)
        }
        return true
    }

    private fun onBack() {
        when {
            movingIndex >= 0 -> stopMoving()
            menuBar.isVisible -> if (menuOpenedByBack) finish() else setMenuVisible(false)
            fullScreenIndex >= 0 -> exitFullScreen()
            cameras.isEmpty() -> finish()
            else -> {
                setMenuVisible(true)
                menuOpenedByBack = true
                showHint(getString(R.string.hint_back_to_exit))
            }
        }
    }

    // endregion

    // region Menu and dialogs

    private fun setMenuVisible(visible: Boolean) {
        handler.removeCallbacks(hideMenu)
        menuOpenedByBack = false
        if (visible) {
            if (!menuBar.isVisible) slotBeforeMenu = grid.indexOfTile(currentFocus).coerceAtLeast(0)
            updateMenuLabels()
            menuBar.visibility = View.VISIBLE
            // The tiles under the menu must not take focus while it is open.
            grid.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            menuView.requestFocus()
            restartMenuTimer()
        } else if (menuBar.isVisible) {
            menuBar.visibility = View.GONE
            grid.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            focusTile(slotBeforeMenu)
        }
    }

    private fun restartMenuTimer() {
        handler.removeCallbacks(hideMenu)
        handler.postDelayed(hideMenu, MENU_TIMEOUT_MS)
    }

    /** Lets the viewer tick the groups to show: the same choice as the group tick boxes in Cameras. */
    private fun chooseView() {
        handler.removeCallbacks(hideMenu)
        val groups = repository.groups()
        val hiddenCount = repository.cameras().count { it.hiddenFromLive }
        val builder = AlertDialog.Builder(this).setOnDismissListener { if (menuBar.isVisible) restartMenuTimer() }
        if (groups.isEmpty()) {
            builder.setTitle(R.string.view_title)
                .setMessage(R.string.view_no_groups)
                .setPositiveButton(R.string.view_open_cameras) { _, _ -> startActivity(Intent(this, CamerasActivity::class.java)) }
                .setNegativeButton(R.string.cancel, null)
        } else {
            val checked = BooleanArray(groups.size) { !groups[it].hiddenFromLive }
            builder.setTitle(R.string.view_choose_groups)
                .setMultiChoiceItems(groups.map { it.name }.toTypedArray(), checked) { _, which, isChecked -> checked[which] = isChecked }
                .setPositiveButton(R.string.view_show) { _, _ ->
                    applyView(groups.filterIndexed { index, _ -> checked[index] }.mapTo(HashSet()) { it.id })
                }
                .setNegativeButton(R.string.cancel, null)
        }
        if (hiddenCount > 0) {
            builder.setNeutralButton(getString(R.string.view_hidden_cameras, hiddenCount)) { _, _ -> chooseHiddenToShow() }
        }
        builder.show()
    }

    private fun applyView(shownGroupIds: Set<String>) {
        repository.groups().forEach { group ->
            val hidden = group.id !in shownGroupIds
            if (group.hiddenFromLive != hidden) repository.setGroupHidden(group.id, hidden)
        }
        page = 0
        setMenuVisible(false)
        reloadCameras()
    }

    /** Lists cameras removed from the live view so they can be put back. */
    private fun chooseHiddenToShow() {
        val hidden = repository.cameras().filter { it.hiddenFromLive }
        if (hidden.isEmpty()) return
        val checked = BooleanArray(hidden.size)
        AlertDialog.Builder(this)
            .setTitle(R.string.view_hidden_title)
            .setMultiChoiceItems(hidden.map { cameraPickerLabel(it) }.toTypedArray(), checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton(R.string.view_show) { _, _ ->
                hidden.filterIndexed { index, _ -> checked[index] }.forEach { repository.setHiddenFromLive(it.id, false) }
                setMenuVisible(false)
                reloadCameras()
            }
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { if (menuBar.isVisible) restartMenuTimer() }
            .show()
    }

    /** From an empty view: show every group and, if that is not enough, bring back hidden cameras. */
    private fun showAllCameras() {
        repository.groups().filter { it.hiddenFromLive }.forEach { repository.setGroupHidden(it.id, false) }
        if (liveViewCameras().isEmpty()) {
            repository.cameras().filter { it.hiddenFromLive }.forEach { repository.setHiddenFromLive(it.id, false) }
        }
        page = 0
        reloadCameras()
    }

    private fun removeFromLiveView(camera: Camera, slot: Int) {
        repository.setHiddenFromLive(camera.id, true)
        reloadCameras(focusSlot = slot)
        showHint(getString(R.string.hint_removed_from_view, camera.name))
    }

    private fun chooseLayout() {
        handler.removeCallbacks(hideMenu)
        val layouts = LayoutCatalog.ALL
        AlertDialog.Builder(this)
            .setTitle(R.string.choose_layout)
            .setSingleChoiceItems(layouts.map { it.label }.toTypedArray(), layouts.indexOf(layout)) { dialog, which ->
                dialog.dismiss()
                applyLayout(layouts[which])
            }
            .setOnDismissListener { restartMenuTimer() }
            .show()
    }

    private fun applyLayout(newLayout: ScreenLayout) {
        // Keep the first camera of the current page visible after the switch.
        val anchor = Paging.firstIndex(page, layout.size)
        layout = newLayout
        settings.layoutId = newLayout.id
        page = Paging.clampPage(anchor / newLayout.size, cameras.size, newLayout.size)
        settings.page = page
        fullScreenIndex = -1
        setMenuVisible(false)
        render()
    }

    private fun chooseQuality() {
        handler.removeCallbacks(hideMenu)
        val modes = QualityMode.entries
        val items = modes.map { "${getString(it.labelRes)} — ${getString(it.descriptionRes)}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.choose_quality)
            .setSingleChoiceItems(items, modes.indexOf(settings.quality)) { dialog, which ->
                dialog.dismiss()
                settings.quality = modes[which]
                releaseAllPlayers()
                playback = settings.playback()
                setMenuVisible(false)
                render()
            }
            .setOnDismissListener { restartMenuTimer() }
            .show()
    }

    private fun showTileOptions(tile: TileView) {
        val index = firstVisibleIndex + grid.indexOfTile(tile)
        val camera = cameras.getOrNull(index) ?: return
        val inFullScreen = fullScreenIndex >= 0
        val options = buildList {
            add(getString(if (inFullScreen) R.string.tile_exit_full_screen else R.string.tile_full_screen) to {
                if (inFullScreen) exitFullScreen() else enterFullScreen(index)
            })
            if (!inFullScreen && cameras.size > 1) add(getString(R.string.tile_move) to { startMoving(index) })
            add(getString(R.string.tile_reconnect) to { tile.player?.reconnectNow() ?: Unit })
            add(getString(R.string.tile_edit) to {
                startActivity(Intent(this@LiveActivity, CameraEditActivity::class.java).putExtra(CameraEditActivity.EXTRA_CAMERA_ID, camera.id))
            })
            val slot = if (inFullScreen) index - Paging.firstIndex(page, layout.size) else grid.indexOfTile(tile)
            add(getString(R.string.tile_remove_from_view) to { removeFromLiveView(camera, slot) })
        }
        AlertDialog.Builder(this)
            .setTitle(camera.name)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .show()
    }

    // endregion

    // region Moving tiles

    private fun startMoving(index: Int) {
        movingIndex = index
        render(focusSlot = index - firstVisibleIndex)
        showMoveHint()
    }

    private fun stopMoving() {
        val slot = movingIndex - firstVisibleIndex
        movingIndex = -1
        render(focusSlot = slot)
        handler.post(hideHint)
    }

    /** Swaps the moving camera with its neighbour in [direction], crossing pages at the edges. */
    private fun moveStep(direction: Int) {
        val tiles = grid.tiles()
        val fromSlot = movingIndex - firstVisibleIndex
        val fromTile = tiles.getOrNull(fromSlot) ?: return
        // Every tile is a valid target while moving, including empty ones at the end of the last page.
        tiles.forEach { it.isFocusable = true }
        val next = FocusFinder.getInstance().findNextFocus(grid, fromTile, direction)
        var target = if (next != null) firstVisibleIndex + grid.indexOfTile(next) else -1
        var newPage = page
        if (next == null) {
            when (direction) {
                View.FOCUS_LEFT -> if (page > 0) {
                    newPage = page - 1
                    target = Paging.firstIndex(newPage, layout.size) + layout.size - 1
                }
                View.FOCUS_RIGHT -> if (page < pageCount() - 1) {
                    newPage = page + 1
                    target = Paging.firstIndex(newPage, layout.size)
                }
            }
        }
        target = target.coerceAtMost(cameras.size - 1)
        if (target < 0 || target == movingIndex) {
            render(focusSlot = fromSlot)
            return
        }
        if (!repository.swap(cameras[movingIndex].id, cameras[target].id)) {
            // The live view follows the group order, so a camera stays among the cameras of its group.
            render(focusSlot = fromSlot)
            showHint(getString(R.string.hint_move_within_group, cameras[movingIndex].name))
            return
        }
        cameras = liveViewCameras()
        movingIndex = target
        page = newPage
        settings.page = page
        render(focusSlot = target - firstVisibleIndex)
        showMoveHint()
    }

    private fun showMoveHint() {
        val name = cameras.getOrNull(movingIndex)?.name ?: return
        hint.text = getString(R.string.hint_moving, name)
        hint.visibility = View.VISIBLE
        handler.removeCallbacks(hideHint)
    }

    // endregion

    private fun showHint(text: String) {
        hint.text = text
        hint.visibility = View.VISIBLE
        handler.removeCallbacks(hideHint)
        handler.postDelayed(hideHint, HINT_TIMEOUT_MS)
    }

    private fun scheduleTour() {
        handler.removeCallbacks(tour)
        val seconds = settings.pageTourSeconds
        if (seconds > 0) handler.postDelayed(tour, seconds * 1_000L)
    }

    private companion object {
        const val CONNECT_STAGGER_MS = 120L
        const val MENU_TIMEOUT_MS = 10_000L
        const val HINT_TIMEOUT_MS = 3_000L
    }
}
