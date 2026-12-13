package com.local.xqbridge.engine

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.RemoteException
import android.util.Log
import com.zfdang.chess.engine.NativeBridge
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Runs Pikafish 2026-09-06 + NNUE in an isolated `:pikafish` process via JNI.
 */
class PikafishEngineService : Service() {

    companion object {
        private const val TAG = "PikafishSvc"
        private const val NNUE_VERSION = "2026-09-06"
        private const val NNUE_ASSET_PATH = "pikafish/pikafish-2026-09-06.nnue"
        private const val NNUE_EXPECTED_SIZE = 50706378L

        @Synchronized
        fun prepareNetworkFile(context: Context): File {
            val dir = File(context.filesDir, "pikafish/$NNUE_VERSION")
            if (!dir.exists() && !dir.mkdirs()) {
                throw IOException("无法创建 NNUE 目录: ${dir.absolutePath}")
            }
            val target = File(dir, "pikafish.nnue")
            if (target.isFile && target.length() == NNUE_EXPECTED_SIZE) {
                return target
            }
            val tmp = File(dir, "pikafish.nnue.tmp")
            try {
                context.assets.open(NNUE_ASSET_PATH).use { input ->
                    FileOutputStream(tmp).use { output ->
                        val buf = ByteArray(65536)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            output.write(buf, 0, read)
                        }
                        output.fd.sync()
                    }
                }
                if (tmp.length() != NNUE_EXPECTED_SIZE) {
                    throw IOException("NNUE 权重大小校验不匹配: ${tmp.length()}")
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    throw IOException("无法写入 NNUE 文件")
                }
                return target
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }
    }

    private val sessions = ConcurrentHashMap<Long, IPikafishCallback>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "Pikafish-Loop") }
    @Volatile private var destroyed = false
    @Volatile private var variantName = "armv8"

    private val binder = object : IPikafishService.Stub() {
        override fun start(callback: IPikafishCallback?): Long = startSession(callback)

        override fun command(session: Long, cmd: String?) {
            if (cmd != null) {
                NativeBridge.command(session, cmd)
            }
        }

        override fun shutdown(session: Long) {
            NativeBridge.stop(session)
        }

        override fun getLoadedVariant(): String = variantName
    }

    @Synchronized
    private fun startSession(callback: IPikafishCallback?): Long {
        if (callback == null) return 0L
        if (destroyed) {
            notifyFinished(callback, "引擎服务正在关闭")
            return 0L
        }
        val id: Long
        try {
            variantName = NativeBridge.ensureLoaded()
            id = NativeBridge.create { line ->
                try {
                    callback.onLine(line)
                } catch (_: RemoteException) {
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to load/create NativeBridge", t)
            notifyFinished(callback, t.toString())
            return 0L
        }

        val deathRecipient = IBinder.DeathRecipient {
            NativeBridge.stop(id)
        }
        try {
            callback.asBinder().linkToDeath(deathRecipient, 0)
        } catch (_: RemoteException) {
            NativeBridge.release(id)
            return 0L
        }

        sessions[id] = callback
        worker.execute {
            var err = ""
            try {
                val nnueFile = prepareNetworkFile(this@PikafishEngineService)
                Log.i(TAG, "Running Pikafish ($variantName), NNUE=${nnueFile.absolutePath}")
                NativeBridge.run(id, nnueFile.parent)
            } catch (t: Throwable) {
                Log.e(TAG, "Pikafish loop error", t)
                err = t.toString()
            } finally {
                NativeBridge.release(id)
                sessions.remove(id)
                runCatching { callback.asBinder().unlinkToDeath(deathRecipient, 0) }
                notifyFinished(callback, err)
            }
        }
        return id
    }

    private fun notifyFinished(cb: IPikafishCallback, err: String) {
        try {
            cb.onFinished(err)
        } catch (_: RemoteException) {
        }
    }

    override fun onBind(intent: Intent?): IBinder = binder

    @Synchronized
    override fun onDestroy() {
        destroyed = true
        for (id in sessions.keys) {
            NativeBridge.stop(id)
        }
        worker.shutdown()
        super.onDestroy()
    }
}
