package com.local.xqbridge

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.nio.charset.StandardCharsets

object PgnExporter {

    private const val PGN_FILE_NAME = "latest_game.pgn"
    const val MIME_PGN = "application/x-chess-pgn"

    fun writePgn(context: Context, pgnText: String): File {
        val outFile = File(context.cacheDir, PGN_FILE_NAME)
        outFile.writeText(pgnText, StandardCharsets.UTF_8)
        return outFile
    }

    fun getLatestPgnFile(context: Context): File? {
        val file = File(context.cacheDir, PGN_FILE_NAME)
        return if (file.exists() && file.length() > 0) file else null
    }

    fun buildContentUri(context: Context, file: File): Uri {
        return FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
    }

    fun launchReviewApp(context: Context, pgnFile: File): Boolean {
        val contentUri = buildContentUri(context, pgnFile)
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, MIME_PGN)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val pm = context.packageManager
        val handlers = pm.queryIntentActivities(viewIntent, 0)
        return try {
            if (handlers.isNotEmpty()) {
                context.startActivity(viewIntent)
                true
            } else {
                // Fallback to system chooser (also supports generic text/file openers)
                val chooser = Intent.createChooser(viewIntent, "选择象棋复盘软件（如皮卡鱼/象棋鱼）").apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
                true
            }
        } catch (e: Throwable) {
            Toast.makeText(context, "未找到可打开 PGN 的复盘应用：${e.message}", Toast.LENGTH_LONG).show()
            false
        }
    }

    fun copyToClipboard(context: Context, label: String, text: String) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
    }

    fun sharePgnFile(context: Context, pgnFile: File) {
        val uri = buildContentUri(context, pgnFile)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = MIME_PGN
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(sendIntent, "导出 PGN 棋谱文件"))
    }
}
