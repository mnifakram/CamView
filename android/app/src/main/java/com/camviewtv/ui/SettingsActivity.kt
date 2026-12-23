package com.camviewtv.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.camviewtv.BuildConfig
import com.camviewtv.R
import com.camviewtv.data.AppSettings
import com.camviewtv.data.ScaleMode
import com.camviewtv.player.QualityMode
import com.camviewtv.security.PinStore

/** Preferences, as a list of rows: OK opens a choice or toggles the value. */
class SettingsActivity : Activity() {

    private lateinit var settings: AppSettings
    private lateinit var list: LinearLayout
    private lateinit var pinStore: PinStore

    private class Row(val title: Int, val value: () -> String, val description: (() -> String)? = null, val onClick: (() -> Unit)?)

    private val rows: List<Row> by lazy {
        listOf(
            Row(R.string.setting_quality, { getString(settings.quality.labelRes) }, { getString(settings.quality.descriptionRes) }) {
                val modes = QualityMode.entries
                choose(R.string.setting_quality, modes.map { getString(it.labelRes) }, modes.indexOf(settings.quality)) {
                    settings.quality = modes[it]
                }
            },
            Row(R.string.setting_transport, {
                getString(if (settings.forceTcp) R.string.setting_transport_tcp else R.string.setting_transport_udp)
            }) { settings.forceTcp = !settings.forceTcp },
            Row(R.string.setting_scale, { getString(settings.scaleMode.labelRes) }) {
                settings.scaleMode = if (settings.scaleMode == ScaleMode.FIT) ScaleMode.STRETCH else ScaleMode.FIT
            },
            Row(R.string.setting_names, { onOff(settings.showNames) }) { settings.showNames = !settings.showNames },
            Row(R.string.setting_audio, { onOff(settings.audioInFullScreen) }) {
                settings.audioInFullScreen = !settings.audioInFullScreen
            },
            Row(R.string.setting_tour, { tourLabel(settings.pageTourSeconds) }) {
                val choices = AppSettings.TOUR_CHOICES
                choose(R.string.setting_tour, choices.map(::tourLabel), choices.indexOf(settings.pageTourSeconds)) {
                    settings.pageTourSeconds = choices[it]
                }
            },
            Row(R.string.setting_boot, { onOff(settings.startOnBoot) }, { getString(R.string.setting_boot_description) }) {
                settings.startOnBoot = !settings.startOnBoot
            },
            Row(R.string.setting_pin, { onOff(pinStore.isPinSet) }, {
                getString(if (pinStore.isPinSet) R.string.setting_pin_description_on else R.string.setting_pin_description_off)
            }) { choosePinAction() },
            Row(R.string.setting_version, { BuildConfig.VERSION_NAME }, onClick = null),
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        settings = AppSettings(this)
        pinStore = PinStore(this)
        list = findViewById(R.id.list)
        val inflater = LayoutInflater.from(this)
        for (row in rows) {
            val view = inflater.inflate(R.layout.item_setting, list, false)
            view.findViewById<TextView>(R.id.title).setText(row.title)
            if (row.onClick == null) {
                view.isFocusable = false
                view.isClickable = false
            } else {
                view.setOnClickListener {
                    row.onClick.invoke()
                    refresh()
                }
            }
            list.addView(view)
        }
        list.getChildAt(0).requestFocus()
    }

    override fun onStart() {
        super.onStart()
        // Also after returning from the PIN screen.
        refresh()
    }

    private fun refresh() {
        rows.forEachIndexed { index, row ->
            val view = list.getChildAt(index)
            view.findViewById<TextView>(R.id.value).text = row.value()
            val description = view.findViewById<TextView>(R.id.description)
            val text = row.description?.invoke()
            description.text = text
            description.visibility = if (text == null) View.GONE else View.VISIBLE
        }
    }

    private fun choose(title: Int, labels: List<String>, selected: Int, onChosen: (Int) -> Unit) {
        AlertDialog.Builder(this)
            .setTitle(title)
            .setSingleChoiceItems(labels.toTypedArray(), selected) { dialog, which ->
                onChosen(which)
                refresh()
                dialog.dismiss()
            }
            .show()
    }

    private fun choosePinAction() {
        if (!pinStore.isPinSet) {
            startActivity(PinActivity.intent(this, PinActivity.Mode.SET))
            return
        }
        val actions = listOf(R.string.setting_pin_change to PinActivity.Mode.CHANGE, R.string.setting_pin_turn_off to PinActivity.Mode.REMOVE)
        AlertDialog.Builder(this)
            .setTitle(R.string.setting_pin)
            .setItems(actions.map { getString(it.first) }.toTypedArray()) { _, which ->
                startActivity(PinActivity.intent(this, actions[which].second))
            }
            .show()
    }

    private fun onOff(value: Boolean) = getString(if (value) R.string.on else R.string.off)

    private fun tourLabel(seconds: Int) =
        if (seconds == 0) getString(R.string.setting_tour_off) else resources.getQuantityString(R.plurals.setting_tour_seconds, seconds, seconds)
}
