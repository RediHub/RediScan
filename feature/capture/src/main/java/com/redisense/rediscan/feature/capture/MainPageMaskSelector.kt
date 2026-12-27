package com.redisense.rediscan.feature.capture

/** Experimental, image-evidence-gated ranking for joint-model still-image proposals. */
internal object MainPageMaskSelector {
    enum class Source { RAW, NATIVE, MASK, NONE }

    data class Metrics(
        val iou: Float,
        val precision: Float,
        val recall: Float,
        val score: Float,
    )
    data class Selection(
        val candidate: FloatArray?,
        val source: Source,
        val reason: String,
        val rawMetrics: Metrics?,
        val nativeMetrics: Metrics?,
        val maskMetrics: Metrics?,
        val maskQuad: FloatArray?,
    )

    // Explicit experimental thresholds; these are ranking heuristics, not calibrated confidence.
    private const val MAIN_THRESHOLD = .55f
    private const val DOMINANCE_MARGIN = .05f
    // Native detection retains its 12% floor. A strong learned main-page mask may
    // identify a smaller card/receipt; below 2% this grid is too coarse to rescue.
    private const val MIN_COMPONENT_FRACTION = .02f
    private const val MIN_EDGE = .05f
    private const val MIN_AREA = .02f
    private const val MIN_TEXTURE_STDDEV = 4.0
    private const val MIN_GRADIENT_FRACTION = .008
    private const val MIN_BOUNDARY_CONTRAST = 12.0
    private const val MAX_COMPONENT_FRACTION = .97
    private const val MIN_OVERRIDE_IMPROVEMENT = .10f
    private const val MIN_OVERRIDE_IOU = .75f
    private const val MIN_OVERRIDE_PRECISION = .85f
    private const val MIN_OVERRIDE_RECALL = .82f
    private const val RAW_MASK_SCORE_TIE = .025f
    private const val MAX_CELLS = 192 * 192
    private const val MAX_COMPONENTS = 256

    /** Probabilities are planar [background, backing, main-page], gray samples align 1:1. */
    fun select(
        raw: FloatArray?,
        native: FloatArray?,
        graySamples: IntArray,
        probabilities: FloatArray,
        width: Int,
        height: Int,
    ): Selection {
        val validInputs = width in 8..192 && height in 8..192 && width * height <= MAX_CELLS &&
            graySamples.size == width * height && probabilities.size == width * height * 3 &&
            probabilities.all { it.isFinite() && it in 0f..1f } && graySamples.all { it in 0..255 } &&
            (0 until width * height).all { i ->
                val total = probabilities[i] + probabilities[width * height + i] +
                    probabilities[2 * width * height + i]
                kotlin.math.abs(total - 1f) <= .001f
            }
        val rawValid = raw?.takeIf(::validQuad)
        val nativeValid = native?.takeIf(::validQuad)
        if (!validInputs) return Selection(nativeValid?.copyOf(), if (nativeValid != null) Source.NATIVE else Source.NONE,
            "invalid mask inputs; retain native", null, null, null, null)
        val proposal = makeMaskQuad(probabilities, width, height)
        val mask = proposal?.quad
        val rawM = rawValid?.let { metrics(it, probabilities, width, height) }
        val nativeM = nativeValid?.let { metrics(it, probabilities, width, height) }
        val maskM = mask?.let { metrics(it, probabilities, width, height) }
        val fallback = nativeValid?.copyOf()
        val fallbackSource = if (fallback != null) Source.NATIVE else Source.NONE
        if (mask == null) {
            return Selection(fallback, fallbackSource, "ambiguous or fragmented mask", rawM, nativeM, null, null)
        }
        if (!actualStructure(mask, graySamples, width, height)) {
            return Selection(fallback, fallbackSource, "mask lacks image structure", rawM, nativeM, maskM, mask)
        }
        if (!strong(maskM)) {
            return Selection(fallback, fallbackSource, "weak mask support", rawM, nativeM, maskM, mask)
        }

        // Prefer raw model corners when they are effectively tied with the derived mask quad.
        val best = if (rawValid != null && strong(rawM) &&
            actualStructure(rawValid, graySamples, width, height) &&
            rawM!!.score >= maskM!!.score - RAW_MASK_SCORE_TIE
        ) {
            rawValid to Source.RAW
        } else {
            mask to Source.MASK
        }
        val bestMetrics = if (best.second == Source.RAW) rawM!! else maskM!!
        if (nativeValid != null && nativeM != null &&
            bestMetrics.score >= nativeM.score + MIN_OVERRIDE_IMPROVEMENT
        ) {
            return Selection(
                best.first.copyOf(), best.second, "coherent mask supports candidate improvement",
                rawM, nativeM, maskM, mask,
            )
        }
        if (nativeValid != null) {
            return Selection(
                nativeValid.copyOf(), Source.NATIVE, "candidate improvement below threshold",
                rawM, nativeM, maskM, mask,
            )
        }
        return Selection(
            best.first.copyOf(), best.second, "coherent mask rescues missing native candidate",
            rawM, nativeM, maskM, mask,
        )
    }

