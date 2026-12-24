package com.camviewtv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.camviewtv.R
import com.camviewtv.data.CameraRepository
import com.camviewtv.model.Camera
import com.camviewtv.model.CameraGroup
import com.camviewtv.model.Nvr

/**
 * The NVRs, then the saved cameras, grouped: each group heading is followed by its cameras and a row to add one,
 * then come the cameras in no group. A tick box on every group and camera shows or hides it in the
 * live view; the rows themselves open their options.
 */
class CamerasActivity : Activity() {

    private lateinit var repository: CameraRepository
    private lateinit var list: LinearLayout
    private lateinit var empty: View

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_cameras)
        repository = CameraRepository.get(this)
        list = findViewById(R.id.list)
        empty = findViewById(R.id.empty)
        findViewById<View>(R.id.add_nvr).setOnClickListener { editNvr(null) }
        findViewById<View>(R.id.add_group).setOnClickListener { addGroup() }
        if (savedInstanceState == null && intent.getBooleanExtra(EXTRA_ADD_GROUP, false)) addGroup()
    }

    override fun onStart() {
        super.onStart()
        render(focusKey = currentFocus?.tag as? String)
    }

    // region List

    private fun render(focusKey: String? = null) {
        val groups = repository.groups()
        val cameras = repository.cameras()
        val nvrs = repository.nvrs()
        list.removeAllViews()
        empty.visibility = if (groups.isEmpty() && cameras.isEmpty() && nvrs.isEmpty()) View.VISIBLE else View.GONE
        val inflater = LayoutInflater.from(this)
        if (nvrs.isNotEmpty()) {
            list.addView(heading(inflater, R.string.cameras_nvrs))
            nvrs.forEach { list.addView(nvrRow(inflater, it)) }
        }
        for (group in groups) {
            val members = cameras.filter { it.groupId == group.id }
            list.addView(groupRow(inflater, group, members))
            members.forEach { list.addView(cameraRow(inflater, it, groupHidden = group.hiddenFromLive)) }
            list.addView(addCameraRow(inflater, group))
        }
        val ungrouped = cameras.filter { camera -> groups.none { it.id == camera.groupId } }
        if (ungrouped.isNotEmpty()) {
            list.addView(heading(inflater, R.string.cameras_no_group))
            ungrouped.forEach { list.addView(cameraRow(inflater, it, groupHidden = false)) }
        }
        val target = focusKey?.let { list.findViewWithTag<View>(it) }
        if (target != null) {
            target.post { target.requestFocus() }
        } else {
            (list.findFirstFocusable() ?: findViewById(R.id.add_group)).requestFocus()
        }
    }

    /** The first row (not tick box) of the list. */
    private fun LinearLayout.findFirstFocusable(): View? =
        getFocusables(View.FOCUS_DOWN).firstOrNull { it !is CheckBox }

    private fun heading(inflater: LayoutInflater, textRes: Int): View =
        (inflater.inflate(R.layout.item_section, list, false) as TextView).apply { setText(textRes) }

    /** An NVR: its row opens the form with its address, login and channels. */
    private fun nvrRow(inflater: LayoutInflater, nvr: Nvr): View {
        val view = inflater.inflate(R.layout.item_camera, list, false)
        val row = view.findViewById<View>(R.id.row)
        row.tag = nvrKey(nvr.id)
        view.findViewById<TextView>(R.id.name).text = nvr.name
        val cameras = repository.data().camerasOf(nvr.id)
        val shown = cameras.count { !it.hiddenFromLive }
        view.findViewById<TextView>(R.id.detail).text = listOf(
            getString(nvr.brand.labelRes),
            nvrAddress(nvr),
            resources.getQuantityString(R.plurals.group_camera_count, cameras.size, cameras.size),
            resources.getQuantityString(R.plurals.group_shown_count, shown, shown),
        ).reduce { text, part -> getString(R.string.row_separator, text, part) }
        view.findViewById<View>(R.id.toggle).visibility = View.GONE
        row.setOnClickListener { editNvr(nvr) }
        return view
    }

    private fun groupRow(inflater: LayoutInflater, group: CameraGroup, members: List<Camera>): View {
        val view = inflater.inflate(R.layout.item_group, list, false)
        val row = view.findViewById<View>(R.id.row)
        row.tag = groupKey(group.id)
        view.findViewById<TextView>(R.id.name).text = group.name
        val shown = members.count { !it.hiddenFromLive }
        var detail = if (members.isEmpty()) {
            getString(R.string.group_empty)
        } else {
            getString(
                R.string.row_separator,
                resources.getQuantityString(R.plurals.group_camera_count, members.size, members.size),
                resources.getQuantityString(R.plurals.group_shown_count, shown, shown),
            )
        }
        if (group.hiddenFromLive) detail = getString(R.string.row_separator, detail, getString(R.string.group_hidden))
        view.findViewById<TextView>(R.id.detail).text = detail
        row.setOnClickListener { showGroupOptions(group) }
        bindToggle(view.findViewById(R.id.toggle), groupToggleKey(group.id), group.name, shown = !group.hiddenFromLive) { show ->
            repository.setGroupHidden(group.id, !show)
        }
        return view
    }

    private fun cameraRow(inflater: LayoutInflater, camera: Camera, groupHidden: Boolean): View {
        val view = inflater.inflate(R.layout.item_camera, list, false)
        val row = view.findViewById<View>(R.id.row)
        row.tag = cameraKey(camera.id)
        view.findViewById<TextView>(R.id.name).text = camera.name
        var detail = cameraAddressDetail(camera)
        if (groupHidden && !camera.hiddenFromLive) detail = getString(R.string.row_separator, detail, getString(R.string.camera_group_hidden))
        view.findViewById<TextView>(R.id.detail).text = detail
        // A camera of a hidden group is not in the live view whatever its own tick box says.
        if (groupHidden) row.alpha = HIDDEN_GROUP_ALPHA
        row.setOnClickListener { showCameraOptions(camera) }
        bindToggle(view.findViewById(R.id.toggle), cameraToggleKey(camera.id), camera.name, shown = !camera.hiddenFromLive) { show ->
            repository.setHiddenFromLive(camera.id, !show)
        }
        return view
    }

    private fun addCameraRow(inflater: LayoutInflater, group: CameraGroup): View {
        val view = inflater.inflate(R.layout.item_add_camera, list, false) as TextView
        view.tag = addCameraKey(group.id)
        view.text = getString(R.string.add_camera_to_group, group.name)
        view.setOnClickListener { addCamera(group) }
        return view
    }

    /** A tick box that saves the shown/hidden choice through [onChange] when the viewer presses OK on it. */
    private fun bindToggle(toggle: CheckBox, key: String, name: String, shown: Boolean, onChange: (Boolean) -> Unit) {
        toggle.tag = key
        toggle.isChecked = shown
        toggle.setText(if (shown) R.string.live_toggle_shown else R.string.live_toggle_hidden)
        // Read out as "Administration 1 in the live view, checked".
        toggle.contentDescription = getString(R.string.live_toggle_description, name)
        toggle.setOnClickListener {
            onChange(toggle.isChecked)
            render(focusKey = key)
        }
    }

    // endregion

    // region NVRs

    /** Opens the form of [nvr], or of a new one whose channels go to [group] by default. */
    private fun editNvr(nvr: Nvr?, group: CameraGroup? = null) {
        startActivity(
            Intent(this, NvrEditActivity::class.java)
                .putExtra(NvrEditActivity.EXTRA_NVR_ID, nvr?.id)
                .putExtra(NvrEditActivity.EXTRA_GROUP_ID, group?.id),
        )
    }

    // endregion

    // region Groups

    /** Asks for a group name, then goes straight on to its first camera. */
    private fun addGroup() {
        askGroupName(R.string.group_new_title, initial = "") { name ->
            val group = repository.addGroup(name)
            render(focusKey = addCameraKey(group.id))
            addCamera(group)
        }
    }

    private fun addCamera(group: CameraGroup) {
        startActivity(Intent(this, CameraEditActivity::class.java).putExtra(CameraEditActivity.EXTRA_GROUP_ID, group.id))
    }

    private fun showGroupOptions(group: CameraGroup) {
        val groups = repository.groups()
        val index = groups.indexOfFirst { it.id == group.id }
        val options = buildList {
            add(getString(R.string.group_add_camera) to { addCamera(group) })
            add(getString(R.string.group_add_nvr) to { editNvr(null, group) })
            add(getString(R.string.group_rename) to {
                askGroupName(R.string.group_rename_title, initial = group.name) { name ->
                    repository.renameGroup(group.id, name)
                    render(focusKey = groupKey(group.id))
                }
            })
            if (index > 0) add(getString(R.string.group_move_up) to { moveGroup(group, -1) })
            if (index in 0 until groups.lastIndex) add(getString(R.string.group_move_down) to { moveGroup(group, 1) })
            if (group.hiddenFromLive) {
                add(getString(R.string.group_show_in_view) to { setGroupHidden(group, false) })
            } else {
                add(getString(R.string.group_hide_from_view) to { setGroupHidden(group, true) })
            }
            add(getString(R.string.group_delete) to { confirmDeleteGroup(group) })
        }
        showOptions(group.name, options)
    }

    private fun moveGroup(group: CameraGroup, delta: Int) {
        repository.moveGroup(group.id, delta)
        render(focusKey = groupKey(group.id))
    }

    private fun setGroupHidden(group: CameraGroup, hidden: Boolean) {
        repository.setGroupHidden(group.id, hidden)
        render(focusKey = groupKey(group.id))
    }

    private fun confirmDeleteGroup(group: CameraGroup) {
        val hasCameras = repository.camerasIn(group.id).isNotEmpty()
        val message = if (hasCameras) R.string.group_delete_confirm_cameras else R.string.group_delete_confirm
        AlertDialog.Builder(this)
            .setMessage(getString(message, group.name))
            .setPositiveButton(R.string.group_delete) { _, _ ->
                repository.deleteGroup(group.id)
                render()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // endregion

    // region Cameras

    private fun showCameraOptions(camera: Camera) {
        val inGroup = repository.camerasIn(camera.groupId)
        val index = inGroup.indexOfFirst { it.id == camera.id }
        val options = buildList {
            add(getString(R.string.camera_edit) to {
                startActivity(Intent(this@CamerasActivity, CameraEditActivity::class.java).putExtra(CameraEditActivity.EXTRA_CAMERA_ID, camera.id))
            })
            val nextName = repository.nextCameraName(camera.groupId) { getString(R.string.camera_channel_name, camera.channel + 1) }
            val next = camera.forNextChannel(nextName)
            if (next != null) add(getString(R.string.camera_copy_next_channel, next.channel) to { copyToNextChannel(camera, next) })
            if (index > 0) add(getString(R.string.camera_move_up) to { moveCamera(camera, -1) })
            if (index in 0 until inGroup.lastIndex) add(getString(R.string.camera_move_down) to { moveCamera(camera, 1) })
            add(getString(R.string.camera_move_to_group) to { chooseGroupFor(camera) })
            if (camera.hiddenFromLive) {
                add(getString(R.string.camera_show_in_view) to { setCameraHidden(camera, false) })
            } else {
                add(getString(R.string.camera_hide_from_view) to { setCameraHidden(camera, true) })
            }
            add(getString(R.string.camera_delete) to { confirmDeleteCamera(camera) })
        }
        showOptions(camera.name, options)
    }

    private fun copyToNextChannel(source: Camera, next: Camera) {
        repository.insertAfter(source.id, next)
        render(focusKey = cameraKey(next.id))
    }

    private fun moveCamera(camera: Camera, delta: Int) {
        repository.moveInGroup(camera.id, delta)
        render(focusKey = cameraKey(camera.id))
    }

    /** Lists the other groups, and a new one, to move [camera] to. */
    private fun chooseGroupFor(camera: Camera) {
        val targets = repository.groups().filter { it.id != camera.groupId }
        val labels = targets.map { it.name } + getString(R.string.group_new)
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.camera_move_to_group_title, camera.name))
            .setItems(labels.toTypedArray()) { _, which ->
                val target = targets.getOrNull(which)
                if (target != null) {
                    moveToGroup(camera, target)
                } else {
                    askGroupName(R.string.group_new_title, initial = "") { name -> moveToGroup(camera, repository.addGroup(name)) }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun moveToGroup(camera: Camera, group: CameraGroup) {
        repository.moveToGroup(camera.id, group.id)
        render(focusKey = cameraKey(camera.id))
    }

    private fun setCameraHidden(camera: Camera, hidden: Boolean) {
        repository.setHiddenFromLive(camera.id, hidden)
        render(focusKey = cameraKey(camera.id))
    }

    private fun confirmDeleteCamera(camera: Camera) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.camera_delete_confirm, camera.name))
            .setPositiveButton(R.string.camera_delete) { _, _ ->
                repository.delete(camera.id)
                render(focusKey = camera.groupId?.let(::addCameraKey))
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // endregion

    private fun showOptions(title: String, options: List<Pair<String, () -> Unit>>) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .show()
    }

    /** Asks for a group name; [onName] gets the trimmed, non-empty name. */
    private fun askGroupName(titleRes: Int, initial: String, onName: (String) -> Unit) {
        val content = LayoutInflater.from(this).inflate(R.layout.dialog_group_name, null)
        val field = content.findViewById<EditText>(R.id.group_name)
        field.setText(initial)
        field.setSelection(initial.length)
        val dialog = AlertDialog.Builder(this)
            .setTitle(titleRes)
            .setView(content)
            .setPositiveButton(R.string.save, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        val submit = {
            val name = field.text.toString().trim()
            if (name.isEmpty()) {
                field.error = getString(R.string.error_required)
            } else {
                dialog.dismiss()
                onName(name)
            }
        }
        // The on-screen keyboard sends Done; a hardware keyboard's Enter arrives as IME_NULL.
        field.setOnEditorActionListener { _, actionId, event ->
            val enterPressed = actionId == EditorInfo.IME_NULL && event?.keyCode == KeyEvent.KEYCODE_ENTER
            if (enterPressed && event.action != KeyEvent.ACTION_DOWN) return@setOnEditorActionListener true
            val submitting = actionId == EditorInfo.IME_ACTION_DONE || enterPressed
            if (submitting) submit()
            submitting
        }
        dialog.setOnShowListener {
            // Set here so an empty name keeps the dialog open instead of closing it.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { submit() }
        }
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
    }

    companion object {
        /** Opens the list and asks for the name of a new group straight away. */
        const val EXTRA_ADD_GROUP = "add_group"

        private const val HIDDEN_GROUP_ALPHA = 0.5f

        // Tags of the focusable views, to put the focus back on the same one after the list is rebuilt.
        private fun nvrKey(id: String) = "nvr:$id"
        private fun groupKey(id: String) = "group:$id"
        private fun groupToggleKey(id: String) = "group-toggle:$id"
        private fun cameraKey(id: String) = "camera:$id"
        private fun cameraToggleKey(id: String) = "camera-toggle:$id"
        private fun addCameraKey(groupId: String) = "add-camera:$groupId"
    }
}
