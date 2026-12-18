package io.manyu.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderToolsTest {
    private val order = mapOf("z" to 0, "a" to 1)
    private fun place(page: Int, chapter: String = "z", fraction: Float = 0f) =
        ReaderPlace(chapter, ReadingPosition(page, fraction))

    @Test
    fun aLargeSeekKeepsTheAnchorPreviousAndFurthestIndependently() {
        val trace = ReaderTrace()
            .advance(place(3), order)
            .advance(place(4), order)
            .advance(place(24), order)
            .advance(place(23), order)
            .advance(place(23, fraction = 0.5f), order)
        assertEquals(place(4), trace.beforeJump)
        assertEquals(place(24), trace.previous)
        assertEquals(place(24), trace.furthest)
        assertEquals(place(23, fraction = 0.5f), trace.current)
        assertEquals(trace, ReaderTrace.decode(trace.encode()))
    }

    @Test
    fun readingOntoNextChapterUsesCatalogOrderWithoutCreatingJump() {
        val trace = ReaderTrace().advance(place(99), order).advance(place(0, "a"), order)
        assertNull(trace.beforeJump)
        assertEquals(place(0, "a"), trace.furthest)
        assertEquals(trace, trace.advance(place(3, "other"), order))
        assertEquals(place(0, "a"), trace.advance(place(1), order).furthest)
    }

    @Test
    fun tapOverridesSurviveReloadAndDefaultsFollowRtl() {
        val custom = ReaderOptions(
            continuous = false, crop = true, twoPages = true, lockZoom = true, doubleTap = true, speed = 155,
            areas = mapOf(TapArea.Middle to TapCommand.Comments, TapArea.Top to TapCommand.Nothing),
        )
        assertEquals(custom, ReaderOptions.decode(custom.encode()))
        assertEquals(TapCommand.Comments, custom.command(readerTapArea(0.5f, 0.5f), ReaderMode.Vertical))
        assertEquals(TapCommand.Next, custom.command(readerTapArea(0.05f, 0.4f), ReaderMode.HorizontalRtl))
        assertEquals(TapCommand.Nothing, custom.command(readerTapArea(0.05f, 0.1f), ReaderMode.Vertical))
        assertEquals(ReaderOptions(), ReaderOptions.decode("invalid"))
    }

    @Test
    fun restoringAPositionWithinALongPageKeepsItsOffsetAtDifferentWidths() {
        val place = ReadingPosition(8, offsetFraction = 0.75f, aspectRatio = 0.125f)
        assertEquals(place, place.onPage(12))
        assertEquals(6000, place.offsetPixels(1000))
        assertEquals(3000, place.offsetPixels(500))
        assertEquals(ReadingPosition(6), place.onPage(6))
        assertEquals(0, place.onPage(6).offsetPixels(1000))
        assertEquals(9, ReadingPosition(8, 0.999f, 10f).offsetPixels(100))
    }

    @Test
    fun theSelectedPageSurvivesLastSpreadRotationAndJumpBack() {
        val firstHalf = ReadingPosition(10, 0.4f, 0.52f)
        val secondHalf = ReadingPosition(11)
        assertEquals(firstHalf, firstHalf.inSpread(5, 2, 11))
        assertEquals(secondHalf, secondHalf.inSpread(5, 2, 11))
        assertEquals(firstHalf, firstHalf.inSpread(10, 1, 11))
        assertEquals(ReadingPosition(2), secondHalf.inSpread(1, 2, 11))
        assertEquals(ReadingPosition(10), secondHalf.inSpread(5, 2, 10))
    }

    @Test
    fun spreadsNeverReadBeyondOddLengthChapter() {
        assertEquals(listOf(0, 1), pageSpread(0, 5, 2, false))
        assertEquals(listOf(3, 2), pageSpread(1, 5, 2, true))
        assertEquals(listOf(4), pageSpread(2, 5, 2, true))
    }

    @Test
    fun zoomPanningCannotPushPortraitArtworkIntoTheLetterbox() {
        assertEquals(0f, panLimit(1200, 600, 0.5f, 3f), 0.001f)
        assertEquals(600f, panLimit(600, 1200, 2f, 3f), 0.001f)
        assertEquals(150f, panLimit(900, 600, 1f, 2f), 0.001f)
    }

    @Test
    fun whiteAndBlackMarginsKeepOneSampleAndBlankPagesAreSkipped() {
        for (border in listOf(0xffffff, 0)) {
            val pixels = IntArray(10_000) { pixel ->
                if (pixel % 100 in 10..89 && pixel / 100 in 8..91) 0x808080 else border
            }
            assertEquals(PageBounds(9, 7, 82, 86), blankEdgeBounds(100, 100, pixels))
            assertNull(blankEdgeBounds(100, 100, IntArray(10_000) { border }))
        }
        assertNull(blankEdgeBounds(100, 100, IntArray(10_000) { 0x884422 }))
    }

    @Test
    fun prefetchAdaptsToSpeedMemoryAndNetwork() {
        assertEquals(6, readerPrefetchCount(true, false, true, 150, false))
        assertEquals(4, readerPrefetchCount(true, false, false, 150, false))
        assertEquals(2, readerPrefetchCount(false, false, true, 150, false))
        assertEquals(1, readerPrefetchCount(true, true, true, 150, false))
        assertEquals(1, readerPrefetchCount(true, false, true, 150, true))
        assertEquals(0, readerPrefetchCount(true, false, true, 10, false))
    }
}
