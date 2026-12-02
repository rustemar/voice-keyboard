package com.tyraen.voicekeyboard.feature.setup

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.core.os.bundleOf
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ViewModelProvider
import com.tyraen.voicekeyboard.R

class AppKeyboardPickerDialog : AppCompatDialogFragment() {
    internal companion object {
        const val TAG = "app_keyboard_picker"
        const val PACKAGE = "package"
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val builder = AlertDialog.Builder(requireContext())
        val inflater = LayoutInflater.from(builder.context)
        val content = inflater.inflate(R.layout.dialog_app_keyboard_picker, null)
        val search = content.findViewById<EditText>(R.id.appKeyboardSearch)
        val list = content.findViewById<ListView>(R.id.appKeyboardChoices)
        val loading = content.findViewById<View>(R.id.appKeyboardLoading)
        val status = content.findViewById<TextView>(R.id.appKeyboardPickerStatus)
        val adapter = AppChoiceAdapter(inflater)
        list.adapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            val pkg = adapter.getItem(position).packageName
            parentFragmentManager.setFragmentResult(TAG, bundleOf(PACKAGE to pkg))
            dismiss()
        }

        val model = ViewModelProvider(this)[AppKeyboardPickerModel::class.java]
        fun render() {
            val result = model.choices.value
            val apps = result?.getOrNull().orEmpty()
            adapter.submit(apps.matchingAppQuery(search.text))
            list.isVisible = adapter.count > 0
            loading.isVisible = result == null
            status.isVisible = adapter.count == 0
            if (status.isVisible) {
                status.setText(when {
                    result == null -> R.string.app_keyboard_loading
                    result.isFailure -> R.string.app_keyboard_load_failed
                    apps.isEmpty() -> R.string.app_keyboard_no_apps
                    else -> R.string.app_keyboard_no_matches
                })
            }
        }
        search.doAfterTextChanged {
            render()
            list.setSelection(0)
        }
        model.choices.observe(this) { render() }
        model.load(requireContext().applicationContext, resources.configuration.locales[0])
        render()

        return builder.setTitle(R.string.app_keyboard_add)
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .create().apply {
                // Repeated taps on Add can land on the backdrop before the user sees the dialog.
                setCanceledOnTouchOutside(false)
                window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                    WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            }
    }
}

private class AppChoiceAdapter(private val inflater: LayoutInflater) : BaseAdapter() {
    private var apps: List<AppKeyboardChoice> = emptyList()

    fun submit(newApps: List<AppKeyboardChoice>) {
        apps = newApps
        notifyDataSetChanged()
    }

    override fun getCount() = apps.size
    override fun getItem(position: Int) = apps[position]
    override fun getItemId(position: Int) = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val row = convertView ?: inflater.inflate(android.R.layout.simple_list_item_2, parent, false)
        val app = getItem(position)
        row.findViewById<TextView>(android.R.id.text1).text = app.label
        row.findViewById<TextView>(android.R.id.text2).text = app.packageName
        return row
    }
}
