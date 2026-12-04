package com.nuvio.tv.core.marquee

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Marquee fork: one setting that shrinks or enlarges the whole interface.
 * Stored as a percent (100 = normal). Applied in MainActivity by scaling Compose density.
 */
object InterfaceScale {
    private const val PREFS = "marquee_interface"
    private const val KEY = "scale_percent"
    const val DEFAULT = 100
    val choices: List<Int> = (60..130 step 5).toList()

    private val _percent = MutableStateFlow(DEFAULT)
    val percent: StateFlow<Int> = _percent

    fun init(context: Context) {
        _percent.value = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getInt(KEY, DEFAULT).coerceIn(choices.first(), choices.last())
    }

    fun set(context: Context, value: Int) {
        val v = value.coerceIn(choices.first(), choices.last())
        _percent.value = v
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY, v).apply()
    }
}
