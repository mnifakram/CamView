package com.camviewtv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView
import com.camviewtv.R
import com.camviewtv.data.AppSettings
import com.camviewtv.data.CameraRepository
import com.camviewtv.model.Brand
import com.camviewtv.model.Camera
import com.camviewtv.model.CameraGroup
import com.camviewtv.model.RtspUrl
import com.camviewtv.model.StreamKind
import com.camviewtv.player.CameraPlayer
import com.camviewtv.ui.ConnectionFields.Companion.asciiNumber

/**
 * Adds or edits one camera, with a live preview to check the address and password before saving.
 * A new camera is added to the group given by [EXTRA_GROUP_ID] and named after it. A channel of an
 * NVR only has its name and channel here: its address and login are edited on the NVR.
 */
class CameraEditActivity : Activity() {

    private lateinit var repository: CameraRepository
    private lateinit var settings: AppSettings

    private lateinit var name: EditText
    private lateinit var brandButton: TextView
    private lateinit var brandHelp: TextView
    private lateinit var presetFields: View
    private lateinit var connection: ConnectionFields
    private lateinit var channel: EditText
    private lateinit var mainUrlLabel: TextView
    private lateinit var mainUrl: EditText
    private lateinit var subUrlLabel: TextView
    private lateinit var subUrl: EditText
    private lateinit var resolved: TextView
    private lateinit var previewContainer: FrameLayout
    private lateinit var previewHint: View

    private var existing: Camera? = null

