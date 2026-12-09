package me.mpairwelauben.food.shared

import kotlinx.serialization.Serializable

@Serializable
data class MenuItem(
    val id: String,
    val name: String,
    val description: String,
    val price: Ugx,
    val category: String,
    val available: Boolean = true,
)

@Serializable
data class MenuResponse(val items: List<MenuItem>, val updatedAt: Long)
