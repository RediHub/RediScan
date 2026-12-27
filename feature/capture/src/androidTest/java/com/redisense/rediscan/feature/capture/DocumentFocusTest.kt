package com.redisense.rediscan.feature.capture

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redisense.rediscan.core.imaging.Quad
import com.redisense.rediscan.core.imaging.NativeImaging
import java.io.File
import kotlin.math.hypot
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Optional instrumentation args allow private local photos without adding them to repository fixtures. */
@RunWith(AndroidJUnit4::class)
class DocumentFocusTest {
    @Test fun foregroundSheetWinsOverInternalTable() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val args=InstrumentationRegistry.getArguments()
        val supplied=args.getString("cropInput")
        val file=if (supplied!=null) File(supplied) else File(context.cacheDir,"generic-focus-fixture.png")
        val truth=args.getString("cropExpected")?.split(',')?.map(String::toFloat)?.toFloatArray()
            ?: floatArrayOf(120f,150f,880f,150f,880f,1250f,120f,1250f)
        if (supplied==null) {
            val bitmap=Bitmap.createBitmap(1000,1400,Bitmap.Config.ARGB_8888)
            Canvas(bitmap).apply {
                drawColor(Color.rgb(110,110,110))
                drawRect(120f,150f,880f,1250f,Paint().apply { color=Color.rgb(220,220,220) })
                val ink=Paint().apply { color=Color.DKGRAY;strokeWidth=3f }
                for (y in 350..850 step 70) drawLine(120f,y.toFloat(),880f,y.toFloat(),ink)
                for (x in 300..700 step 200) drawLine(x.toFloat(),350f,x.toFloat(),1250f,ink)
            }
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) };bitmap.recycle()
        }
        val bounds=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeFile(file.path,bounds)
        try {
            val detector=CornerModel(context)
            val started=System.nanoTime()
            val result=detectStillDocumentWithMask(file,bounds.outWidth) { detector.predictStill(it) }
            Log.i("DocumentFocusProbe","elapsedMs=${(System.nanoTime()-started)/1_000_000},corners=${result?.toFloatArray()?.toList()}")
            assertNotNull("No document boundary",result)
            val points=result!!.toFloatArray()
            val tolerance=hypot(bounds.outWidth.toFloat(),bounds.outHeight.toFloat())*.03f
            for (i in 0..3) assertTrue("corner $i expected=${truth.toList()} actual=${points.toList()}",
                hypot(points[i*2]-truth[i*2],points[i*2+1]-truth[i*2+1])<tolerance)
        } finally { if (supplied==null) file.delete() }
    }
}
