package com.local.xqbridge

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class AuthRequiredException(message: String) : Exception(message)

data class FetchedQipu(
    val qipuId: Long,
    val sDataJson: String,
    val titleHint: String,
    val redHint: String,
    val blackHint: String,
    val resultHint: String,
    val updatedSession: QqAuthSession
)

/**
 * WebSocket + JCE + TEA-CBC client for `wss://wxlogin.qqchess.qq.com:443`.
 * Strictly read-only: performs official Web OAuth login (`cmd=85001`) and
 * fetches a single shared chess manual by `QipuId` (`cmd=85054`).
 */
object QqChessClient {

    private const val TAG = "XQBridgeNet"
    private const val WS_URL = "wss://wxlogin.qqchess.qq.com:443"
    private const val CLIENT_VER_NUM = 4463
    private const val CLIENT_VER_STR = "V4.4.6.3"
    private const val QQCHESS_GAME_ID = 27
    private const val PKG_GAME_ID_QQ = 10002
    private const val OPEN_PLAT_QQ = 1
    private const val CLIENT_TYPE_WEB = 4
    private const val CHANNEL_QQ = "QGame"
    private const val PF_QQ_WEB = "desktop_m_qq-2001-html5-2011-web"

    private const val CMD_LOGIN = 85001
    private const val CMD_LOGOUT = 85002
    private const val CMD_GET_BATCH_DATA = 85054

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    private fun buildPackage(
        cmd: Int,
        bodyBytes: ByteArray,
        uin: Long,
        openId: String,
        seq: Int,
        sessionKey: ByteArray?
    ): ByteArray {
        val encryptBody = sessionKey != null && cmd != CMD_LOGIN
        val finalBody = if (encryptBody) TeaCipher.encrypt(bodyBytes, sessionKey!!) else bodyBytes
        val flag = if (encryptBody) 1 else 0

        val w = JceWriter()
        w.writeInt(0, CLIENT_VER_NUM)
        w.writeInt(1, OPEN_PLAT_QQ)
        w.writeInt(2, 0) // Android/Web OS type
        w.writeInt(3, uin)
        w.writeString(4, openId)
        w.writeInt(5, 0) // iZoneID = 0 (public)
        w.writeInt(6, PKG_GAME_ID_QQ)
        w.writeInt(7, seq)
        w.writeInt(8, flag)
        w.writeStruct(9) { mw ->
            mw.writeStruct(0) { hw ->
                hw.writeInt(0, 0)
                hw.writeInt(1, cmd)
                hw.writeInt(2, 0)
                hw.writeInt(3, System.currentTimeMillis())
            }
            mw.writeBytes(1, finalBody)
        }
        w.writeString(12, CHANNEL_QQ)
        w.writeString(13, CLIENT_VER_STR)
        w.writeInt(14, CLIENT_TYPE_WEB)
        w.writeString(16, "00000000")
        w.writeInt(17, 1)

        val payload = w.toByteArray()
        val totalLen = payload.size + 2
        val framed = ByteArray(totalLen)
        framed[0] = ((totalLen ushr 8) and 0xFF).toByte()
        framed[1] = (totalLen and 0xFF).toByte()
        System.arraycopy(payload, 0, framed, 2, payload.size)
        return framed
    }

    private fun buildLoginBody(
        oauthCode: String?,
        accessToken: String?,
        refreshToken: String?
    ): ByteArray {
        val w = JceWriter()
        w.writeInt(0, QQCHESS_GAME_ID)
        w.writeString(1, accessToken.orEmpty())
        w.writeString(3, PF_QQ_WEB)
        w.writeInt(6, (System.currentTimeMillis() / 1000L).toInt())
        if (!oauthCode.isNullOrBlank()) {
            w.writeString(7, oauthCode)
        }
        w.writeString(15, "xqbridge_web_client")
        if (!refreshToken.isNullOrBlank() && accessToken.isNullOrBlank() && oauthCode.isNullOrBlank()) {
            w.writeString(19, refreshToken)
        }
        w.writeInt(21, 3) // iGVoiceMode = 3
        return w.toByteArray()
    }

