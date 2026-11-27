package com.cognitivefirewall.android.core.pipeline

import com.cognitivefirewall.android.core.contracts.ContentSource
import org.junit.Assert.*
import org.junit.Test

class VideoSubtitleQueueTest {
    private fun input(key: String, text: String = key) = VideoSubtitleInput(key, "test.app", 7, 1,
        ContentSource.ANDROID_OCR, text, "", 1.0, true, 0, { true })

    @Test fun boundsPendingWithoutSupersedingOrLosingOrder() {
        val started = mutableListOf<VideoSubtitleInput>()
        val queue = VideoSubtitleQueue { started += it }
        assertTrue(queue.offer(input("a")))
        assertTrue(queue.offer(input("b")))
        assertTrue(queue.offer(input("c")))
        assertFalse(queue.offer(input("d")))
        assertTrue(queue.offer(input("b", "revised b")))
        assertEquals(listOf("a"), started.map { it.key })
        queue.finish("a")
        assertEquals("revised b", started.last().text)
        assertTrue(queue.offer(input("d")))
        queue.finish("b"); queue.finish("c"); queue.finish("d")
        assertEquals(listOf("a", "b", "c", "d"), started.map { it.key })
        assertTrue(queue.offer(input("a")))
        assertEquals(4, started.size)
    }

    @Test fun clearDropsAllPendingAndOldCompletionCannotDrainNewWork() {
        val started = mutableListOf<String>()
        val queue = VideoSubtitleQueue { started += it.key }
        queue.offer(input("old")); queue.offer(input("discard")); queue.clear()
        queue.offer(input("new")); queue.finish("old")
        assertEquals(listOf("old", "new"), started)
    }
}