    /** The group a new camera is added to (an edited camera keeps its own). */
    private var newCameraGroup: CameraGroup? = null
    private var brand: Brand = Brand.REOLINK
    private var previewTile: TileView? = null
    private var previewPlayer: CameraPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera_edit)
        repository = CameraRepository.get(this)
        settings = AppSettings(this)

        name = findViewById(R.id.name)
        brandButton = findViewById(R.id.brand)
        brandHelp = findViewById(R.id.brand_help)
        presetFields = findViewById(R.id.preset_fields)
        connection = ConnectionFields(this)
        channel = findViewById(R.id.channel)
        mainUrlLabel = findViewById(R.id.main_url_label)
        mainUrl = findViewById(R.id.main_url)
        subUrlLabel = findViewById(R.id.sub_url_label)
        subUrl = findViewById(R.id.sub_url)
        resolved = findViewById(R.id.resolved)
        previewContainer = findViewById(R.id.preview_container)
        previewHint = findViewById(R.id.preview_hint)

        existing = intent.getStringExtra(EXTRA_CAMERA_ID)?.let(repository::find)
        if (existing == null) newCameraGroup = repository.findGroup(intent.getStringExtra(EXTRA_GROUP_ID))
        val title = findViewById<TextView>(R.id.title)
        when {
            existing != null -> title.setText(R.string.edit_title_existing)
            newCameraGroup != null -> title.text = getString(R.string.edit_title_new_in_group, newCameraGroup?.name)
            else -> title.setText(R.string.edit_title_new)
        }
        findViewById<View>(R.id.delete).visibility = if (existing == null) View.GONE else View.VISIBLE

        if (savedInstanceState == null) fill(existing) else brand = Brand.fromId(savedInstanceState.getString(STATE_BRAND))
        applyBrand()
        applyNvr()

        brandButton.setOnClickListener { chooseBrand() }
        findViewById<View>(R.id.test_main).setOnClickListener { preview(StreamKind.MAIN) }
        findViewById<View>(R.id.test_sub).setOnClickListener { preview(StreamKind.SUB) }
        findViewById<View>(R.id.save).setOnClickListener { save() }
        findViewById<View>(R.id.cancel).setOnClickListener { finish() }
        findViewById<View>(R.id.delete).setOnClickListener { confirmDelete() }

        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateResolved()
        }
        listOf(connection.host, connection.port, channel, connection.username, connection.password, mainUrl, subUrl)
            .forEach { it.addTextChangedListener(watcher) }

        // Keep the preview at 16:9 whatever the screen density.
        previewContainer.post {
            previewContainer.layoutParams = previewContainer.layoutParams.apply { height = previewContainer.width * 9 / 16 }
        }
        updateResolved()
        name.requestFocus()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_BRAND, brand.id)
    }

    override fun onStop() {
        super.onStop()
        stopPreview()
    }

    private fun fill(camera: Camera?) {
        if (camera == null) {
            name.setText(defaultName())
            name.setSelection(name.text.length)
            connection.fillForNewDevice()
            channel.setText(asciiNumber(1))
            return
        }
        brand = camera.brand
        name.setText(camera.name)
        connection.fill(camera.host, camera.port, camera.username, camera.password)
        channel.setText(asciiNumber(camera.channel))
        mainUrl.setText(camera.customMainUrl)
        subUrl.setText(camera.customSubUrl)
    }

    private fun chooseBrand() {
        val brands = Brand.entries
        AlertDialog.Builder(this)
            .setTitle(R.string.field_brand)
            .setSingleChoiceItems(brands.map { getString(it.labelRes) }.toTypedArray(), brands.indexOf(brand)) { dialog, which ->
                brand = brands[which]
                applyBrand()
                updateResolved()
                dialog.dismiss()
            }
            .show()
    }

    private fun applyBrand() {
        brandButton.text = getString(R.string.brand_choice, getString(brand.labelRes))
        brandHelp.setText(
            when (brand) {
                Brand.REOLINK -> R.string.brand_help_reolink
                Brand.DAHUA -> R.string.brand_help_dahua
                Brand.HIKVISION -> R.string.brand_help_hikvision
                Brand.CUSTOM -> R.string.brand_help_custom
            },
        )
        val custom = brand == Brand.CUSTOM
        presetFields.visibility = if (custom) View.GONE else View.VISIBLE
        mainUrlLabel.setText(if (custom) R.string.field_main_url else R.string.field_main_url_override)
        subUrlLabel.setText(if (custom) R.string.field_sub_url else R.string.field_sub_url_override)
    }

    /** For a channel of an NVR, shows a link to the NVR in place of the address and login. */
    private fun applyNvr() {
        val nvr = repository.findNvr(existing?.nvrId)
        val ownConnection = if (nvr == null) View.VISIBLE else View.GONE
        listOf(R.id.brand_fields, R.id.host_fields, R.id.port_fields, R.id.login_fields, R.id.url_fields).forEach {
            findViewById<View>(it).visibility = ownConnection
        }
        findViewById<View>(R.id.nvr_fields).visibility = if (nvr == null) View.GONE else View.VISIBLE
        if (nvr == null) return
        val editNvr = findViewById<TextView>(R.id.edit_nvr)
        editNvr.text = getString(R.string.row_separator, nvr.name, nvrAddress(nvr))
        editNvr.setOnClickListener {
            startActivity(Intent(this, NvrEditActivity::class.java).putExtra(NvrEditActivity.EXTRA_NVR_ID, nvr.id))
            // The NVR form can change or delete this camera, so this form would be out of date.
            finish()
        }
    }

    /** Moves credentials typed inside a URL into the username/password fields. */
    private fun extractCredentials(field: EditText) {
        val parsed = RtspUrl.parse(field.text.toString())
        if (parsed.username.isEmpty() && parsed.password.isEmpty()) return
        field.setText(parsed.url)
        connection.username.setText(parsed.username)
        connection.password.setText(parsed.password)
    }

    /** Builds a camera from the form, or returns null and flags the first invalid field. */
    private fun readForm(validate: Boolean): Camera? {
        extractCredentials(mainUrl)
        extractCredentials(subUrl)
        val custom = brand == Brand.CUSTOM
        var firstError: EditText? = null
        fun error(field: EditText, message: Int) {
            field.error = getString(message)
            if (firstError == null) firstError = field
        }

        val hostText = connection.hostText
        val mainText = mainUrl.text.toString().trim()
        val subText = subUrl.text.toString().trim()
        val channelValue = channel.text.toString().toIntOrNull()

        if (validate) {
            if (custom) {
                if (mainText.isEmpty() && subText.isEmpty()) error(mainUrl, R.string.error_need_url)
            } else {
                if (hostText.isEmpty() && mainText.isEmpty()) error(connection.host, R.string.error_required)
                connection.hostError()?.let { error(connection.host, it) }
                if (connection.portNumber == null) error(connection.port, R.string.error_port)
                if (channelValue == null || channelValue !in Camera.MIN_CHANNEL..Camera.MAX_CHANNEL) error(channel, R.string.error_channel)
            }
            if (mainText.isNotEmpty() && !RtspUrl.isRtsp(mainText)) error(mainUrl, R.string.error_url)
            if (subText.isNotEmpty() && !RtspUrl.isRtsp(subText)) error(subUrl, R.string.error_url)
            firstError?.let {
                it.requestFocus()
                return null
            }
        }

        val base = existing ?: Camera(name = "", brand = brand, groupId = newCameraGroup?.id)
        return base.copy(
            name = name.text.toString().trim().ifEmpty { existing?.name ?: defaultName() },
            brand = brand,
            host = if (custom) "" else hostText,
            port = connection.portNumber ?: RtspUrl.DEFAULT_PORT,
            channel = channelValue?.coerceIn(Camera.MIN_CHANNEL, Camera.MAX_CHANNEL) ?: 1,
            username = connection.usernameText,
            password = connection.passwordText,
            customMainUrl = mainText,
            customSubUrl = subText,
        )
    }

    private fun updateResolved() {
        val camera = readFormQuietly() ?: return
        val none = getString(R.string.resolved_none)
        resolved.text = getString(
            R.string.resolved_urls,
            camera.streamUrl(StreamKind.MAIN)?.let(RtspUrl::redact) ?: none,
            camera.streamUrl(StreamKind.SUB)?.let(RtspUrl::redact) ?: none,
        )
    }

    /** Like [readForm] but without touching the fields, for the live URL summary. */
    private fun readFormQuietly(): Camera? {
        val custom = brand == Brand.CUSTOM
        return Camera(
            name = "",
            brand = brand,
            host = if (custom) "" else connection.hostText,
            port = connection.portNumber ?: RtspUrl.DEFAULT_PORT,
            channel = channel.text.toString().toIntOrNull()?.coerceIn(Camera.MIN_CHANNEL, Camera.MAX_CHANNEL) ?: 1,
            username = connection.usernameText,
            password = connection.passwordText,
            customMainUrl = RtspUrl.parse(mainUrl.text.toString()).url,
            customSubUrl = RtspUrl.parse(subUrl.text.toString()).url,
        )
    }

    private fun preview(kind: StreamKind) {
        val camera = readForm(validate = true) ?: return
        stopPreview()
        previewHint.visibility = View.GONE
        val tile = previewTile ?: TileView(this).also {
            it.isFocusable = false
            previewContainer.addView(it, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            previewTile = it
        }
        tile.scaleMode = settings.scaleMode
        tile.bind(camera, 0, showName = false)
        // Plays exactly the requested stream (an unset stream shows "not set" rather than the other one).
        val player = CameraPlayer(applicationContext, camera, kind, settings.playback(), withAudio = false)
        previewPlayer = player
        tile.attachPlayer(player)
        player.start()
    }

    private fun stopPreview() {
        previewTile?.attachPlayer(null)
        previewPlayer?.release()
        previewPlayer = null
    }

    private fun save() {
        val camera = readForm(validate = true) ?: return
        repository.upsert(camera)
        finish()
    }

    private fun confirmDelete() {
        val camera = existing ?: return
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.camera_delete_confirm, camera.name))
            .setPositiveButton(R.string.camera_delete) { _, _ ->
                repository.delete(camera.id)
                finish()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** The automatic name of a new camera: "Administration 3" in a group, "Camera 3" outside one. */
    private fun defaultName(): String =
        repository.nextCameraName(newCameraGroup?.id) { getString(R.string.default_camera_name, it) }

    companion object {
        const val EXTRA_CAMERA_ID = "camera_id"

        /** For a new camera: the id of the group to add it to. */
        const val EXTRA_GROUP_ID = "group_id"
        private const val STATE_BRAND = "brand"
    }
}
