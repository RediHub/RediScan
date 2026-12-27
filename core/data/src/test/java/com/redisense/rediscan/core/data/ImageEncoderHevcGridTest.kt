package com.redisense.rediscan.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageEncoderHevcGridTest {
    @Test
    fun `standard document size uses aligned 2x2 grid`() {
        val grid = computeHevcTileGrid(
            imageWidth = 2685,
            imageHeight = 3653,
            minTileWidth = 128,
            maxTileWidth = 4096,
            widthAlignment = 16,
            minTileHeight = 128,
            maxTileHeight = 4096,
            heightAlignment = 16,
        )
        assertEquals(2, grid.gridCols)
        assertEquals(2, grid.gridRows)
        assertEquals(1344, grid.tileWidth)
        assertEquals(1840, grid.tileHeight)
        assertTrue(grid.tileWidth * grid.gridCols >= 2685)
        assertTrue(grid.tileHeight * grid.gridRows >= 3653)
        assertEquals(0, grid.tileWidth % 16)
        assertEquals(0, grid.tileHeight % 16)
    }

    @Test
    fun `50mp image splits beyond 2x2 when codec max tile width is 1920`() {
        val grid = computeHevcTileGrid(
            imageWidth = 6000,
            imageHeight = 8000,
            minTileWidth = 128,
            maxTileWidth = 1920,
            widthAlignment = 32,
            minTileHeight = 128,
            maxTileHeight = 1920,
            heightAlignment = 32,
        )
        assertTrue(grid.tileWidth <= 1920)
        assertTrue(grid.tileHeight <= 1920)
        assertTrue(grid.tileWidth * grid.gridCols >= 6000)
        assertTrue(grid.tileHeight * grid.gridRows >= 8000)
        assertEquals(0, grid.tileWidth % 32)
        assertEquals(0, grid.tileHeight % 32)
    }

    @Test
    fun `small image clamps up to 512 minimum tile and 1x1 grid`() {
        val grid = computeHevcTileGrid(
            imageWidth = 300,
            imageHeight = 400,
            minTileWidth = 64,
            maxTileWidth = 4096,
            widthAlignment = 16,
            minTileHeight = 64,
            maxTileHeight = 4096,
            heightAlignment = 16,
        )
        assertEquals(1, grid.gridCols)
        assertEquals(1, grid.gridRows)
        assertEquals(512, grid.tileWidth)
        assertEquals(512, grid.tileHeight)
    }

    @Test
    fun `odd codec alignment smaller than 16 is promoted to 16`() {
        val grid = computeHevcTileGrid(
            imageWidth = 1500,
            imageHeight = 2000,
            minTileWidth = 64,
            maxTileWidth = 4096,
            widthAlignment = 2,
            minTileHeight = 64,
            maxTileHeight = 4096,
            heightAlignment = 4,
        )
        assertEquals(0, grid.tileWidth % 16)
        assertEquals(0, grid.tileHeight % 16)
        assertEquals(2, grid.gridCols)
        assertEquals(2, grid.gridRows)
    }

    @Test
    fun `pre-EOS tile drain stops on idle timeout before deadline`() {
        val startNs = 1_000_000_000L
        val deadlineNs = startNs + 2_000_000_000L
        assertFalse(
            shouldStopPreEosTileDrain(
                nowNs = startNs + 249_000_000L,
                deadlineNs = deadlineNs,
                lastProgressNs = startNs,
            ),
        )
        assertTrue(
            shouldStopPreEosTileDrain(
                nowNs = startNs + 250_000_000L,
                deadlineNs = deadlineNs,
                lastProgressNs = startNs,
            ),
        )
    }

    @Test
    fun `pre-EOS tile drain continues with active progress until deadline`() {
        val startNs = 1_000_000_000L
        val deadlineNs = startNs + 2_000_000_000L
        assertFalse(
            shouldStopPreEosTileDrain(
                nowNs = startNs + 1_900_000_000L,
                deadlineNs = deadlineNs,
                lastProgressNs = startNs + 1_800_000_000L,
            ),
        )
        assertTrue(
            shouldStopPreEosTileDrain(
                nowNs = deadlineNs,
                deadlineNs = deadlineNs,
                lastProgressNs = deadlineNs - 10_000_000L,
            ),
        )
    }
}
