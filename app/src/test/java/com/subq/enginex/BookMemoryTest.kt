package com.subq.enginex

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BookMemoryTest {

    private val ctx = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        for (e in BookMemory.list(ctx)) BookMemory.remove(ctx, e.identifier)
    }

    @Test
    fun record_update_remove() {
        BookMemory.record(ctx, "book1", "Шерлок", "Дойл", "art1", "bookfile:book1/a.mp3", "Глава 1")
        BookMemory.record(ctx, "book2", "Пушкин", "Поэт", null, "bookfile:book2/b.mp3", "Глава 2")
        assertEquals(listOf("book2", "book1"), BookMemory.list(ctx).map { it.identifier })

        BookMemory.updatePosition(ctx, "bookfile:book1/a.mp3", 123_000)
        val b1 = BookMemory.byIdentifier(ctx, "book1")
        assertNotNull(b1)
        assertEquals(123_000, b1!!.positionMs)
        assertEquals("Глава 1", b1.lastFileTitle)

        // повторный record той же книги не дублирует и сохраняет позицию
        BookMemory.record(ctx, "book1", "Шерлок", "Дойл", "art1", "bookfile:book1/a.mp3", "Глава 1")
        assertEquals(2, BookMemory.list(ctx).size)
        assertEquals(123_000, BookMemory.byIdentifier(ctx, "book1")!!.positionMs)

        BookMemory.remove(ctx, "book2")
        assertNull(BookMemory.byIdentifier(ctx, "book2"))
    }
}
