package org.oregonlandexplorer

import android.graphics.*

/** Original repeating tiles, shared by the native renderer and the layer key. */
internal object MapTextures {
    val tiles by lazy {
        fun tile(w:Int,h:Int,draw:Canvas.(Paint)->Unit):Bitmap {
            val b=Bitmap.createBitmap(w*2,h*2,Bitmap.Config.ARGB_8888)
            b.density=320
            Canvas(b).apply {
                scale(2f,2f)
                draw(Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth=1.2f })
            }
            return b
        }
        fun cover(wet:Boolean)=tile(32,32) { p ->
            for(i in 0..1) {
                save()
                translate(8f+16*i,8f+16*i)
                if(wet) {
                    p.color=Color.parseColor("#488B49")
                    drawLines(floatArrayOf(-4f,-2f,-1f,2f,0f,-4f,0f,2f,1f,2f,4f,-2f),p)
                    p.color=Color.parseColor("#368F9E")
                    drawLines(floatArrayOf(-5f,3f,5f,3f,12f,-2f,18f,-2f),p)
                } else {
                    p.color=Color.parseColor("#39753D")
                    drawPath(Path().apply {
                        moveTo(0f,-5f)
                        lineTo(-3f,0f); lineTo(-1.6f,0f); lineTo(-4f,3f)
                        lineTo(4f,3f); lineTo(1.6f,0f); lineTo(3f,0f); close()
                    },p)
                    drawLine(0f,2f,0f,5f,p)
                }
                restore()
            }
        }
        // Paint casing and core together so the transparent intervals always align.
        fun route(color:String,period:Int,length:Float)=tile(period,6) { p ->
            for(edge in listOf(true,false)) {
                p.color=Color.parseColor(if(edge) "#FFFFFF" else color)
                p.strokeWidth=if(edge) 5.8f else 3.8f
                if(length==0f) drawCircle(4f,3f,p.strokeWidth/2,p)
                else {
                    val start=(period-length)/2
                    drawLine(start,3f,period-start,3f,p)
                }
            }
        }
        mapOf("trees" to cover(false),"reeds" to cover(true),
            "hike" to route("#E00089",16,10f),"multi" to route("#008D83",16,8f),
            "dots" to route("#7545BD",8,0f),
            "closed" to tile(16,6) { p ->
                drawColor(Color.parseColor("#555555"))
                p.color=Color.WHITE
                p.strokeWidth=2f
                drawLines(floatArrayOf(5f,0f,2f,6f,10f,0f,7f,6f),p)
            })
    }
}
