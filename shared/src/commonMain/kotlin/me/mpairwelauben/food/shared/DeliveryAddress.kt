package me.mpairwelauben.food.shared

import kotlin.jvm.JvmInline

/**
 * Where the rider should go. Kampala addresses are often landmarks ("opposite Shell, Ntinda"), so this is free
 * text, trimmed and length-checked rather than parsed into fields. Line breaks and tabs become spaces, and any other
 * control character is refused. No rider needs one, and Postgres can't store a zero byte.
 */
@JvmInline
value class DeliveryAddress private constructor(val value: String) {
    companion object {
        const val MIN_LENGTH = 5
        const val MAX_LENGTH = 200
        private val whitespace = Regex("\\s+")

        fun parse(raw: String): DeliveryAddress? {
            val normalized = raw.trim().replace(whitespace, " ")
            if (normalized.any { it.isISOControl() }) return null
            return if (normalized.length in MIN_LENGTH..MAX_LENGTH) DeliveryAddress(normalized) else null
        }
    }
}
