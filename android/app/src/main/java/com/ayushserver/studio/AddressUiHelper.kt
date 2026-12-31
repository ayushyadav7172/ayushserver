package com.ayushserver.studio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.BaseAdapter
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.ayushserver.studio.databinding.DialogQrCodeBinding
import com.ayushserver.studio.databinding.ItemAddressSpinnerDropdownBinding
import com.ayushserver.studio.databinding.ItemAddressSpinnerSelectedBinding

object AddressUiHelper {

    fun copyUrlToClipboard(context: Context, url: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("AyushServer URL", url))
        Toast.makeText(context, "Copied: $url", Toast.LENGTH_SHORT).show()
    }

    fun showQrDialog(
        context: Context,
        layoutInflater: LayoutInflater,
        initialEntry: ServerAddressEntry,
        addresses: List<ServerAddressEntry>,
        allowLan: Boolean
    ) {
        val dialogBinding = DialogQrCodeBinding.inflate(layoutInflater)
        var currentEntry = initialEntry

        val dialog = AlertDialog.Builder(context)
            .setView(dialogBinding.root)
            .create()
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)

        fun renderSelected(entry: ServerAddressEntry) {
            currentEntry = entry
            dialogBinding.txtQrUrl.text = entry.url
            val showLanWarn = !entry.isLoopback && !allowLan
            dialogBinding.txtQrLanWarning.visibility = if (showLanWarn) View.VISIBLE else View.GONE
            try {
                dialogBinding.imgQrCode.setImageBitmap(NetworkAddressHelper.generateQrBitmap(entry.url))
            } catch (e: Exception) {
                Toast.makeText(context, "QR generation failed: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }

        val initialIndex = addresses.indexOfFirst { it.ip == initialEntry.ip }.takeIf { it >= 0 } ?: 0
        dialogBinding.spinnerQrAddress.adapter = AddressSpinnerAdapter(context, layoutInflater, addresses, allowLan)
        dialogBinding.spinnerQrAddress.setSelection(initialIndex, false)
        dialogBinding.spinnerQrAddress.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = addresses.getOrNull(position) ?: return
                renderSelected(chosen)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        renderSelected(addresses[initialIndex])

        dialogBinding.btnQrCopyUrl.setOnClickListener {
            copyUrlToClipboard(context, currentEntry.url)
        }
        dialogBinding.btnQrClose.setOnClickListener {
            dialog.dismiss()
        }

        LiveStyle.screen(dialogBinding.root,"QrDialog")
        dialog.show()
    }
}

class AddressSpinnerAdapter(
    private val context: Context,
    private val inflater: LayoutInflater,
    private val items: List<ServerAddressEntry>,
    private val allowLan: Boolean
) : BaseAdapter() {

    override fun getCount(): Int = items.size
    override fun getItem(position: Int): ServerAddressEntry = items[position]
    override fun getItemId(position: Int): Long = position.toLong()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val viewBinding = if (convertView == null) {
            ItemAddressSpinnerSelectedBinding.inflate(inflater, parent, false)
        } else {
            ItemAddressSpinnerSelectedBinding.bind(convertView)
        }
        val item = items[position]
        viewBinding.txtSelectedNetworkType.text = item.networkType
        viewBinding.txtSelectedUrl.text = item.url
        val (label, colorRes) = reachabilityLabel(item)
        viewBinding.txtSelectedReachable.text = label
        viewBinding.txtSelectedReachable.setTextColor(ContextCompat.getColor(context, colorRes))
        return viewBinding.root
    }

    override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
        val viewBinding = if (convertView == null) {
            ItemAddressSpinnerDropdownBinding.inflate(inflater, parent, false)
        } else {
            ItemAddressSpinnerDropdownBinding.bind(convertView)
        }
        val item = items[position]
        viewBinding.txtDropNetworkType.text = item.networkType
        viewBinding.txtDropUrl.text = item.url
        val (label, colorRes) = reachabilityLabel(item)
        viewBinding.txtDropReachable.text = label
        viewBinding.txtDropReachable.setTextColor(ContextCompat.getColor(context, colorRes))
        return viewBinding.root
    }

    private fun reachabilityLabel(item: ServerAddressEntry): Pair<String, Int> {
        return when {
            item.isLoopback -> "Local / Tunnel" to R.color.status_green
            allowLan -> "LAN Active" to R.color.status_green
            else -> "LAN OFF" to R.color.status_amber
        }
    }
}
