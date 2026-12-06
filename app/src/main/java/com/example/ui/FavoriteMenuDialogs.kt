package com.example.ui

import android.app.Activity
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.example.R
import com.example.data.image.TvImageLoader
import com.example.ui.util.MobileScreenHelper

/**
 * Obsidian Gold context menus and input dialogs for Favorites (channels & categories).
 */
internal object FavoriteMenuDialogs {

    fun showOptionsMenu(
        activity: Activity,
        title: String,
        subtitle: String,
        isCategory: Boolean,
        onChangeImage: (() -> Unit)? = null,
        onRename: () -> Unit,
        onRemove: () -> Unit
    ) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_favorite_options, null)
        val tvTitle = view.findViewById<TextView>(R.id.tv_fav_options_title)
        val tvSubtitle = view.findViewById<TextView>(R.id.tv_fav_options_subtitle)
        val btnImage = view.findViewById<View>(R.id.btn_fav_opt_image)
        val btnRename = view.findViewById<View>(R.id.btn_fav_opt_rename)
        val tvRenameLabel = view.findViewById<TextView>(R.id.tv_fav_opt_rename_label)
        val btnRemove = view.findViewById<View>(R.id.btn_fav_opt_remove)
        val tvRemoveLabel = view.findViewById<TextView>(R.id.tv_fav_opt_remove_label)
        val btnCancel = view.findViewById<Button>(R.id.btn_fav_opt_cancel)

        tvTitle.text = title
        tvSubtitle.text = subtitle
        tvSubtitle.visibility = if (subtitle.isBlank()) View.GONE else View.VISIBLE

        if (isCategory || onChangeImage == null) {
            btnImage.visibility = View.GONE
            tvRenameLabel.setText(R.string.fav_opt_rename_category)
            tvRemoveLabel.setText(R.string.fav_opt_remove_category)
        } else {
            btnImage.visibility = View.VISIBLE
            tvRenameLabel.setText(R.string.fav_opt_rename_channel)
            tvRemoveLabel.setText(R.string.fav_opt_remove_channel)
        }

        val dialog = AlertDialog.Builder(activity, R.style.Theme_ZenTV_Dialog)
            .setView(view)
            .create()

        btnImage.setOnClickListener {
            dialog.dismiss()
            onChangeImage?.invoke()
        }
        btnRename.setOnClickListener {
            dialog.dismiss()
            onRename()
        }
        btnRemove.setOnClickListener {
            dialog.dismiss()
            onRemove()
        }
        btnCancel.setOnClickListener { dialog.dismiss() }

        dialog.show()
        styleDialogWindow(activity, dialog, maxWidthDp = 460)
        if (btnImage.visibility == View.VISIBLE) {
            btnImage.requestFocus()
        } else {
            btnRename.requestFocus()
        }
    }

    fun showRenameDialog(
        activity: Activity,
        dialogTitle: String,
        inputLabel: String,
        currentName: String,
        onSave: (String) -> Unit
    ) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_rename_source, null)
        val tvTitle = view.findViewById<TextView>(R.id.tv_rename_dialog_title)
        val tvLabel = view.findViewById<TextView>(R.id.tv_rename_input_label)
        val etName = view.findViewById<EditText>(R.id.et_rename_value)
        val btnCancel = view.findViewById<Button>(R.id.btn_rename_cancel)
        val btnSave = view.findViewById<Button>(R.id.btn_rename_save)

        tvTitle.text = dialogTitle
        tvLabel.text = inputLabel
        etName.setText(currentName)
        etName.setSelection(currentName.length)

        val dialog = AlertDialog.Builder(activity, R.style.Theme_ZenTV_Dialog)
            .setView(view)
            .create()

        val submit = {
            val trimmed = etName.text.toString().trim()
            if (trimmed.isNotEmpty() && trimmed != currentName) {
                onSave(trimmed)
            }
            dialog.dismiss()
        }

        etName.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else {
                false
            }
        }
        etName.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN) {
                btnSave.requestFocus()
                true
            } else {
                false
            }
        }
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnSave.setOnClickListener { submit() }

        dialog.show()
        styleDialogWindow(activity, dialog, maxWidthDp = 460, adjustResize = true)
        etName.requestFocus()
    }

    fun showChangeImageDialog(
        activity: Activity,
        channelName: String,
        currentLogoUrl: String?,
        onSaveImageUrl: (String) -> Unit
    ) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_change_fav_image, null)
        val tvChannelName = view.findViewById<TextView>(R.id.tv_fav_img_channel_name)
        val ivPreview = view.findViewById<ImageView>(R.id.iv_fav_img_preview)
        val etUrl = view.findViewById<EditText>(R.id.et_fav_img_url)
        val btnCancel = view.findViewById<Button>(R.id.btn_fav_img_cancel)
        val btnSave = view.findViewById<Button>(R.id.btn_fav_img_save)

        tvChannelName.text = channelName
        val initial = currentLogoUrl?.trim().orEmpty()
        etUrl.setText(initial)
        etUrl.setSelection(initial.length)

        val loader = TvImageLoader.get(activity)
        loader.load(ivPreview, initial.takeIf { it.isNotEmpty() })

        etUrl.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val candidate = s?.toString()
                if (loader.isSupportedImageUrl(candidate)) {
                    loader.load(ivPreview, candidate)
                }
            }
        })

        val dialog = AlertDialog.Builder(activity, R.style.Theme_ZenTV_Dialog)
            .setView(view)
            .create()

        val submit = {
            val raw = etUrl.text.toString()
            val normalized = TvImageLoader.normalizeImageUrl(raw)
            if (normalized == null || !loader.isSupportedImageUrl(normalized)) {
                Toast.makeText(activity, R.string.fav_image_invalid_url, Toast.LENGTH_SHORT).show()
            } else {
                onSaveImageUrl(normalized)
                dialog.dismiss()
            }
        }

        etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit()
                true
            } else {
                false
            }
        }
        etUrl.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN && event.action == KeyEvent.ACTION_DOWN) {
                btnSave.requestFocus()
                true
            } else {
                false
            }
        }
        btnCancel.setOnClickListener { dialog.dismiss() }
        btnSave.setOnClickListener { submit() }

        dialog.show()
        styleDialogWindow(activity, dialog, maxWidthDp = 480, adjustResize = true)
        etUrl.requestFocus()
    }

    private fun styleDialogWindow(
        activity: Activity,
        dialog: AlertDialog,
        maxWidthDp: Int,
        adjustResize: Boolean = false
    ) {
        dialog.window?.let { window ->
            window.setBackgroundDrawableResource(android.R.color.transparent)
            if (adjustResize) {
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
            MobileScreenHelper.applyImmersiveFullscreen(window, activity)
            val dm = activity.resources.displayMetrics
            val targetWidth = minOf((maxWidthDp * dm.density).toInt(), (dm.widthPixels * 0.90f).toInt())
            window.setLayout(targetWidth, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }
}
