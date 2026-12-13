package com.local.xqbridge

import android.content.Context

data class QqAuthSession(
    val uin: Long,
    val openId: String,
    val accessToken: String,
    val refreshToken: String,
    val expiresAtSec: Long
) {
    fun hasCredentials(): Boolean = accessToken.isNotBlank() || refreshToken.isNotBlank()
}

object QqAuthStore {
    private const val PREFS_NAME = "xqbridge_auth"
    private const val KEY_UIN = "uin"
    private const val KEY_OPEN_ID = "open_id"
    private const val KEY_ACCESS_TOKEN = "access_token"
    private const val KEY_REFRESH_TOKEN = "refresh_token"
    private const val KEY_EXPIRES_AT = "expires_at"
    private const val KEY_FORMAT = "pgn_format"

    fun load(context: Context): QqAuthSession {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return QqAuthSession(
            uin = sp.getLong(KEY_UIN, 0L),
            openId = sp.getString(KEY_OPEN_ID, "").orEmpty(),
            accessToken = sp.getString(KEY_ACCESS_TOKEN, "").orEmpty(),
            refreshToken = sp.getString(KEY_REFRESH_TOKEN, "").orEmpty(),
            expiresAtSec = sp.getLong(KEY_EXPIRES_AT, 0L)
        )
    }

    fun save(context: Context, session: QqAuthSession) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putLong(KEY_UIN, session.uin)
            .putString(KEY_OPEN_ID, session.openId)
            .putString(KEY_ACCESS_TOKEN, session.accessToken)
            .putString(KEY_REFRESH_TOKEN, session.refreshToken)
            .putLong(KEY_EXPIRES_AT, session.expiresAtSec)
            .apply()
    }

    fun clearAuth(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .remove(KEY_UIN)
            .remove(KEY_OPEN_ID)
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .remove(KEY_EXPIRES_AT)
            .apply()
    }

    fun loadFormat(context: Context): XiangqiPgnConverter.NotationFormat {
        val v = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_FORMAT, XiangqiPgnConverter.NotationFormat.CHINESE.name)
        return runCatching { XiangqiPgnConverter.NotationFormat.valueOf(v!!) }
            .getOrDefault(XiangqiPgnConverter.NotationFormat.CHINESE)
    }

    fun saveFormat(context: Context, fmt: XiangqiPgnConverter.NotationFormat) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_FORMAT, fmt.name)
            .apply()
    }
}
