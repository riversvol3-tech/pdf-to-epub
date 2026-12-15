package com.rivers.pdf2epub

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** Small settings store. Reading any value also subscribes the screen, so it refreshes when a value changes. */
object Prefs {
    private lateinit var sp: SharedPreferences
    private var ver by mutableIntStateOf(0)

    fun init(c: Context) {
        if (!::sp.isInitialized) sp = c.applicationContext.getSharedPreferences("pdf2epub", Context.MODE_PRIVATE)
    }

    private fun <T> r(v: T): T {
        ver.hashCode()
        return v
    }

    private fun touch() {
        ver = ver + 1
    }

    fun bool(k: String, d: Boolean = false): Boolean = r(sp.getBoolean(k, d))
    fun int(k: String, d: Int = 0): Int = r(sp.getInt(k, d))
    fun str(k: String, d: String = ""): String = r(sp.getString(k, d) ?: d)
    fun list(k: String): List<String> = r(sp.getString(k, "").orEmpty().split("\u001f").filter { it.isNotEmpty() })

    fun setBool(k: String, v: Boolean) { sp.edit().putBoolean(k, v).apply(); touch() }
    fun setInt(k: String, v: Int) { sp.edit().putInt(k, v).apply(); touch() }
    fun setStr(k: String, v: String) { sp.edit().putString(k, v).apply(); touch() }
    fun setList(k: String, v: List<String>) { sp.edit().putString(k, v.joinToString("\u001f")).apply(); touch() }
}
