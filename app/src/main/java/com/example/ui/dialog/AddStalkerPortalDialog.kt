package com.example.ui.dialog

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import com.example.R
import com.example.data.stalker.StalkerPortalClient
import com.example.ui.util.FocusUtils
import com.example.ui.util.MobileScreenHelper

class AddStalkerPortalDialog(
    private val context: Context,
    private val initialUrl: String = "",
    private val initialMac: String = "",
    private val initialName: String = "",
    private val onAddPortal: (name: String, portalUrl: String, macAddress: String) -> Unit
) {

    private val dialog: Dialog = Dialog(context, R.style.Theme_ZenTV_Dialog)

    init {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_add_stalker_portal, null)
        dialog.setContentView(view)

        val etUrl: EditText = view.findViewById(R.id.et_stalker_portal_url)
        val etMac: EditText = view.findViewById(R.id.et_stalker_mac)
        val etName: EditText = view.findViewById(R.id.et_stalker_name)
        val btnCancel: Button = view.findViewById(R.id.btn_stalker_cancel)
        val btnSave: Button = view.findViewById(R.id.btn_stalker_save)

        if (initialUrl.isNotBlank()) etUrl.setText(initialUrl)
        if (initialMac.isNotBlank()) etMac.setText(initialMac)
        if (initialName.isNotBlank()) etName.setText(initialName)

        FocusUtils.applyFocusHighlight(btnCancel, scale = 1.0f, elevationDp = 2f)
        FocusUtils.applyPressFeedback(btnCancel)
        FocusUtils.applyFocusHighlight(btnSave, scale = 1.0f, elevationDp = 2f)
        FocusUtils.applyPressFeedback(btnSave)

        btnCancel.setOnClickListener { dialog.dismiss() }

        btnSave.setOnClickListener {
            val normalizedUrl = StalkerPortalClient.normalizePortalInput(etUrl.text.toString())
            if (normalizedUrl.isBlank() || StalkerPortalClient.extractPortalOrigin(normalizedUrl).isBlank()) {
                Toast.makeText(context, "Please enter a valid Stalker portal URL", Toast.LENGTH_SHORT).show()
                etUrl.requestFocus()
                return@setOnClickListener
            }

            val normalizedMac = StalkerPortalClient.normalizeMac(etMac.text.toString())
            if (normalizedMac == null) {
                Toast.makeText(
                    context,
                    "Enter a valid 12-hex MAC address (e.g. 00:1A:79:XX:XX:XX)",
                    Toast.LENGTH_SHORT
                ).show()
                etMac.requestFocus()
                return@setOnClickListener
            }

            val name = etName.text.toString().trim().ifEmpty {
                StalkerPortalClient.deriveDefaultPortalName(normalizedUrl)
            }

            dialog.dismiss()
            onAddPortal(name, normalizedUrl, normalizedMac)
        }
    }

    fun show() {
        dialog.show()
        dialog.window?.let { window ->
            MobileScreenHelper.applyImmersiveFullscreen(window, context)
            val dm = context.resources.displayMetrics
            val targetWidth = minOf((540 * dm.density).toInt(), (dm.widthPixels * 0.92f).toInt())
            val maxHeight = (dm.heightPixels * 0.90f).toInt()
            window.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
            window.decorView.post {
                if (window.decorView.height > maxHeight) {
                    window.setLayout(targetWidth, maxHeight)
                }
            }
        }
    }
}
