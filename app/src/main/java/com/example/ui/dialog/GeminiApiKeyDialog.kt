package com.example.ui.dialog

import android.app.Dialog
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.example.R
import com.example.ai.GeminiSubtitleTranslator
import com.example.ui.util.FocusUtils
import com.example.ui.util.MobileScreenHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class GeminiApiKeyDialog(
    private val context: Context,
    initialKey: String,
    private val testEndpointOverride: String? = null,
    private val onSaveKey: (String) -> Unit
) {
    private val dialog: Dialog = Dialog(context, R.style.Theme_ZenTV_Dialog)
    private val dialogScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var testJob: Job? = null

    val etApiKey: EditText
    val btnCancel: Button
    val btnTest: Button
    val btnSave: Button
    val statusRow: LinearLayout
    val progressTest: ProgressBar
    val tvStatus: TextView

    init {
        val view = LayoutInflater.from(context).inflate(R.layout.dialog_gemini_api_key, null)
        dialog.setContentView(view)

        etApiKey = view.findViewById(R.id.et_gemini_api_key)
        btnCancel = view.findViewById(R.id.btn_gemini_cancel)
        btnTest = view.findViewById(R.id.btn_gemini_test)
        btnSave = view.findViewById(R.id.btn_gemini_save)
        statusRow = view.findViewById(R.id.ll_gemini_status_row)
        progressTest = view.findViewById(R.id.pb_gemini_test)
        tvStatus = view.findViewById(R.id.tv_gemini_test_status)

        if (initialKey.isNotBlank()) {
            etApiKey.setText(initialKey)
            etApiKey.setSelection(initialKey.length)
        }

        FocusUtils.applyFocusHighlight(btnCancel, scale = 1.0f, elevationDp = 2f)
        FocusUtils.applyPressFeedback(btnCancel)
        FocusUtils.applyFocusHighlight(btnTest, scale = 1.0f, elevationDp = 2f)
        FocusUtils.applyPressFeedback(btnTest)
        FocusUtils.applyFocusHighlight(btnSave, scale = 1.0f, elevationDp = 2f)
        FocusUtils.applyPressFeedback(btnSave)

        dialog.setOnDismissListener {
            testJob?.cancel()
            dialogScope.cancel()
            if (context is android.app.Activity) {
                MobileScreenHelper.applyImmersiveFullscreen(context.window, context)
            }
        }

        btnCancel.setOnClickListener { dialog.dismiss() }

        btnTest.setOnClickListener {
            val candidateKey = etApiKey.text.toString().trim()
            if (candidateKey.isEmpty()) {
                showStatus("Please enter your Gemini API key first.", isError = true, loading = false)
                etApiKey.requestFocus()
                return@setOnClickListener
            }
            runKeyTest(candidateKey)
        }

        btnSave.setOnClickListener {
            val keyToSave = etApiKey.text.toString().trim()
            onSaveKey(keyToSave)
            val toastMsg = if (keyToSave.isNotEmpty()) {
                "Gemini API key saved"
            } else {
                "Gemini API key cleared"
            }
            Toast.makeText(context, toastMsg, Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }
    }

    private fun runKeyTest(candidateKey: String) {
        testJob?.cancel()
        btnTest.isEnabled = false
        btnSave.isEnabled = false
        showStatus(context.getString(R.string.gemini_testing), isError = false, loading = true)

        testJob = dialogScope.launch {
            val result = GeminiSubtitleTranslator.testApiKey(
                apiKey = candidateKey,
                endpointOverride = testEndpointOverride
            )
            btnTest.isEnabled = true
            btnSave.isEnabled = true

            result.fold(
                onSuccess = { msg ->
                    showStatus(msg, isError = false, loading = false)
                },
                onFailure = { err ->
                    val detail = err.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: "Connection failed. Verify API key and internet."
                    showStatus(detail, isError = true, loading = false)
                }
            )
        }
    }

    private fun showStatus(text: String, isError: Boolean, loading: Boolean) {
        statusRow.visibility = View.VISIBLE
        progressTest.visibility = if (loading) View.VISIBLE else View.GONE
        tvStatus.text = text
        val color = when {
            loading -> ContextCompat.getColor(context, R.color.zen_text_secondary)
            isError -> 0xFFFF6B6B.toInt()
            else -> ContextCompat.getColor(context, R.color.zen_gold)
        }
        tvStatus.setTextColor(color)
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
