package me.mpairwelauben.food.shared

import kotlin.jvm.JvmInline

enum class MobileMoneyNetwork(val label: String) { MTN_MOMO("MTN MoMo"), AIRTEL_MONEY("Airtel Money") }

/** A Ugandan mobile-money number in +256 form. The only way to get one is [parse]. */
@JvmInline
value class MobileMoneyNumber private constructor(val e164: String) {

    val network: MobileMoneyNetwork get() = networkFor(e164.substring(4, 6))!!

    companion object {
        private val separators = Regex("[\\s()-]")

        /** Accepts 0772 123456, +256 772 123456 or 256772123456. Returns null for anything else. */
        fun parse(raw: String): MobileMoneyNumber? {
            val digits = raw.replace(separators, "").removePrefix("+")
            val national = when {
                digits.length == 12 && digits.startsWith("256") -> digits.substring(3)
                digits.length == 10 && digits.startsWith("0") -> digits.substring(1)
                else -> return null
            }
            if (!national.all { it.isDigit() } || networkFor(national.take(2)) == null) return null
            return MobileMoneyNumber("+256$national")
        }

        private fun networkFor(prefix: String): MobileMoneyNetwork? = when (prefix) {
            "76", "77", "78" -> MobileMoneyNetwork.MTN_MOMO
            "70", "74", "75" -> MobileMoneyNetwork.AIRTEL_MONEY
            else -> null
        }
    }
}