    private fun strong(m: Metrics?): Boolean =
        m != null && m.iou >= MIN_OVERRIDE_IOU &&
            m.precision >= MIN_OVERRIDE_PRECISION && m.recall >= MIN_OVERRIDE_RECALL

    /** Re-score a source-image crop proposal against this mask without deriving a new quad. */
    fun evaluate(candidate: FloatArray, probabilities: FloatArray, width: Int, height: Int): Metrics? {
        if (width !in 8..192 || height !in 8..192 || probabilities.size != width * height * 3 ||
            probabilities.any { !it.isFinite() || it !in 0f..1f } || !validQuad(candidate)) return null
        return metrics(candidate, probabilities, width, height)
    }

    private fun validQuad(q: FloatArray): Boolean = validGeometry(q)

    /** Native fallback keeps its stricter area floor after source-image refinement. */
    internal fun validGeometry(q: FloatArray, minimumArea: Float = MIN_AREA): Boolean {
        if (q.size != 8 || q.any { !it.isFinite() || it !in 0f..1f }) return false
        val p = (0..3).map { q[it * 2].toDouble() to q[it * 2 + 1].toDouble() }
        var area2 = 0.0
        for (i in 0..3) {
            val a = p[i]
            val b = p[(i + 1) % 4]
            val c = p[(i + 2) % 4]
            if (kotlin.math.hypot(b.first - a.first, b.second - a.second) < MIN_EDGE) return false
            val cross = (b.first - a.first) * (c.second - b.second) - (b.second - a.second) * (c.first - b.first)
            if (cross <= 1e-5) return false // canonical clockwise in image coordinates
            area2 += a.first * b.second - b.first * a.second
        }
        return area2 * .5 >= minimumArea
    }

    private fun mainAt(p: FloatArray, i: Int): Boolean = p[2*p.size/3+i] >= MAIN_THRESHOLD &&
        p[2*p.size/3+i] >= maxOf(p[i],p[p.size/3+i])+DOMINANCE_MARGIN

    private data class MaskProposal(
        val quad: FloatArray,
        val componentRatio: Float,
        val meanMainProbability: Float,
    )

    private fun makeMaskQuad(probabilities: FloatArray, width: Int, height: Int): MaskProposal? {
        val cellCount = width * height
        val active = BooleanArray(cellCount) { mainAt(probabilities, it) }
        val visited = BooleanArray(cellCount)
        var largest = IntArray(0)
        var components = 0
        val queue = IntArray(cellCount)

        for (start in 0 until cellCount) {
            if (!active[start] || visited[start]) continue
            if (++components > MAX_COMPONENTS) return null

            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true
            while (head < tail) {
                val index = queue[head++]
                val x = index % width
                val y = index / width
                if (x > 0) tail = visit(index - 1, active, visited, queue, tail)
                if (x + 1 < width) tail = visit(index + 1, active, visited, queue, tail)
                if (y > 0) tail = visit(index - width, active, visited, queue, tail)
                if (y + 1 < height) tail = visit(index + width, active, visited, queue, tail)
            }
            if (tail > largest.size) largest = queue.copyOf(tail)
        }

        val activeCount = active.count { it }
        if (largest.size < cellCount * MIN_COMPONENT_FRACTION || largest.size > cellCount * MAX_COMPONENT_FRACTION || activeCount == 0) {
            return null
        }
        val componentRatio = largest.size.toFloat() / activeCount
        val meanMainProbability = largest.sumOf { probabilities[2 * cellCount + it].toDouble() }
            .toFloat() / largest.size
        if (componentRatio < .85f || meanMainProbability < .75f) return null

        val points = largest.map { (it % width).toDouble() to (it / width).toDouble() }
            .distinct()
            .sortedWith(compareBy<Pair<Double, Double>> { it.first }.thenBy { it.second })
        val hull = convexHull(points)
        if (hull.size < 4) return null

        val reduced = hull.toMutableList()
        while (reduced.size > 4) {
            var removeIndex = 0
            var leastArea = Double.POSITIVE_INFINITY
            for (index in reduced.indices) {
                val previous = reduced[(index + reduced.size - 1) % reduced.size]
                val current = reduced[index]
                val next = reduced[(index + 1) % reduced.size]
                val triangleArea = kotlin.math.abs(
                    (current.first - previous.first) * (next.second - current.second) -
                        (current.second - previous.second) * (next.first - current.first),
                )
                if (triangleArea < leastArea) {
                    leastArea = triangleArea
                    removeIndex = index
                }
            }
            reduced.removeAt(removeIndex)
        }

        val centerX = reduced.sumOf { it.first } / 4
        val centerY = reduced.sumOf { it.second } / 4
        val ordered = reduced.sortedBy { kotlin.math.atan2(it.second - centerY, it.first - centerX) }.toMutableList()
        // Ensure top-left starts the clockwise sequence (image coordinates have positive shoelace).
        if (signedArea(ordered) < 0) ordered.reverse()
        val first = ordered.indices.minByOrNull { ordered[it].first + ordered[it].second } ?: return null
        val rotated = ordered.indices.map { ordered[(first + it) % 4] }
        val quad = FloatArray(8)
        for (index in 0..3) {
            quad[index * 2] = ((rotated[index].first + .5) / width).toFloat()
            quad[index * 2 + 1] = ((rotated[index].second + .5) / height).toFloat()
        }
        return quad.takeIf(::validQuad)?.let { MaskProposal(it, componentRatio, meanMainProbability) }
    }

