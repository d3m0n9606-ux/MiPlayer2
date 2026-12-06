package com.personal.miplayer

import android.content.Context
import android.net.Uri

/** Guarda posición de reproducción (reanudar), orden, vista y decodificador. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("miplayer", Context.MODE_PRIVATE)

    fun savePos(uri: Uri, pos: Long, len: Long) {
        sp.edit().putLong("p_$uri", pos).putLong("l_$uri", len).apply()
    }
    fun pos(uri: Uri): Long = sp.getLong("p_$uri", 0L)
    fun len(uri: Uri): Long = sp.getLong("l_$uri", 0L)
    fun seen(uri: Uri): Boolean = sp.contains("l_$uri")

    var sortBy: Int
        get() = sp.getInt("sort", 0)
        set(v) { sp.edit().putInt("sort", v).apply() }
    var ascending: Boolean
        get() = sp.getBoolean("asc", false)
        set(v) { sp.edit().putBoolean("asc", v).apply() }
    var grid: Boolean
        get() = sp.getBoolean("grid", false)
        set(v) { sp.edit().putBoolean("grid", v).apply() }
    var hwDecoder: Boolean
        get() = sp.getBoolean("hw", true)
        set(v) { sp.edit().putBoolean("hw", v).apply() }
}
