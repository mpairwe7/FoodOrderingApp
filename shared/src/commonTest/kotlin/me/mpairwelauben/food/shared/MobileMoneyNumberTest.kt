package me.mpairwelauben.food.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MobileMoneyNumberTest {
    @Test
    fun acceptsLocalAndInternationalForms() {
        assertEquals("+256772123456", MobileMoneyNumber.parse("0772 123 456")?.e164)
        assertEquals("+256752123456", MobileMoneyNumber.parse("+256 (75) 212-3456")?.e164)
        assertEquals("+256782123456", MobileMoneyNumber.parse("256782123456")?.e164)
    }

    @Test
    fun detectsTheNetworkFromThePrefix() {
        assertEquals(MobileMoneyNetwork.MTN_MOMO, MobileMoneyNumber.parse("0772123456")?.network)
        assertEquals(MobileMoneyNetwork.AIRTEL_MONEY, MobileMoneyNumber.parse("0702123456")?.network)
    }

    @Test
    fun rejectsWrongLengthsUnknownNetworksAndLetters() {
        assertNull(MobileMoneyNumber.parse("077212345"))
        assertNull(MobileMoneyNumber.parse("0412123456"))
        assertNull(MobileMoneyNumber.parse("07721234ab"))
        assertNull(MobileMoneyNumber.parse(""))
    }
}
