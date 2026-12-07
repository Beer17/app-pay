package com.example.appapy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AppDataTest {
    @Test
    fun centsFromDigitsParsesWholePesosAndDecimalPlaces() {
        assertEquals(100L, AppData.centsFromDigits("1"))
        assertEquals(120L, AppData.centsFromDigits("1.2"))
        assertEquals(123L, AppData.centsFromDigits("1.23"))
        assertEquals(123450L, AppData.centsFromDigits("1234.5"))
    }

    @Test
    fun formatAmountInputKeepsDecimalSeparatorWhileEditing() {
        assertTrue(AppData.formatAmountInput("1.").endsWith("."))
    }
}