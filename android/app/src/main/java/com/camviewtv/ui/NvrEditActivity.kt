package com.camviewtv.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.camviewtv.R
import com.camviewtv.data.AppSettings
import com.camviewtv.data.CameraRepository
import com.camviewtv.model.Brand
import com.camviewtv.model.Camera
import com.camviewtv.model.CameraData
import com.camviewtv.model.ChannelGroup
import com.camviewtv.model.Nvr
import com.camviewtv.model.StreamKind
import com.camviewtv.player.CameraPlayer
import com.camviewtv.ui.ConnectionFields.Companion.asciiNumber
import java.util.UUID

/**
 * Adds or edits an NVR: its address and login, entered once for all of its cameras, and which of its
 * channels are on. The preview steps through the channels to see which have a camera.
 */
class NvrEditActivity : Activity() {

    private lateinit var repository: CameraRepository
    private lateinit var settings: AppSettings

    private lateinit var name: EditText
    private lateinit var brandButton: TextView
    private lateinit var brandHelp: TextView
    private lateinit var connection: ConnectionFields
    private lateinit var firstChannel: EditText
    private lateinit var lastChannel: EditText
    private lateinit var groupButton: TextView
    private lateinit var channelList: LinearLayout
    private lateinit var previewContainer: FrameLayout
    private lateinit var previewHint: View
    private lateinit var previewChannelLabel: TextView

    private var existing: Nvr? = null

    /** Id of the NVR being edited or created, kept when the form is recreated. */
    private lateinit var nvrId: String
    private var brand: Brand = Brand.REOLINK
    private var newChannelsGroup: ChannelGroup = ChannelGroup.NamedAfterNvr

