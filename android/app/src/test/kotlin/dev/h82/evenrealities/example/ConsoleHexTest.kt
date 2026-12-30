package dev.h82.evenrealities.example

import dev.h82.evenrealities.bindings.SdkException
import dev.h82.evenrealities.bindings.parseConsoleHex
import org.junit.Assert.*
import org.junit.Test

class ConsoleHexTest {
    @Test fun sharedParserAcceptsWhitespaceAndBothCases() {
        assertArrayEquals(byteArrayOf(0xab.toByte(), 0xcd.toByte()), parseConsoleHex(" aB\nCD "))
    }
    @Test fun malformedAndEmptyInputAreRejected() {
        for (value in listOf("", "a", "GG", "aa:bb")) {
            assertThrows(SdkException.InvalidInput::class.java) { parseConsoleHex(value) }
        }
    }
}
