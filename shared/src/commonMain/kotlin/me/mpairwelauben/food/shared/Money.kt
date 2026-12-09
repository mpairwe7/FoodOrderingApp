package me.mpairwelauben.food.shared

import kotlin.jvm.JvmInline
import kotlinx.serialization.Serializable

/** Uganda shillings. UGX has no minor unit, so whole shillings in a Long are exact. */
@Serializable
@JvmInline
value class Ugx(val shillings: Long) : Comparable<Ugx> {
    operator fun plus(other: Ugx) = Ugx(shillings + other.shillings)
    operator fun times(quantity: Int) = Ugx(shillings * quantity)
    override fun compareTo(other: Ugx) = shillings.compareTo(other.shillings)

    /** "UGX 12,500" */
    fun format(): String = "UGX " + shillings.toString().reversed().chunked(3).joinToString(",").reversed()

    companion object {
        val ZERO = Ugx(0)
    }
}
