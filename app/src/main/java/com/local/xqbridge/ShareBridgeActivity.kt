package com.local.xqbridge

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import java.io.File

class ShareBridgeActivity : Activity() {

    companion object {
        private const val TAG = "XQBridge"
        const val EXTRA_CAPTURED_URI = "extra_captured_uri"
        const val EXTRA_CAPTURED_TEXT = "extra_captured_text"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)
        finish()
    }

    private fun handleIncomingIntent(incoming: Intent?) {
        if (incoming == null) return

        val action = incoming.action
        val dataUri: Uri? = incoming.data

        if (action == Intent.ACTION_VIEW && dataUri != null && dataUri.scheme == "mqqapi") {
            val captured = ShareUriParser.parseMqqApiUri(dataUri)
            Log.i(TAG, "=== CAPTURED MQQAPI ===\n${captured.toJsonString()}")

            if (!captured.isTiantianXiangqi()) {
                // Transparently forward non-Tiantian-Xiangqi QQ shares to QQ
                forwardToQQ(incoming)
                return
            }

            // Persist exact raw capture for debugging/re-open
            runCatching {
                File(cacheDir, "last_share_dump.json").writeText(captured.toJsonString())
            }

            val mainIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_CAPTURED_URI, dataUri.toString())
            }
            startActivity(mainIntent)
            return
        }

        if (action == Intent.ACTION_SEND) {
            val sharedText = incoming.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            Log.i(TAG, "=== CAPTURED ACTION_SEND ===\n$sharedText")
            val mainIntent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(EXTRA_CAPTURED_TEXT, sharedText)
            }
            startActivity(mainIntent)
        }
    }

    private fun forwardToQQ(original: Intent) {
        try {
            val qqIntent = Intent(original).apply {
                component = ComponentName(
                    "com.tencent.mobileqq",
                    "com.tencent.mobileqq.activity.JumpActivity"
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(qqIntent)
        } catch (e: Throwable) {
            Log.e(TAG, "Failed forwarding to QQ", e)
        }
    }
}