    private fun visit(index: Int, active: BooleanArray, visited: BooleanArray, queue: IntArray, tail: Int): Int {
        if (active[index] && !visited[index]) {
            visited[index] = true
            queue[tail] = index
            return tail + 1
        }
        return tail
    }

    private fun cross(
        origin: Pair<Double, Double>,
        first: Pair<Double, Double>,
        second: Pair<Double, Double>,
    ): Double = (first.first - origin.first) * (second.second - origin.second) -
        (first.second - origin.second) * (second.first - origin.first)

    private fun convexHull(points: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
        val lower = mutableListOf<Pair<Double, Double>>()
        for (point in points) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), point) <= 0) {
                lower.removeAt(lower.lastIndex)
            }
            lower.add(point)
        }

        val upper = mutableListOf<Pair<Double, Double>>()
        for (point in points.asReversed()) {
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), point) <= 0) {
                upper.removeAt(upper.lastIndex)
            }
            upper.add(point)
        }
        return lower.dropLast(1) + upper.dropLast(1)
    }

    private fun signedArea(points: List<Pair<Double, Double>>): Double {
        var twiceArea = 0.0
        for (index in points.indices) {
            val current = points[index]
            val next = points[(index + 1) % points.size]
            twiceArea += current.first * next.second - next.first * current.second
        }
        return twiceArea / 2
    }

    private fun inside(quad: FloatArray, x: Double, y: Double): Boolean {
        var hit = false
        for (index in 0..3) {
            val ax = quad[index * 2].toDouble()
            val ay = quad[index * 2 + 1].toDouble()
            val next = (index + 1) % 4
            val bx = quad[next * 2].toDouble()
            val by = quad[next * 2 + 1].toDouble()
            if ((ay > y) != (by > y) && x < (bx - ax) * (y - ay) / (by - ay) + ax) hit = !hit
        }
        return hit
    }

    private fun metrics(quad: FloatArray, probabilities: FloatArray, width: Int, height: Int): Metrics {
        var intersection = 0
        var union = 0
        var truePositive = 0
        var falsePositive = 0
        var falseNegative = 0
        for (index in 0 until width * height) {
            val isMain = mainAt(probabilities, index)
            val x = (index % width + .5) / width
            val y = (index / width + .5) / height
            val insideCandidate = inside(quad, x, y)
            if (isMain && insideCandidate) {
                intersection++
                truePositive++
            }
            if (isMain || insideCandidate) union++
            if (insideCandidate && !isMain) falsePositive++
            if (isMain && !insideCandidate) falseNegative++
        }
        val iou = if (union == 0) 0f else intersection.toFloat() / union
        val precision = truePositive.toFloat() / (truePositive + falsePositive).coerceAtLeast(1)
        val recall = truePositive.toFloat() / (truePositive + falseNegative).coerceAtLeast(1)
        return Metrics(iou, precision, recall, .55f * iou + .25f * precision + .20f * recall)
    }

    private fun actualStructure(quad: FloatArray, gray: IntArray, width: Int, height: Int): Boolean {
        var sampleCount = 0
        var sum = 0.0
        var sumSquared = 0.0
        var outsideCount = 0
        var outsideSum = 0.0
        var gradients = 0
        var comparisons = 0
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val index = y * width + x
                val value = gray[index].toDouble()
                if (!inside(quad, (x + .5) / width, (y + .5) / height)) {
                    outsideCount++
                    outsideSum += value
                    continue
                }
                sampleCount++
                sum += value
                sumSquared += value * value
                comparisons++
                if (kotlin.math.abs(value - gray[index + 1]) >= 12 ||
                    kotlin.math.abs(value - gray[index + width]) >= 12
                ) {
                    gradients++
                }
            }
        }
        if (sampleCount < 16) return false
        val mean = sum / sampleCount
        val standardDeviation = kotlin.math.sqrt((sumSquared / sampleCount - mean * mean).coerceAtLeast(0.0))
        val gradientFraction = gradients.toDouble() / comparisons.coerceAtLeast(1)
        val hasInteriorTexture = standardDeviation >= MIN_TEXTURE_STDDEV && gradientFraction >= MIN_GRADIENT_FRACTION
        val hasPageContrast = outsideCount >= 16 &&
            kotlin.math.abs(mean - outsideSum / outsideCount) >= MIN_BOUNDARY_CONTRAST
        return hasInteriorTexture || hasPageContrast
    }
}
