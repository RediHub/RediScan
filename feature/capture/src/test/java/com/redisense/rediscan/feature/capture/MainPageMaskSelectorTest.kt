package com.redisense.rediscan.feature.capture

import org.junit.Assert.*
import org.junit.Test

class MainPageMaskSelectorTest {
    private val w=64; private val h=64
    private fun q(l:Float,t:Float,r:Float,b:Float)=floatArrayOf(l,t,r,t,r,b,l,b)
    private fun fixture(main:(Int,Int)->Boolean, backing:(Int,Int)->Boolean={_,_->false}):FloatArray {
        val p=FloatArray(w*h*3)
        for(y in 0 until h)for(x in 0 until w){val i=y*w+x
            val m=main(x,y);val b=backing(x,y) && !m
            p[i]=if(!m&&!b).96f else .02f
            p[w*h+i]=if(b).96f else .02f
            p[2*w*h+i]=if(m).96f else .02f
        }
        return p
    }
    private fun texture():IntArray=IntArray(w*h){i-> val x=i%w;val y=i/w; if(((x/3+y/4)%2)==0) 40 else 190 }
    private fun rect(l:Int,t:Int,r:Int,b:Int):(Int,Int)->Boolean={x,y->x in l..r&&y in t..b}

    @Test fun smallerMainComponentWinsOverLargerBacking() {
        val p=fixture(rect(18,12,45,51),rect(5,5,58,58))
        val out=MainPageMaskSelector.select(q(.04f,.04f,.96f,.96f),q(.08f,.08f,.90f,.90f),texture(),p,w,h)
        assertEquals(MainPageMaskSelector.Source.MASK,out.source)
        assertNotNull(out.maskQuad); assertTrue(out.maskMetrics!!.iou>.80f)
    }

    @Test fun smallMainCardCanReplaceLargeBackingWithStrongMaskAndTexture() {
        val probabilities = fixture(rect(23, 25, 41, 35))
        val raw = q(23.5f/64f, 25.5f/64f, 41.5f/64f, 35.5f/64f)
        val native = q(.05f, .05f, .95f, .95f)
        val result = MainPageMaskSelector.select(raw, native, texture(), probabilities, w, h)
        assertEquals(MainPageMaskSelector.Source.RAW, result.source)
        assertTrue(result.rawMetrics!!.iou > .85f)
    }

    @Test fun refinedNativeCropRetainsItsStricterGeometryFloor() {
        val small = q(.25f, .25f, .55f, .55f)
        assertTrue(MainPageMaskSelector.validGeometry(small, .02f))
        assertFalse(MainPageMaskSelector.validGeometry(small, .12f))
        val collapsed = q(.25f, .25f, .28f, .95f)
        assertFalse(MainPageMaskSelector.validGeometry(collapsed, .02f))
    }

    @Test fun tinyHighConfidenceMaskCannotRescueMissingNative() {
        val probabilities = fixture(rect(30, 30, 34, 34))
        val result = MainPageMaskSelector.select(null, null, texture(), probabilities, w, h)
        assertEquals(MainPageMaskSelector.Source.NONE, result.source)
        assertNull(result.candidate)
    }

    @Test fun nativeRepairsUnsupportedRawCorner() {
        val p=fixture(rect(12,10,52,54)); val native=q(.17f,.14f,.82f,.86f)
        val raw=floatArrayOf(.17f,.14f,.82f,.14f,.82f,.86f,.17f,.62f)
        val out=MainPageMaskSelector.select(raw,native,texture(),p,w,h)
        assertEquals(MainPageMaskSelector.Source.NATIVE,out.source)
        assertTrue(out.nativeMetrics!!.score>out.rawMetrics!!.score)
    }

    @Test fun uniformGrayCannotAuthorizeMaskOverride() {
        val p=fixture(rect(12,10,52,54)); val gray=IntArray(w*h){128};val native=q(.04f,.04f,.96f,.96f)
        val out=MainPageMaskSelector.select(null,native,gray,p,w,h)
        assertEquals(MainPageMaskSelector.Source.NATIVE,out.source)
        assertEquals("mask lacks image structure",out.reason)
    }

    @Test fun rawCornersCanBeatIncorrectNativeWhenMaskStronglySupportsThem() {
        val p=fixture(rect(12,10,52,54))
        val raw=q(12.5f/64f,10.5f/64f,52.5f/64f,54.5f/64f)
        val native=q(.02f,.02f,.98f,.98f)
        val out=MainPageMaskSelector.select(raw,native,texture(),p,w,h)
        assertEquals(MainPageMaskSelector.Source.RAW,out.source)
        assertTrue(out.rawMetrics!!.score>out.nativeMetrics!!.score+.10f)
    }

    @Test fun missingNativeAndUniformImageCannotAcceptRawHallucination() {
        val p=fixture(rect(12,10,52,54));val gray=IntArray(w*h){128}
        val out=MainPageMaskSelector.select(q(.17f,.14f,.82f,.86f),null,gray,p,w,h)
        assertEquals(MainPageMaskSelector.Source.NONE,out.source)
        assertNull(out.candidate)
    }