    private fun buildGetBatchDataBody(qipuId: Long): ByteArray {
        val w = JceWriter()
        w.writeLongList(0, listOf(qipuId))
        w.writeInt(1, 13) // E_DATA_TYPE_QIPUV2 = 13
        return w.toByteArray()
    }

    private data class DecodedPkg(
        val msgId: Int,
        val msgType: Int,
        val flag: Int,
        val uin: Long,
        val rawBody: ByteArray
    )

    private fun parsePackageFrame(frame: ByteArray): DecodedPkg? {
        if (frame.size <= 2) return null
        val declaredLen = ByteBuffer.wrap(frame, 0, 2).order(ByteOrder.BIG_ENDIAN).short.toInt() and 0xFFFF
        val payloadEnd = minOf(frame.size, declaredLen)
        val payload = frame.copyOfRange(2, payloadEnd)
        val pkg = JceReader(payload).readStruct()
        val flag = pkg.getInt(8)
        val uin = pkg.getLong(3)
        val stMsg = pkg.getStruct(9) ?: return null
        val head = stMsg.getStruct(0) ?: return null
        val msgType = head.getInt(0)
        val msgId = head.getInt(1)
        val vecBody = stMsg.getBytes(1)
        return DecodedPkg(msgId, msgType, flag, uin, vecBody)
    }

