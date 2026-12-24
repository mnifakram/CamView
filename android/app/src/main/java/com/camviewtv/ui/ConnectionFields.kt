package com.camviewtv.ui

import android.app.Activity
import android.text.InputType
import android.text.method.DigitsKeyListener
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.EditText
import com.camviewtv.R
import com.camviewtv.model.HostAddress
import com.camviewtv.model.RtspUrl
import java.util.Locale

/** The address, port and login fields that the camera form and the NVR form share. */
class ConnectionFields(private val activity: Activity) {

    val host: EditText = activity.findViewById(R.id.host)
    private val hostIsName: CheckBox = activity.findViewById(R.id.host_is_name)
    val port: EditText = activity.findViewById(R.id.port)
    val username: EditText = activity.findViewById(R.id.username)
    val password: EditText = activity.findViewById(R.id.password)

    val hostText: String get() = host.text.toString().trim()
    val usernameText: String get() = username.text.toString().trim()
    val passwordText: String get() = password.text.toString()

    /** The typed port, or null when it is not a valid one. */
    val portNumber: Int? get() = port.text.toString().toIntOrNull()?.takeIf { it in 1..65535 }

    init {
        // Set before the saved state is restored, so a restored tick switches the keyboard too.
        hostIsName.setOnCheckedChangeListener { _, isName -> applyHostKeyboard(isName) }
        applyHostKeyboard(hostIsName.isChecked)
        activity.findViewById<CheckBox>(R.id.show_password).setOnCheckedChangeListener { _, checked ->
            password.inputType = InputType.TYPE_CLASS_TEXT or
                if (checked) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
            password.setSelection(password.text.length)
        }
    }

    fun fill(host: String, port: Int, username: String, password: String) {
        // The keyboard first: the number pad's filter would drop the letters of a host name.
        hostIsName.isChecked = HostAddress.needsLetters(host)
        this.host.setText(host)
        // At the end, where a new last number is typed.
        this.host.setSelection(this.host.text.length)
        this.port.setText(asciiNumber(port))
        this.username.setText(username)
        this.password.setText(password)
    }

    fun fillForNewDevice() = fill(host = "", RtspUrl.DEFAULT_PORT, DEFAULT_USERNAME, password = "")

    /** The error to show on [host], or null when its text is empty or a valid address. */
    fun hostError(): Int? = R.string.error_ip.takeIf {
        hostText.isNotEmpty() && !hostIsName.isChecked && !HostAddress.isIpv4(hostText)
    }

    /**
     * The address field takes an IP address on the number pad (digits and dots only), or a host name
     * on the letter keyboard when the host name box is ticked.
     */
    private fun applyHostKeyboard(isName: Boolean) {
        // Changing the input type in code switches a text field to a monospace font; keep the form's own.
        val typeface = host.typeface
        if (isName) {
            host.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        } else {
            host.keyListener = DigitsKeyListener.getInstance(IP_ADDRESS_CHARACTERS)
            host.setRawInputType(InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        }
        host.typeface = typeface
        // An open keyboard only changes layout when the input restarts.
        if (host.hasFocus()) activity.getSystemService(InputMethodManager::class.java)?.restartInput(host)
    }

    companion object {
        private const val IP_ADDRESS_CHARACTERS = "0123456789."

        /** The factory account name on Reolink, Dahua and Hikvision devices. */
        private const val DEFAULT_USERNAME = "admin"

        /** Ports and channels are technical values: always ASCII digits, whatever the TV's language. */
        fun asciiNumber(value: Int): String = String.format(Locale.ROOT, "%d", value)
    }
}
