package com.droidbeaver.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import android.os.TransactionTooLargeException

const val MAX_CLIPBOARD_BYTES = 350_000
private const val EXTRA_IS_SENSITIVE_COMPAT = "android.content.extra.IS_SENSITIVE"

fun copyToClipboard(
    context: Context,
    label: String,
    text: String,
    sensitive: Boolean = true
): Boolean {
    if (text.length > MAX_CLIPBOARD_BYTES) return false
    if (text.length > MAX_CLIPBOARD_BYTES / 3 &&
        text.toByteArray(Charsets.UTF_8).size > MAX_CLIPBOARD_BYTES
    ) {
        return false
    }
    return try {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        val clip = ClipData.newPlainText(label, text)
        if (sensitive) {
            val extras = clip.description.extras ?: PersistableBundle()
            extras.putBoolean(EXTRA_IS_SENSITIVE_COMPAT, true)
            clip.description.extras = extras
        }
        cm.setPrimaryClip(clip)
        true
    } catch (_: TransactionTooLargeException) {
        false
    } catch (_: RuntimeException) {
        false
    }
}