    fun exchangeCodeAndFetch(
        oauthCode: String?,
        existingSession: QqAuthSession?,
        qipuId: Long?
    ): Pair<QqAuthSession, FetchedQipu?> {
        val loginFuture = CompletableFuture<Pair<QqAuthSession, ByteArray>>()
        val qipuFuture = CompletableFuture<FetchedQipu>()

        val sessionKeyRef = AtomicReference<ByteArray?>(null)
        val activeSessionRef = AtomicReference<QqAuthSession?>(existingSession)
        val seqCounter = AtomicInteger(1)
        val wsRef = AtomicReference<WebSocket?>(null)

        val req = Request.Builder()
            .url(WS_URL)
            .header("Origin", "https://h5login.qqchess.qq.com")
            .build()

        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                wsRef.set(webSocket)
                val useCode = !oauthCode.isNullOrBlank()
                val body = if (useCode) {
                    buildLoginBody(oauthCode = oauthCode, accessToken = null, refreshToken = null)
                } else {
                    val tok = existingSession?.accessToken.orEmpty()
                    val ref = existingSession?.refreshToken.orEmpty()
                    if (tok.isBlank() && ref.isBlank()) {
                        loginFuture.completeExceptionally(AuthRequiredException("尚未授权 QQ 登录"))
                        webSocket.close(1000, "no auth")
                        return
                    }
                    buildLoginBody(oauthCode = null, accessToken = tok, refreshToken = ref)
                }
                val uin = if (useCode) 0L else (existingSession?.uin ?: 0L)
                val openId = if (useCode) "" else (existingSession?.openId.orEmpty())
                val pkt = buildPackage(CMD_LOGIN, body, uin, openId, seqCounter.getAndIncrement(), null)
                Log.i(TAG, "WS open -> sending login (useCode=$useCode, uin=$uin)")
                webSocket.send(pkt.toByteString())
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                try {
                    val decoded = parsePackageFrame(bytes.toByteArray()) ?: return
                    Log.i(TAG, "WS recv msgId=${decoded.msgId} msgType=${decoded.msgType} flag=${decoded.flag} bodyLen=${decoded.rawBody.size}")

                    when (decoded.msgId) {
                        CMD_LOGIN -> {
                            val curKey = sessionKeyRef.get()
                            val bodyPlain = if (curKey != null && (decoded.flag and 1) == 1) {
                                TeaCipher.decrypt(decoded.rawBody, curKey)
                            } else {
                                decoded.rawBody
                            }
                            val rsp = JceReader(bodyPlain).readStruct()
                            val resultId = rsp.getInt(0)
                            val uin = rsp.getLong(1)
                            Log.i(TAG, "Login rsp: iResultID=$resultId uUin=$uin")
                            if (resultId != 0) {
                                val err = if (resultId in setOf(2, 3, 400, 401)) {
                                    AuthRequiredException("QQ 登录票据已失效 (code=$resultId)，请重新授权")
                                } else {
                                    RuntimeException("登录失败 (iResultID=$resultId)")
                                }
                                loginFuture.completeExceptionally(err)
                                qipuFuture.completeExceptionally(err)
                                webSocket.close(1000, "login fail")
                                return
                            }

                            val secKeyEnc = rsp.getBytes(10)
                            if (secKeyEnc.isEmpty()) {
                                val err = RuntimeException("服务器未返回会话密钥 sSecKey")
                                loginFuture.completeExceptionally(err)
                                qipuFuture.completeExceptionally(err)
                                webSocket.close(1000, "no seckey")
                                return
                            }
                            val decKey = TeaCipher.decrypt(secKeyEnc, TeaCipher.makeUinKey(uin))
                            if (decKey.size < 16) {
                                val err = RuntimeException("会话密钥长度异常: ${decKey.size}")
                                loginFuture.completeExceptionally(err)
                                qipuFuture.completeExceptionally(err)
                                webSocket.close(1000, "bad seckey")
                                return
                            }
                            val sk = decKey.copyOf(16)
                            sessionKeyRef.set(sk)

                            val openId = rsp.getStruct(4)?.getStruct(0)?.getString(1)
                                .orEmpty()
                                .ifBlank { existingSession?.openId.orEmpty() }
                            val newAccessToken = rsp.getString(20)
                                .ifBlank { existingSession?.accessToken.orEmpty() }
                            val expiresIn = rsp.getLong(21, 0L)
                            val newRefreshToken = rsp.getString(22)
                                .ifBlank { existingSession?.refreshToken.orEmpty() }
                            val expiresAt = if (expiresIn > 0) {
                                System.currentTimeMillis() / 1000L + expiresIn
                            } else {
                                existingSession?.expiresAtSec ?: 0L
                            }

                            val updated = QqAuthSession(
                                uin = uin,
                                openId = openId,
                                accessToken = newAccessToken,
                                refreshToken = newRefreshToken,
                                expiresAtSec = expiresAt
                            )
                            activeSessionRef.set(updated)
                            loginFuture.complete(updated to sk)

                            if (qipuId != null && qipuId > 0L) {
                                val reqBody = buildGetBatchDataBody(qipuId)
                                val qipuPkt = buildPackage(
                                    CMD_GET_BATCH_DATA,
                                    reqBody,
                                    uin,
                                    openId,
                                    seqCounter.getAndIncrement(),
                                    sk
                                )
                                Log.i(TAG, "Sending cmd=85054 for QipuId=$qipuId")
                                webSocket.send(qipuPkt.toByteString())
                            } else {
                                sendLogoutAndClose(webSocket, uin, openId, seqCounter.getAndIncrement(), sk)
                            }
                        }

                        CMD_GET_BATCH_DATA -> {
                            val sk = sessionKeyRef.get()
                            val sess = activeSessionRef.get() ?: QqAuthSession(0L, "", "", "", 0L)
                            val bodyPlain = if (sk != null && (decoded.flag and 1) == 1) {
                                TeaCipher.decrypt(decoded.rawBody, sk)
                            } else {
                                decoded.rawBody
                            }
                            val rsp = JceReader(bodyPlain).readStruct()
                            val resId = rsp.getInt(0)
                            Log.i(TAG, "GetBatchData rsp: iResultID=$resId")
                            if (resId == 600) {
                                val err = RuntimeException("服务器提示该棋谱不存在 (code=600)")
                                qipuFuture.completeExceptionally(err)
                                sendLogoutAndClose(webSocket, sess.uin, sess.openId, seqCounter.getAndIncrement(), sk)
                                return
                            }
                            val batchMap = rsp.getMap(1)
                            val dataInfo = ((if (qipuId != null) batchMap[qipuId] else null) ?: batchMap.values.firstOrNull()) as? JceStruct
                            if (dataInfo == null) {
                                val err = RuntimeException("响应中未包含棋谱数据 (iResultID=$resId, count=${batchMap.size})")
                                qipuFuture.completeExceptionally(err)
                                sendLogoutAndClose(webSocket, sess.uin, sess.openId, seqCounter.getAndIncrement(), sk)
                                return
                            }

                            val sDataStr = dataInfo.getString(7)
                            val sZipBytes = dataInfo.getBytes(16)
                            val jsonText = when {
                                sDataStr.isNotBlank() -> sDataStr
                                sZipBytes.isNotEmpty() -> XiangqiPgnConverter.inflateZlib(sZipBytes)
                                else -> throw RuntimeException("棋谱内容 sData 与 sZipData 均为空")
                            }

                            val titleStruct = dataInfo.getStruct(15)
                            val titleHint = titleStruct?.getString(6).orEmpty()
                                .ifBlank { titleStruct?.getString(0).orEmpty() }
                            val redHint = titleStruct?.getString(1).orEmpty()
                            val blackHint = titleStruct?.getString(3).orEmpty()
                            val resultHint = titleStruct?.getString(5).orEmpty()

                            qipuFuture.complete(
                                FetchedQipu(
                                    qipuId = qipuId ?: dataInfo.getLong(0),
                                    sDataJson = jsonText,
                                    titleHint = titleHint,
                                    redHint = redHint,
                                    blackHint = blackHint,
                                    resultHint = resultHint,
                                    updatedSession = sess
                                )
                            )
                            sendLogoutAndClose(webSocket, sess.uin, sess.openId, seqCounter.getAndIncrement(), sk)
                        }
                    }
                } catch (e: Throwable) {
                    Log.e(TAG, "WS message error", e)
                    if (!loginFuture.isDone) loginFuture.completeExceptionally(e)
                    if (!qipuFuture.isDone) qipuFuture.completeExceptionally(e)
                    webSocket.close(1000, "err")
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "WS failure: ${t.message}", t)
                if (!loginFuture.isDone) loginFuture.completeExceptionally(t)
                if (!qipuFuture.isDone) qipuFuture.completeExceptionally(t)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!loginFuture.isDone) {
                    loginFuture.completeExceptionally(RuntimeException("连接在登录完成前关闭 ($code $reason)"))
                }
                if (qipuId != null && !qipuFuture.isDone) {
                    qipuFuture.completeExceptionally(RuntimeException("连接在获取棋谱前关闭 ($code $reason)"))
                }
            }
        }

        httpClient.newWebSocket(req, listener)

        try {
            val (session, _) = loginFuture.get(15, TimeUnit.SECONDS)
            if (qipuId == null || qipuId <= 0L) {
                return session to null
            }
            val fetched = qipuFuture.get(15, TimeUnit.SECONDS)
            return fetched.updatedSession to fetched
        } catch (e: java.util.concurrent.ExecutionException) {
            wsRef.get()?.cancel()
            throw e.cause ?: e
        } catch (e: Throwable) {
            wsRef.get()?.cancel()
            throw e
        }
    }

    private fun sendLogoutAndClose(
        webSocket: WebSocket,
        uin: Long,
        openId: String,
        seq: Int,
        sessionKey: ByteArray?
    ) {
        runCatching {
            val pkt = buildPackage(CMD_LOGOUT, ByteArray(0), uin, openId, seq, sessionKey)
            webSocket.send(pkt.toByteString())
        }
        webSocket.close(1000, "done")
    }
}
