package uclip.app

import org.junit.Assert.*
import org.junit.Test

class HistoryTest {
    @Test fun independentOrderAndCapacity() {
        val a = (0 until 70).map { Clip("a-$it", "item-$it", it.toLong(), false) }
        val b = (50 until 120).map { Clip("b-$it", "item-$it", it.toLong(), false) }
        val merged = recent(a + b)
        assertEquals((119 downTo 20).map { "item-$it" }, merged.map { it.text })
        assertEquals(merged, recent(b + a))
        assertEquals(merged, recent(merged + a + b))
        assertEquals("a-60", merged.first { it.text == "item-60" }.id)
    }

    @Test fun keepWhitespaceAndOnlyResaveMoves() {
        val records = listOf(Clip("a", "a", 1, false), Clip("b", "a ", 2, false), Clip("c", "a\n", 3, false))
        val saved = recent(records + Clip("d", "a", 4, false))
        assertEquals(listOf("d", "c", "b"), saved.map { it.id })
    }
}
