package org.oregonlandexplorer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.geojson.*

internal data class Spot(val name:String,val kind:String,val county:String,val x:Double,val y:Double,
                         val rank:Int,val key:String,val aliases:String) {
    fun feature()=Feature.fromGeometry(Point.fromLngLat(x,y)).apply {
        addStringProperty("name",name)
        addNumberProperty("rank",rank)
        addStringProperty("symbol",when(kind){
            "Community" -> "town"
            "Lake & pond","River & stream","Waterfall" -> "water"
            "Camping" -> "tent"
            "Summit","Viewpoint" -> "peak"
            "Boat access" -> "boat"
            "Trail","Trailhead" -> "walk"
            "Forest","Park & reserve","Day use" -> "tree"
            else -> "town"
        })
    }
}

// Each query owns its read-only connection. No cursor or SQLite page cache survives the work item.
internal class Discovery(context:Context,packages:List<MapPackage>) {
    private val files=buildList {
        val base=File(context.filesDir,"discovery-0130.sqlite")
        synchronized(Discovery::class.java) {
            if(!base.exists()) {
                val tmp=File(base.path+".part")
                context.resources.openRawResource(R.raw.discovery).use { input ->
                    tmp.outputStream().use { input.copyTo(it) }
                }
                check(tmp.renameTo(base))
            }
        }
        add(base)
        packages.filter { it.enabled && it.kind=="vector" }.map { File(it.directory,"discovery.sqlite") }
            .filterTo(this) { it.isFile }
    }

    private fun query(sql:String,vararg args:String):List<Spot> = files.flatMap { file ->
        runCatching {
            SQLiteDatabase.openDatabase(file.path,null,SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
                db.rawQuery("SELECT name,kind,county,x,y,z,key,aliases FROM spots $sql",args).use { c ->
                    buildList {
                        while(c.moveToNext()) add(Spot(c.getString(0),c.getString(1),c.getString(2),
                            c.getDouble(3),c.getDouble(4),c.getInt(5),c.getString(6),c.getString(7)))
                    }
                }
            }
        }.getOrElse { android.util.Log.e("Discovery","Index read failed",it); emptyList() }
    }

    fun visible(bounds:LatLngBounds,zoom:Int):FeatureCollection {
        val dy=bounds.latitudeSpan*.15
        val dx=bounds.longitudeSpan*.15
        val rows=query("WHERE z<=? AND y BETWEEN ? AND ? AND x BETWEEN ? AND ? ORDER BY z LIMIT 500",
            zoom.toString(),(bounds.latitudeSouth-dy).toString(),(bounds.latitudeNorth+dy).toString(),
            (bounds.longitudeWest-dx).toString(),(bounds.longitudeEast+dx).toString())
        return FeatureCollection.fromFeatures(rows.distinctBy { it.key to it.kind }.take(500).map { it.feature() })
    }

    // One insertion, deletion, substitution or swapped pair in a word.
    private fun close(a:String,b:String):Boolean {
        if(a==b) return true
        if(a.length<4 || kotlin.math.abs(a.length-b.length)>1) return false
        val i=a.commonPrefixWith(b).length
        if(a.length>b.length) return a.drop(i+1)==b.drop(i)
        if(b.length>a.length) return a.drop(i)==b.drop(i+1)
        return a.drop(i+1)==b.drop(i+1) || (i+1<a.length && a[i]==b[i+1] && a[i+1]==b[i] && a.drop(i+2)==b.drop(i+2))
    }

    fun search(raw:String):List<Spot> {
        val q=raw.take(72).lowercase().replace("'","").replace("’","").replace(Regex("[^a-z0-9]+")," ").trim()
        if(q.length<2) return emptyList()
        val tokens=q.split(" ")
        fun match(pattern:String)=query("JOIN words ON spots.rowid=words.docid WHERE words MATCH ? ORDER BY key=? DESC,z,length(key) LIMIT 120",pattern,q)
        val hits=match(tokens.joinToString(" ") { "$it*" }).toMutableList()
        if(hits.size<6 && q.length>=3) {
            hits+=query("WHERE key LIKE ? ORDER BY z LIMIT 25","%$q%")
            val long=tokens.maxBy { it.length }
            if(long.length>=4) {
                val patterns=tokens.filter { it.length>=3 }.map { it.take(3)+"*" }.toMutableSet()
                for(i in 0..2) patterns+=long.removeRange(i,i+1).take(3)+"*"
                val candidates=query("JOIN words ON spots.rowid=words.docid WHERE words MATCH ? LIMIT 1800",patterns.joinToString(" OR "))
                hits+=candidates.filter { spot ->
                    val words=(spot.key+" "+spot.aliases).split(" ")
                    tokens.all { t -> words.any { w -> w.startsWith(t) || close(t,w) } }
                }
            }
        }
        return hits.distinctBy { Triple(it.key,it.kind,it.county) }.sortedWith(compareBy<Spot>(
            { when { it.key==q -> 0; it.key.startsWith(q) -> 1; it.key.contains(q) -> 2; else -> 3 } },
            { if(it.kind=="Summit" && it.key.startsWith("mount ")) 7 else it.rank },{ it.name.length },{ it.name })).take(30)
    }
}
