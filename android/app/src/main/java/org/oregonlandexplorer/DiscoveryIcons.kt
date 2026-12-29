package org.oregonlandexplorer

import android.graphics.*
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.geometry.LatLng

internal fun discoveryIcons()=buildMap<String,Bitmap> {
    for(symbol in listOf("town","tree","water","peak","walk","boat","paddle","tent")) {
        val b=Bitmap.createBitmap(40,40,Bitmap.Config.ARGB_8888)
        b.density=320
        val c=Canvas(b)
        val p=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.WHITE }
        c.drawCircle(20f,20f,20f,p)
        p.color=Color.parseColor(when(symbol) {
            "town" -> "#21384a"
            "peak" -> "#704b39"
            "walk" -> "#E00089"
            "paddle" -> "#007974"
            "water","boat" -> "#136896"
            else -> "#176044"
        })
        c.drawCircle(20f,20f,17f,p)
        p.color=Color.WHITE
        p.strokeWidth=3f
        p.strokeCap=Paint.Cap.ROUND
        fun line(x:Int,y:Int,u:Int,v:Int)=c.drawLine(x.toFloat(),y.toFloat(),u.toFloat(),v.toFloat(),p)
        when(symbol) {
            "tree" -> { for(i in 0..7) line(20-i,11+i*2,20+i,11+i*2);line(20,25,20,30) }
            "water" -> for(y in listOf(17,24)) { line(10,y,16,y-3);line(16,y-3,23,y+1);line(23,y+1,30,y-2) }
            "paddle" -> {
                c.drawOval(8f,16f,32f,24f,p)
                line(13,30,27,10)
                line(12,29,15,25)
                line(25,15,28,11)
            }
            "boat" -> { line(9,14,29,26);line(10,27,30,27);line(16,11,28,17);line(28,17,31,15) }
            "peak","tent" -> {line(10,27,20,11);line(20,11,30,27);line(10,27,30,27)
                if(symbol=="tent") line(20,16,20,27) else line(16,19,24,19) }
            "walk" -> { c.drawCircle(22f,11f,3f,p);line(20,16,17,23);line(17,23,12,29);line(17,23,24,29);line(14,18,20,16);line(20,16,27,20);line(27,17,27,28) }
        }
        put(symbol,b)
    }
}

// Text and symbols use Android's text rasterizer. MapLibre owns all projection and gestures.
internal class DiscoveryLabels(context:android.content.Context):android.view.View(context) {
    var map:MapLibreMap?=null
    var rows=listOf<Spot>()
        set(value) { field=value; invalidate() }
    var selected:Spot?=null
        set(value) { field=value; invalidate() }
    var gps:LatLng?=null
        set(value) { field=value; invalidate() }
    val displayed=mutableListOf<String>()
    private val d=resources.displayMetrics.density
    private val symbols=discoveryIcons()
    private val pen=Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        textAlign=Paint.Align.CENTER
        strokeJoin=Paint.Join.ROUND
    }
    override fun onDraw(canvas:Canvas) {
        val m=map ?: return
        val z=m.cameraPosition.zoom.toFloat()
        val projection=m.projection
        val boxes=ArrayList<RectF>()
        displayed.clear()
        gps?.let {
            val p=projection.toScreenLocation(it)
            boxes.add(RectF(p.x-14*d,p.y-14*d,p.x+14*d,p.y+14*d))
        }
        fun place(r:Spot,chosen:Boolean) {
            if(!chosen && (r.displayZoom>maxOf(5f,z) || r.name==selected?.name)) return
            val p=projection.toScreenLocation(LatLng(r.y,r.x))
            if(p.x<0 || p.x>width || p.y<0 || p.y>height) return
            val symbol=r.symbol
            val town=r.kind=="Community"
            val quiet=r.neutral && !chosen
            val major=town && r.rank<=7
            val size=if(quiet) (10f+(z-10).coerceIn(0f,6f)*.25f)*d else (when { chosen -> 14f; major -> 14f; town -> 11.7f; else -> 10.7f }+
                (z-6).coerceIn(-1f,10f)*(if(major) .68f else .41f))*d
            pen.textSize=size
            pen.typeface=if(quiet) Typeface.DEFAULT else if(town || chosen) Typeface.DEFAULT_BOLD else Typeface.create("sans-serif-medium",Typeface.NORMAL)
            val radius=(if(chosen) 12 else if(quiet) 0 else if(town) 4 else 9)*d
            val lines=if(pen.measureText(r.name)>125*d && r.name.contains(' ')) {
                val mid=r.name.indices.filter { r.name[it]==' ' }.minBy { kotlin.math.abs(it-r.name.length/2) }
                listOf(r.name.take(mid),r.name.drop(mid+1))
            } else listOf(r.name)
            val half=lines.maxOf { pen.measureText(it) }/2+4*d
            if(2*half>=width) return
            val x=p.x.coerceIn(half,width-half)
            val h=size*1.12f*lines.size+5*d
            val box=RectF(x-half,p.y-radius-2*d,x+half,p.y+radius+h)
            fun free()=box.top>60*d && box.bottom<height && (box.right<width-104*d || box.bottom<height-110*d) && boxes.none { RectF.intersects(it,box) }
            var top=p.y+radius+size
            if(!free()) {
                box.offset(0f,-h+2*d)
                if(!chosen && !free()) {
                    if(r.boating && r.prominent) {
                        box.set(p.x-radius,p.y-radius,p.x+radius,p.y+radius)
                        if(free()) {
                            boxes.add(box)
                            canvas.drawBitmap(symbols.getValue(symbol),null,box,null)
                        }
                    }
                    return
                }
                top=p.y-radius-h+size
            }
            boxes.add(box)
            displayed.add(r.name)
            if(!chosen && !quiet) canvas.drawBitmap(symbols.getValue(symbol),null,RectF(p.x-radius,p.y-radius,p.x+radius,p.y+radius),null)
            val color=when {
                chosen -> 0xff91203b
                town -> 0xff182f40
                quiet -> if(symbol=="water") 0xff416977 else 0xff505b52
                symbol=="paddle" -> 0xff005951
                symbol=="walk" -> 0xff9a0059
                symbol=="water" || symbol=="boat" -> 0xff074f7c
                symbol=="peak" -> 0xff673c20
                else -> 0xff124c32
            }.toInt()
            for(line in lines) {
                pen.style=Paint.Style.STROKE
                pen.strokeWidth=(if(quiet) 2.4f else 3.4f)*d
                pen.color=0xfffffef7.toInt()
                canvas.drawText(line,x,top,pen)
                pen.style=Paint.Style.FILL
                pen.color=color
                canvas.drawText(line,x,top,pen)
                top+=size*1.12f
            }
        }
        selected?.let { place(it,true) }
        for(r in rows) place(r,false)
    }
}
