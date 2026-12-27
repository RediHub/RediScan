package com.redisense.rediscan.core.data

internal data class HevcTileGrid(
    val tileWidth: Int,
    val tileHeight: Int,
    val gridRows: Int,
    val gridCols: Int,
)

internal fun computeHevcTileGrid(
    imageWidth: Int,
    imageHeight: Int,
    minTileWidth: Int,
    maxTileWidth: Int,
    widthAlignment: Int,
    minTileHeight: Int,
    maxTileHeight: Int,
    heightAlignment: Int,
): HevcTileGrid {
    require(imageWidth > 0 && imageHeight > 0) { "Image dimensions must be positive: ${imageWidth}x$imageHeight" }

    val alignW = maxOf(16, widthAlignment)
    val alignH = maxOf(16, heightAlignment)

    fun alignUp(value: Int, align: Int): Int = ((value + align - 1) / align) * align
    fun alignDown(value: Int, align: Int): Int = (value / align) * align

    val effMaxW = alignDown(maxOf(alignW, maxTileWidth), alignW).coerceAtLeast(alignW)
    val effMinW = alignUp(maxOf(512, minTileWidth), alignW).coerceAtMost(effMaxW)
    val effMaxH = alignDown(maxOf(alignH, maxTileHeight), alignH).coerceAtLeast(alignH)
    val effMinH = alignUp(maxOf(512, minTileHeight), alignH).coerceAtMost(effMaxH)

    var cols = if (imageWidth <= effMinW) 1 else 2
    while (alignUp((imageWidth + cols - 1) / cols, alignW) > effMaxW) {
        cols++
    }
    var rows = if (imageHeight <= effMinH) 1 else 2
    while (alignUp((imageHeight + rows - 1) / rows, alignH) > effMaxH) {
        rows++
    }

    val tileW = alignUp((imageWidth + cols - 1) / cols, alignW).coerceIn(effMinW, effMaxW)
    val tileH = alignUp((imageHeight + rows - 1) / rows, alignH).coerceIn(effMinH, effMaxH)

    return HevcTileGrid(
        tileWidth = tileW,
        tileHeight = tileH,
        gridRows = rows,
        gridCols = cols,
    )
}
