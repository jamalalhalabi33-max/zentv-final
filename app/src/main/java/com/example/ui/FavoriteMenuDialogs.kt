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
        onMove: (() -> Unit)? = null,
        removeLabelRes: Int? = null,
        onRemove: () -> Unit
    ) {
        val view = activity.layoutInflater.inflate(R.layout.dialog_favorite_options, null)
        val tvTitle = view.findViewById<TextView>(R.id.tv_fav_options_title)
        val tvSubtitle = view.findViewById<TextView>(R.id.tv_fav_options_subtitle)
        val btnImage = view.findViewById<View>(R.id.btn_fav_opt_image)
        val btnRename = view.findViewById<View>(R.id.btn_fav_opt_rename)
        val tvRenameLabel = view.findViewById<TextView>(R.id.tv_fav_opt_rename_label)
        val btnMove = view.findViewById<View>(R.id.btn_fav_opt_move)
        val btnRemove = view.findViewById<View>(R.id.btn_fav_opt_remove)
        val tvRemoveLabel = view.findViewById<TextView>(R.id.tv_fav_opt_remove_label)
        val btnCancel = view.findViewById<Button>(R.id.btn_fav_opt_cancel)

        tvTitle.text = title
        tvSubtitle.text = subtitle
        tvSubtitle.visibility = if (subtitle.isBlank()) View.GONE else View.VISIBLE

        if (isCategory || onChangeImage == null) {
            btnImage.visibility = View.GONE
            tvRenameLabel.setText(R.string.fav_opt_rename_category)
            tvRemoveLabel.setText(removeLabelRes ?: R.string.fav_opt_remove_category)
        } else {
            btnImage.visibility = View.VISIBLE
            tvRenameLabel.setText(R.string.fav_opt_rename_channel)
            tvRemoveLabel.setText(removeLabelRes ?: R.string.fav_opt_remove_channel)
        }

        btnMove.visibility = if (!isCategory && onMove != null) View.VISIBLE else View.GONE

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
        btnMove.setOnClickListener {
            dialog.dismiss()
            onMove?.invoke()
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

    fun showMoveToCategoryDialog(
        activity: Activity,
        channelName: String,
        destinations: List<com.example.data.db.FavoriteCategoryDestination>,
        onSelect: (com.example.data.db.FavoriteCategoryDestination) -> Unit
    ) {
        if (destinations.isEmpty()) {
            Toast.makeText(activity, R.string.fav_move_no_other_categories, Toast.LENGTH_SHORT).show()
            return
        }
        val density = activity.resources.displayMetrics.density
        val dp = { v: Int -> (v * density).toInt() }

        val root = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_dialog)
            setPadding(dp(20), dp(18), dp(20), dp(16))
        }

        val tvTitle = TextView(activity).apply {
            text = activity.getString(R.string.fav_move_dialog_title)
            setTextColor(androidx.core.content.ContextCompat.getColor(activity, R.color.zen_gold))
            textSize = 16f
            setTypeface(androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.unbounded), android.graphics.Typeface.BOLD)
        }
        val tvSub = TextView(activity).apply {
            text = channelName
            setTextColor(androidx.core.content.ContextCompat.getColor(activity, R.color.zen_text_secondary))
            textSize = 12f
            setPadding(0, dp(3), 0, dp(12))
            setTypeface(androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.space_grotesk))
        }
        root.addView(tvTitle)
        root.addView(tvSub)

        val scroll = android.widget.ScrollView(activity).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                val maxH = (activity.resources.displayMetrics.heightPixels * 0.55f).toInt().coerceAtLeast(dp(180))
                if (destinations.size > 5) height = maxH
            }
        }
        val listContainer = android.widget.LinearLayout(activity).apply {
            orientation = android.widget.LinearLayout.VERTICAL
        }
        scroll.addView(listContainer)
        root.addView(scroll)

        val dialog = AlertDialog.Builder(activity, R.style.Theme_ZenTV_Dialog)
            .setView(root)
            .create()

        var firstRow: View? = null
        val grotesk = androidx.core.content.res.ResourcesCompat.getFont(activity, R.font.space_grotesk)
        val primaryColor = androidx.core.content.ContextCompat.getColor(activity, R.color.zen_text_primary)
        val secondaryColor = androidx.core.content.ContextCompat.getColor(activity, R.color.zen_text_secondary)

        for ((idx, dest) in destinations.withIndex()) {
            val row = android.widget.LinearLayout(activity).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_settings_row)
                isFocusable = true
                isClickable = true
                setPadding(dp(14), dp(10), dp(14), dp(10))
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (idx > 0) topMargin = dp(8)
                }
            }
            val rowTitle = TextView(activity).apply {
                text = dest.title
                setTextColor(primaryColor)
                textSize = 14.5f
                setTypeface(grotesk, android.graphics.Typeface.BOLD)
            }
            row.addView(rowTitle)
            if (dest.subtitle.isNotBlank()) {
                val rowSub = TextView(activity).apply {
                    text = "${dest.sourceType} • ${dest.subtitle}"
                    setTextColor(secondaryColor)
                    textSize = 11.5f
                    setTypeface(grotesk)
                }
                row.addView(rowSub)
            }
            row.setOnClickListener {
                dialog.dismiss()
                onSelect(dest)
            }
            if (firstRow == null) firstRow = row
            listContainer.addView(row)
        }

        val btnRow = android.widget.LinearLayout(activity).apply {
            gravity = android.view.Gravity.END
            setPadding(0, dp(14), 0, 0)
        }
        val btnCancel = Button(activity).apply {
            text = activity.getString(R.string.gemini_btn_cancel)
            setBackgroundResource(R.drawable.bg_button_secondary)
            setTextColor(secondaryColor)
            textSize = 12.5f
            isAllCaps = false
            setTypeface(grotesk, android.graphics.Typeface.BOLD)
            isFocusable = true
            setPadding(dp(16), 0, dp(16), 0)
            minHeight = dp(44)
            setOnClickListener { dialog.dismiss() }
        }
        btnRow.addView(btnCancel)
        root.addView(btnRow)

        dialog.show()
        styleDialogWindow(activity, dialog, maxWidthDp = 460)
        firstRow?.requestFocus()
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
