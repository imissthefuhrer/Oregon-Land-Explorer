package org.oregonlandexplorer

import android.graphics.*
import org.maplibre.android.maps.Style

internal fun Style.discoveryIcons() {
    for(symbol in listOf("town","tree","water","peak","walk","boat","tent")) {
        val b=Bitmap.createBitmap(40,40,Bitmap.Config.ARGB_8888)
        b.density=320
        val c=Canvas(b)
        val p=Paint(Paint.ANTI_ALIAS_FLAG).apply { color=Color.WHITE }
        c.drawCircle(20f,20f,20f,p)
        p.color=Color.parseColor(when(symbol) {
            "town" -> "#21384a"
            "peak" -> "#704b39"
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
            "boat" -> { line(10,22,30,22);line(14,26,26,26);line(19,11,19,21);line(19,11,26,18) }
            "peak","tent" -> {line(10,27,20,11);line(20,11,30,27);line(10,27,30,27)
                if(symbol=="tent") line(20,16,20,27) else line(16,19,24,19) }
            "walk" -> { c.drawCircle(22f,11f,3f,p);line(20,16,17,23);line(17,23,12,29);line(17,23,24,29);line(14,18,20,16);line(20,16,27,20);line(27,17,27,28) }
        }
        addImage("ole-$symbol",b)
    }
}
