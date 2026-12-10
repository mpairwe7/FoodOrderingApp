package me.mpairwelauben.food.shared

import kotlin.test.Test
import kotlin.test.assertEquals

class ProtocolTest {
    @Test
    fun aRefusalCodeThisBuildDoesNotKnowReadsAsOther() {
        val problem = FoodJson.decodeFromString<OrderProblem>("""{"reason":"INVALID_ORDER","message":"The kitchen is closed","code":"KITCHEN_CLOSED"}""")

        assertEquals(OrderProblem.Code.OTHER, problem.code)
        assertEquals("The kitchen is closed", problem.message)
    }

    @Test
    fun aRefusalFromAServerOlderThanCodesReadsAsOther() {
        val problem = FoodJson.decodeFromString<OrderProblem>("""{"reason":"INVALID_ORDER","message":"Rolex is sold out"}""")

        assertEquals(OrderProblem.Code.OTHER, problem.code)
    }
}