    /** Channels switched in this form; the others are as saved, or on when they are new. */
    private val switched = HashMap<Int, Boolean>()
    private var previewChannel: Int? = null
    private var previewTile: TileView? = null
    private var previewPlayer: CameraPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_nvr_edit)
        repository = CameraRepository.get(this)
        settings = AppSettings(this)

        name = findViewById(R.id.name)
        brandButton = findViewById(R.id.brand)
        brandHelp = findViewById(R.id.brand_help)
        connection = ConnectionFields(this)
        firstChannel = findViewById(R.id.first_channel)
        lastChannel = findViewById(R.id.last_channel)
        groupButton = findViewById(R.id.group)
        channelList = findViewById(R.id.channels)
        previewContainer = findViewById(R.id.preview_container)
        previewHint = findViewById(R.id.preview_hint)
        previewChannelLabel = findViewById(R.id.preview_channel)

        existing = repository.findNvr(intent.getStringExtra(EXTRA_NVR_ID))
        nvrId = existing?.id ?: savedInstanceState?.getString(STATE_ID) ?: UUID.randomUUID().toString()
        findViewById<TextView>(R.id.title).setText(if (existing == null) R.string.add_nvr else R.string.nvr_title_existing)
        findViewById<View>(R.id.delete).visibility = if (existing == null) View.GONE else View.VISIBLE
        if (savedInstanceState == null) fill(existing) else restore(savedInstanceState)
        applyBrand()
        updateGroupLabel()

        brandButton.setOnClickListener { chooseBrand() }
        groupButton.setOnClickListener { chooseGroup() }
        findViewById<View>(R.id.all_on).setOnClickListener { switchAll(true) }
        findViewById<View>(R.id.all_off).setOnClickListener { switchAll(false) }
        findViewById<View>(R.id.test).setOnClickListener { preview(step = 0) }
        findViewById<View>(R.id.test_next).setOnClickListener { preview(step = 1) }
        findViewById<View>(R.id.save).setOnClickListener { save() }
        findViewById<View>(R.id.cancel).setOnClickListener { finish() }
        findViewById<View>(R.id.delete).setOnClickListener { confirmDelete() }

        listOf(firstChannel, lastChannel).forEach { it.afterChange(::renderChannels) }
        name.afterChange(::updateGroupLabel)

        // Keep the preview at 16:9 whatever the screen density.
        previewContainer.post {
            previewContainer.layoutParams = previewContainer.layoutParams.apply { height = previewContainer.width * 9 / 16 }
        }
        renderChannels()
        // The name is filled in already; the address is what a new or moved NVR needs.
        connection.host.requestFocus()
    }

    private fun EditText.afterChange(action: () -> Unit) = addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) = action()
    })

    override fun onStop() {
        super.onStop()
        stopPreview()
    }

    // region Form

    private fun fill(nvr: Nvr?) {
        if (nvr == null) {
            name.setText(CameraData.nextNvrName(brand, repository.nvrs()))
            connection.fillForNewDevice()
            firstChannel.setText(asciiNumber(Camera.MIN_CHANNEL))
            lastChannel.setText(asciiNumber(Nvr.DEFAULT_LAST_CHANNEL))
            repository.findGroup(intent.getStringExtra(EXTRA_GROUP_ID))?.let { newChannelsGroup = ChannelGroup.Existing(it.id) }
        } else {
            brand = nvr.brand
            name.setText(nvr.name)
            connection.fill(nvr.host, nvr.port, nvr.username, nvr.password)
            firstChannel.setText(asciiNumber(nvr.firstChannel))
            lastChannel.setText(asciiNumber(nvr.lastChannel))
            // Added channels join the NVR's other cameras by default.
            repository.data().camerasOf(nvr.id).lastOrNull()?.let { newChannelsGroup = channelGroup(it.groupId) }
        }
        name.setSelection(name.text.length)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_ID, nvrId)
        outState.putString(STATE_BRAND, brand.id)
        outState.putString(STATE_GROUP, (newChannelsGroup as? ChannelGroup.Existing)?.id)
        outState.putBoolean(STATE_NEW_GROUP, newChannelsGroup == ChannelGroup.NamedAfterNvr)
        outState.putIntArray(STATE_ON, switched.filterValues { it }.keys.toIntArray())
        outState.putIntArray(STATE_OFF, switched.filterValues { !it }.keys.toIntArray())
    }

    private fun restore(state: Bundle) {
        brand = Brand.fromId(state.getString(STATE_BRAND))
        newChannelsGroup = if (state.getBoolean(STATE_NEW_GROUP)) ChannelGroup.NamedAfterNvr else channelGroup(state.getString(STATE_GROUP))
        state.getIntArray(STATE_ON)?.forEach { switched[it] = true }
        state.getIntArray(STATE_OFF)?.forEach { switched[it] = false }
    }

    private fun channelGroup(groupId: String?): ChannelGroup =
        repository.findGroup(groupId)?.let { ChannelGroup.Existing(it.id) } ?: ChannelGroup.None

    private fun chooseBrand() {
        val brands = Brand.entries - Brand.CUSTOM
        AlertDialog.Builder(this)
            .setTitle(R.string.field_brand)
            .setSingleChoiceItems(brands.map { getString(it.labelRes) }.toTypedArray(), brands.indexOf(brand)) { dialog, which ->
                // An automatic name follows the brand; a typed one stays.
                val hasAutomaticName = name.text.toString() == CameraData.nextNvrName(brand, repository.nvrs())
                brand = brands[which]
                if (hasAutomaticName) name.setText(CameraData.nextNvrName(brand, repository.nvrs()))
                applyBrand()
                dialog.dismiss()
            }
            .show()
    }

    private fun applyBrand() {
        brandButton.text = getString(R.string.brand_choice, getString(brand.labelRes))
        val help = when (brand) {
            Brand.REOLINK -> R.string.nvr_help_reolink
            Brand.DAHUA -> R.string.nvr_help_dahua
            Brand.HIKVISION, Brand.CUSTOM -> null
        }
        brandHelp.visibility = if (help == null) View.GONE else View.VISIBLE
        help?.let(brandHelp::setText)
    }

    private fun nameText() = name.text.toString().trim().ifEmpty { existing?.name ?: CameraData.nextNvrName(brand, repository.nvrs()) }

    private fun groupLabel(group: ChannelGroup): String = when (group) {
        ChannelGroup.None -> getString(R.string.cameras_no_group)
        ChannelGroup.NamedAfterNvr -> getString(R.string.nvr_group_named_after, nameText())
        is ChannelGroup.Existing -> repository.findGroup(group.id)?.name ?: getString(R.string.cameras_no_group)
    }

    private fun updateGroupLabel() {
        groupButton.text = getString(R.string.nvr_group_choice, groupLabel(newChannelsGroup))
    }

    private fun chooseGroup() {
        val choices = repository.groups().map { ChannelGroup.Existing(it.id) } + ChannelGroup.NamedAfterNvr + ChannelGroup.None
        AlertDialog.Builder(this)
            .setTitle(R.string.nvr_group)
            .setSingleChoiceItems(choices.map(::groupLabel).toTypedArray(), choices.indexOf(newChannelsGroup)) { dialog, which ->
                newChannelsGroup = choices[which]
                updateGroupLabel()
                dialog.dismiss()
            }
            .show()
    }

    /** Builds the NVR from the form, or returns null and flags the first invalid field. */
    private fun readForm(): Nvr? {
        var firstError: EditText? = null
        fun error(field: EditText, message: Int) {
            field.error = getString(message)
            if (firstError == null) firstError = field
        }

        if (connection.hostText.isEmpty()) error(connection.host, R.string.error_required)
        connection.hostError()?.let { error(connection.host, it) }
        val port = connection.portNumber
        if (port == null) error(connection.port, R.string.error_port)
        val first = firstChannel.channelNumber()
        val last = lastChannel.channelNumber()
        if (first == null) error(firstChannel, R.string.error_channel)
        if (last == null) error(lastChannel, R.string.error_channel)
        if (first != null && last != null && last < first) error(lastChannel, R.string.error_last_channel)
        firstError?.requestFocus()
        if (firstError != null || port == null || first == null || last == null) return null
        return Nvr(
            id = nvrId,
            name = nameText(),
            brand = brand,
            host = connection.hostText,
            port = port,
            username = connection.usernameText,
            password = connection.passwordText,
            firstChannel = first,
            lastChannel = last,
        )
    }

    private fun EditText.channelNumber(): Int? =
        text.toString().toIntOrNull()?.takeIf { it in Camera.MIN_CHANNEL..Camera.MAX_CHANNEL }

    // endregion

    // region Channels

    /** The typed channel range, or null while it is not a valid one. */
    private fun typedChannels(): IntRange? {
        val first = firstChannel.channelNumber() ?: return null
        val last = lastChannel.channelNumber() ?: return null
        return (first..last).takeIf { !it.isEmpty() }
    }

    private fun isOn(channel: Int, cameras: List<Camera>): Boolean = switched[channel]
        ?: cameras.filter { it.channel == channel }.takeIf { it.isNotEmpty() }?.any { !it.hiddenFromLive }
        // A channel of the saved range without a camera was left off; one new to the range starts on.
        ?: (existing?.channels?.contains(channel) != true)

    private fun shownChannels(channels: IntRange): Set<Int> {
        val cameras = repository.data().camerasOf(nvrId)
        return channels.filterTo(HashSet()) { isOn(it, cameras) }
    }

    /** One row per channel. While the range is being typed and is not valid, the rows stay as they are. */
    private fun renderChannels() {
        val channels = typedChannels() ?: return
        val cameras = repository.data().camerasOf(nvrId)
        channelList.removeAllViews()
        val inflater = LayoutInflater.from(this)
        for (channel in channels) {
            val row = inflater.inflate(R.layout.item_channel, channelList, false) as CheckBox
            val names = cameras.filter { it.channel == channel }.joinToString { it.name }
            row.text = if (names.isEmpty()) getString(R.string.nvr_channel, channel) else getString(R.string.nvr_channel_camera, channel, names)
            row.isChecked = isOn(channel, cameras)
            row.setOnClickListener { switched[channel] = row.isChecked }
            channelList.addView(row)
        }
    }

    private fun switchAll(on: Boolean) {
        typedChannels()?.forEach { switched[it] = on }
        renderChannels()
    }

    // endregion

    // region Preview

    /** Plays the channel in the preview again, or the one [step] further, going round the range. */
    private fun preview(step: Int) {
        val nvr = readForm() ?: return
        val current = previewChannel?.takeIf { it in nvr.channels }
        val channel = when {
            current == null -> nvr.channels.firstOrNull { it in shownChannels(nvr.channels) } ?: nvr.firstChannel
            current + step > nvr.lastChannel -> nvr.firstChannel
            else -> current + step
        }
        stopPreview()
        previewChannel = channel
        previewHint.visibility = View.GONE
        previewChannelLabel.text = getString(R.string.nvr_preview_channel, channel)
        val tile = previewTile ?: TileView(this).also {
            it.isFocusable = false
            previewContainer.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            previewTile = it
        }
        val camera = nvr.camera(channel)
        tile.scaleMode = settings.scaleMode
        tile.bind(camera, 0, showName = false)
        val player = CameraPlayer(applicationContext, camera, StreamKind.SUB, settings.playback(), withAudio = false)
        previewPlayer = player
        tile.attachPlayer(player)
        player.start()
    }

    private fun stopPreview() {
        previewTile?.attachPlayer(null)
        previewPlayer?.release()
        previewPlayer = null
    }

    // endregion

    // region Save and delete

    private fun save() {
        val nvr = readForm() ?: return
        val shown = shownChannels(nvr.channels)
        if (existing == null && shown.isEmpty()) {
            Toast.makeText(this, R.string.error_no_channels, Toast.LENGTH_LONG).show()
            return
        }
        confirmRemovedChannels(nvr) {
            confirmCombining(nvr) { combine ->
                repository.saveNvr(nvr, shown, newChannelsGroup, combine)
                finish()
            }
        }
    }

    /** Asks before a smaller channel range deletes cameras. */
    private fun confirmRemovedChannels(nvr: Nvr, onConfirmed: () -> Unit) {
        val removed = repository.data().camerasOutsideRange(nvr)
        if (removed.isEmpty()) return onConfirmed()
        AlertDialog.Builder(this)
            .setMessage(resources.getQuantityString(R.plurals.nvr_remove_channels, removed.size, removed.size, removed.joinToString { it.name }))
            .setPositiveButton(R.string.camera_delete) { _, _ -> onConfirmed() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** When the address is new and other entries use it too, asks whether to make them part of this NVR. */
    private fun confirmCombining(nvr: Nvr, onAnswer: (combine: Boolean) -> Unit) {
        val addressChanged = existing?.isSameDevice(nvr.brand, nvr.host, nvr.port) != true
        if (!addressChanged || !repository.data().hasOthersOnDeviceOf(nvr)) return onAnswer(false)
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.nvr_combine, nvrAddress(nvr)))
            .setPositiveButton(R.string.nvr_combine_yes) { _, _ -> onAnswer(true) }
            .setNeutralButton(R.string.nvr_combine_no) { _, _ -> onAnswer(false) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun confirmDelete() {
        val nvr = existing ?: return
        val count = repository.data().camerasOf(nvr.id).size
        AlertDialog.Builder(this)
            .setMessage(resources.getQuantityString(R.plurals.nvr_delete_confirm, count, count, nvr.name))
            .setPositiveButton(R.string.camera_delete) { _, _ ->
                repository.deleteNvr(nvr.id)
                finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    // endregion

    companion object {
        /** The NVR to edit; without it, a new one is added. */
        const val EXTRA_NVR_ID = "nvr_id"

        /** For a new NVR: the id of the group its cameras go to by default. */
        const val EXTRA_GROUP_ID = "group_id"

        private const val STATE_ID = "id"
        private const val STATE_BRAND = "brand"
        private const val STATE_GROUP = "group"
        private const val STATE_NEW_GROUP = "new_group"
        private const val STATE_ON = "on"
        private const val STATE_OFF = "off"
    }
}
