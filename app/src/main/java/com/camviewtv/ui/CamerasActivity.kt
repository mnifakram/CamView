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
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.camviewtv.R
import com.camviewtv.data.CameraRepository
import com.camviewtv.model.Camera
import com.camviewtv.model.CameraGroup
import java.util.Locale

/** The saved cameras, in channel order: add, edit, reorder, group, hide and delete. */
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
        findViewById<View>(R.id.add).setOnClickListener { startActivity(Intent(this, CameraEditActivity::class.java)) }
        findViewById<View>(R.id.groups).setOnClickListener { showGroups() }
    }

    override fun onStart() {
        super.onStart()
        val focusedId = currentFocus?.tag as? String
        render(focusId = focusedId)
    }

    private fun render(focusId: String? = null) {
        val cameras = repository.cameras()
        list.removeAllViews()
        empty.visibility = if (cameras.isEmpty()) View.VISIBLE else View.GONE
        val inflater = LayoutInflater.from(this)
        cameras.forEachIndexed { index, camera ->
            val row = inflater.inflate(R.layout.item_camera, list, false)
            row.tag = camera.id
            row.findViewById<TextView>(R.id.number).text = String.format(Locale.getDefault(), "%d", index + 1)
            row.findViewById<TextView>(R.id.name).text = camera.name
            row.findViewById<TextView>(R.id.detail).text = describe(camera)
            row.setOnClickListener { showOptions(camera) }
            list.addView(row)
            if (camera.id == focusId) row.post { row.requestFocus() }
        }
        if (focusId == null || cameras.none { it.id == focusId }) {
            (list.getChildAt(0) ?: findViewById(R.id.add)).requestFocus()
        }
    }

    private fun describe(camera: Camera): String {
        val groupNames = repository.groups().filter { it.id in camera.groupIds }.joinToString(", ") { it.name }
        var text = cameraAddressDetail(camera)
        if (groupNames.isNotEmpty()) text = getString(R.string.row_separator, text, groupNames)
        if (camera.hiddenFromLive) text = getString(R.string.row_separator, text, getString(R.string.camera_row_hidden))
        return text
    }

    private fun showOptions(camera: Camera) {
        val cameras = repository.cameras()
        val index = cameras.indexOfFirst { it.id == camera.id }
        val options = buildList {
            add(getString(R.string.camera_edit) to {
                startActivity(Intent(this@CamerasActivity, CameraEditActivity::class.java).putExtra(CameraEditActivity.EXTRA_CAMERA_ID, camera.id))
            })
            val next = camera.forNextChannel(getString(R.string.camera_channel_name, camera.channel + 1))
            if (next != null) add(getString(R.string.camera_copy_next_channel, next.channel) to { copyToNextChannel(camera, next) })
            if (index > 0) add(getString(R.string.camera_move_up) to { move(index, index - 1, camera.id) })
            if (index < cameras.lastIndex) add(getString(R.string.camera_move_down) to { move(index, index + 1, camera.id) })
            add(getString(R.string.camera_groups) to { chooseCameraGroups(camera) })
            if (camera.hiddenFromLive) {
                add(getString(R.string.camera_show_in_view) to { setHidden(camera, false) })
            } else {
                add(getString(R.string.camera_hide_from_view) to { setHidden(camera, true) })
            }
            add(getString(R.string.camera_delete) to { confirmDelete(camera) })
        }
        AlertDialog.Builder(this)
            .setTitle(camera.name)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .show()
    }

    private fun copyToNextChannel(source: Camera, next: Camera) {
        repository.insertAfter(source.id, next)
        render(focusId = next.id)
    }

    private fun move(from: Int, to: Int, id: String) {
        repository.move(from, to)
        render(focusId = id)
    }

    private fun confirmDelete(camera: Camera) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.camera_delete_confirm, camera.name))
            .setPositiveButton(R.string.camera_delete) { _, _ ->
                repository.delete(camera.id)
                render()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun setHidden(camera: Camera, hidden: Boolean) {
        repository.setHiddenFromLive(camera.id, hidden)
        render(focusId = camera.id)
    }

    /** Ticks the groups one camera belongs to. Without groups yet, offers to create the first. */
    private fun chooseCameraGroups(camera: Camera) {
        val groups = repository.groups()
        if (groups.isEmpty()) {
            askGroupName(R.string.group_new_title, initial = "") { name ->
                val group = repository.addGroup(name)
                repository.setCameraGroups(camera.id, camera.groupIds + group.id)
                render(focusId = camera.id)
            }
            return
        }
        val checked = BooleanArray(groups.size) { groups[it].id in camera.groupIds }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.camera_groups_title, camera.name))
            .setMultiChoiceItems(groups.map { it.name }.toTypedArray(), checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton(R.string.ok) { _, _ ->
                repository.setCameraGroups(camera.id, groups.filterIndexed { i, _ -> checked[i] }.mapTo(LinkedHashSet()) { it.id })
                render(focusId = camera.id)
            }
            .setNeutralButton(R.string.group_new) { _, _ ->
                askGroupName(R.string.group_new_title, initial = "") { name ->
                    val group = repository.addGroup(name)
                    val current = repository.find(camera.id)?.groupIds.orEmpty()
                    repository.setCameraGroups(camera.id, current + group.id)
                    render(focusId = camera.id)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** All groups, each with its number of cameras, plus a way to create one. */
    private fun showGroups() {
        val groups = repository.groups()
        val cameras = repository.cameras()
        val items = groups.map { group ->
            val count = cameras.count { group.id in it.groupIds }
            resources.getQuantityString(R.plurals.group_row, count, group.name, count)
        } + getString(R.string.group_new)
        AlertDialog.Builder(this)
            .setTitle(R.string.groups_title)
            .setItems(items.toTypedArray()) { _, which ->
                val group = groups.getOrNull(which)
                if (group == null) {
                    askGroupName(R.string.group_new_title, initial = "") { name ->
                        chooseGroupMembers(repository.addGroup(name))
                    }
                } else {
                    showGroupOptions(group)
                }
            }
            .show()
    }

    private fun showGroupOptions(group: CameraGroup) {
        val options = listOf(
            getString(R.string.group_choose_cameras) to { chooseGroupMembers(group) },
            getString(R.string.group_rename) to {
                askGroupName(R.string.group_rename_title, initial = group.name) { name ->
                    repository.renameGroup(group.id, name)
                    render(focusId = currentFocus?.tag as? String)
                }
            },
            getString(R.string.group_delete) to { confirmDeleteGroup(group) },
        )
        AlertDialog.Builder(this)
            .setTitle(group.name)
            .setItems(options.map { it.first }.toTypedArray()) { _, which -> options[which].second() }
            .show()
    }

    private fun chooseGroupMembers(group: CameraGroup) {
        val cameras = repository.cameras()
        if (cameras.isEmpty()) {
            AlertDialog.Builder(this).setMessage(R.string.group_no_cameras).setPositiveButton(R.string.ok, null).show()
            return
        }
        val checked = BooleanArray(cameras.size) { group.id in cameras[it].groupIds }
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.group_cameras_title, group.name))
            .setMultiChoiceItems(cameras.map { cameraPickerLabel(it) }.toTypedArray(), checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton(R.string.ok) { _, _ ->
                repository.setGroupMembers(group.id, cameras.filterIndexed { i, _ -> checked[i] }.mapTo(HashSet()) { it.id })
                render(focusId = currentFocus?.tag as? String)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmDeleteGroup(group: CameraGroup) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.group_delete_confirm, group.name))
            .setPositiveButton(R.string.group_delete) { _, _ ->
                repository.deleteGroup(group.id)
                render(focusId = currentFocus?.tag as? String)
            }
            .setNegativeButton(R.string.cancel, null)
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
}
