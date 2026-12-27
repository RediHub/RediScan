package com.redisense.rediscan.feature.capture
import android.graphics.*
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File
class V2MaskRuntimeTest {
    @Test fun graphLoadsAndReturnsSourceAlignedMask() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val b=Bitmap.createBitmap(100,200,Bitmap.Config.ARGB_8888);b.eraseColor(Color.WHITE)
        val p=CornerModel(context).predictStill(b) ?: error("V2 model inference failed")
        assertNotNull(p.quad);assertEquals(512,p.maskWidth);assertEquals(3*512*512,p.probabilities!!.size)
        assertTrue(p.probabilities.all { it.isFinite() && it in 0f..1f });b.recycle()
    }
    @Test fun maskCropRetainsNonConvexShapeAndDoesNotMutateSource() {
        val ctx=InstrumentationRegistry.getInstrumentation().targetContext
        val file=File.createTempFile("v2-mask-test", ".png",ctx.cacheDir)
        val source=Bitmap.createBitmap(100,100,Bitmap.Config.ARGB_8888);source.eraseColor(Color.RED)
        val plane=512*512;val p=FloatArray(3*plane)
        for(y in 0 until 512) for(x in 0 until 512) {
            val main=x in 50..450 && y in 50..450 && !(x>250 && y<200)
            p[(if(main) 2 else 0)*plane+y*512+x]=1f
        }
        V2Masks.remember(file,StillPrediction(null,p,512,512))
        val out=V2Masks.crop(ctx,file,source)
        assertTrue(out.width in 75..85);assertTrue(out.height in 75..85)
        assertEquals(Color.WHITE,out.getPixel(out.width-5,5))
        assertEquals(Color.RED,out.getPixel(5,5));assertEquals(Color.RED,source.getPixel(90,10))
        out.recycle();source.recycle();file.delete()
    }
    @Test fun preprocessingUsesRgbZeroOneAndNeutralLetterbox() {
        val input=V2ModelPreprocessing.fromPixels(IntArray(100*200) { Color.RED },100,200)
        assertEquals(127/255f,input.get(0),.001f)
        assertEquals(1f,input.get(512*1024+512),.001f)
        assertEquals(0f,input.get(1024*1024+512*1024+512),.001f)
    }
}