    @Test fun weakMaskAndMissingNativeRejectRawCandidate() {
        val weak=fixture(rect(20,20,24,24))
        val out=MainPageMaskSelector.select(q(.2f,.2f,.8f,.8f),null,texture(),weak,w,h)
        assertEquals(MainPageMaskSelector.Source.NONE,out.source)
        assertNull(out.candidate)
    }

    @Test fun disconnectedSimilarMainComponentsRetainNative() {
        val left=rect(5,8,28,54)
        val right=rect(35,8,58,54)
        val p=fixture({ x,y -> left(x,y) || right(x,y) })
        val native=q(.04f,.04f,.96f,.96f)
        val out=MainPageMaskSelector.select(null,native,texture(),p,w,h)
        assertEquals(MainPageMaskSelector.Source.NATIVE,out.source)
        assertEquals("ambiguous or fragmented mask",out.reason)
    }

    @Test fun uniformOrWeakMasksRetainNative() {
        val native=q(.08f,.08f,.90f,.90f)
        val all=fixture({_,_->true})
        val allOut=MainPageMaskSelector.select(null,native,texture(),all,w,h)
        assertEquals(MainPageMaskSelector.Source.NATIVE,allOut.source)
        val weak=fixture(rect(20,20,24,24))
        assertEquals(MainPageMaskSelector.Source.NATIVE,
            MainPageMaskSelector.select(null,native,texture(),weak,w,h).source)
    }

    @Test fun rejectsCrossedNaNAndOutOfBoundsCandidates() {
        val p=fixture(rect(12,10,52,54));val gray=texture()
        val crossed=floatArrayOf(.1f,.1f,.9f,.9f,.9f,.1f,.1f,.9f)
        assertEquals(MainPageMaskSelector.Source.MASK,MainPageMaskSelector.select(crossed,null,gray,p,w,h).source)
        val nan=q(.1f,.1f,.9f,.9f).also{it[2]=Float.NaN}
        assertEquals(MainPageMaskSelector.Source.MASK,MainPageMaskSelector.select(nan,null,gray,p,w,h).source)
        val outside=q(-.1f,.1f,.9f,.9f)
        assertEquals(MainPageMaskSelector.Source.MASK,MainPageMaskSelector.select(outside,null,gray,p,w,h).source)
        val bad=p.copyOf().also{it[3]=Float.NaN}
        assertEquals(MainPageMaskSelector.Source.NATIVE,MainPageMaskSelector.select(null,q(.1f,.1f,.9f,.9f),gray,bad,w,h).source)
    }

    @Test fun skewedComponentProducesNonAxisAlignedQuad() {
        val p=fixture(main = { x,y -> x in (y/3+8)..(y/3+38) && y in 8..53 })
        val out=MainPageMaskSelector.select(null,q(.01f,.01f,.99f,.99f),texture(),p,w,h)
        val mq=out.maskQuad!!
        assertTrue(kotlin.math.abs(mq[0]-mq[6])>.04f || kotlin.math.abs(mq[1]-mq[3])>.04f)
    }

    @Test fun edgeTouchingComponentRemainsRepresentable() {
        val p=fixture(rect(0,8,42,54));val out=MainPageMaskSelector.select(null,q(.01f,.01f,.99f,.99f),texture(),p,w,h)
        assertNotNull(out.maskQuad)
        assertTrue(out.maskQuad!![0] < .03f)
    }

    @Test fun evaluateSupportsCropRescoreAndRejectsUnsafeQuad() {
        val p=fixture(rect(12,10,52,54))
        assertNotNull(MainPageMaskSelector.evaluate(q(.17f,.14f,.82f,.86f),p,w,h))
        assertNull(MainPageMaskSelector.evaluate(q(.1f,.1f,.9f,.9f).also{it[1]=Float.NaN},p,w,h))
    }

    @Test fun closeUpPageFilling88PercentOfFrameIsAccepted() {
        val p = fixture(rect(2, 2, 61, 61)) // 60x60 / 64x64 = 87.9%
        val raw = q(2.5f / 64f, 2.5f / 64f, 61.5f / 64f, 61.5f / 64f)
        val out = MainPageMaskSelector.select(raw, null, texture(), p, w, h)
        assertEquals(MainPageMaskSelector.Source.RAW, out.source)
        assertNotNull(out.candidate)
    }

    @Test fun cleanLowNoiseFlashPageWithBoundaryContrastIsAccepted() {
        val p = fixture(rect(4, 4, 59, 59))
        // Clean ISO-18 white page (220) on darker desk (90), zero interior noise
        val cleanPageOnDesk = IntArray(w * h) { i ->
            val x = i % w; val y = i / w
            if (x in 4..59 && y in 4..59) 220 else 90
        }
        val raw = q(4.5f / 64f, 4.5f / 64f, 59.5f / 64f, 59.5f / 64f)
        val out = MainPageMaskSelector.select(raw, null, cleanPageOnDesk, p, w, h)
        assertEquals(MainPageMaskSelector.Source.RAW, out.source)
        assertNotNull(out.candidate)
    }
}
