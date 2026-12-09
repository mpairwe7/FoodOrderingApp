package me.mpairwelauben.food.shared

import kotlin.math.min
import kotlin.random.Random

/** 1 s, 2 s, 4 s … up to [maxMillis], minus up to 20% jitter so clients don't retry in lockstep. */
fun backoffDelayMillis(
    attempt: Int,
    random: Random = Random.Default,
    baseMillis: Long = 1_000,
    maxMillis: Long = 30_000,
): Long {
    val capped = min(baseMillis shl attempt.coerceIn(0, 16), maxMillis)
    return capped - (capped * 0.2 * random.nextDouble()).toLong()
}
