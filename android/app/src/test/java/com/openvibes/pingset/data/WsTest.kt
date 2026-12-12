package com.openvibes.pingset.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WsTest {
    @Test fun backoffDoublesUpToThirtySeconds() {
        assertEquals(listOf(1, 2, 4, 8, 16, 30, 30, 30), (0..7).map { backoffSeconds(it) })
        assertEquals(1, backoffSeconds(-3))
    }

    @Test fun signedOutCloseCodes() {
        listOf(4401, 4001, 4003).forEach { assertTrue(isSignedOutCode(it)) }
        listOf(1000, 1001, 1006, -1, 4000).forEach { assertFalse(isSignedOutCode(it)) }
    }
}
