package org.oregonlandexplorer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import java.io.File
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.geojson.*

internal data class Spot(val name:String,val kind:String,val county:String,val x:Double,val y:Double,
                         val rank:Int,val key:String,val aliases:String,val hint:String="") {
    val recreation get()=hint=="oprd" || hint=="odfw" || hint=="mapped"
    val boating get()=kind in boatKinds
    val prominent get()=hint!="restricted" && (kind in landmarks || kind in launches)
    val neutral get()=kind!="Community" && !recreation && !prominent
    companion object {
        val landmarks=setOf("Rock","Summit","Pillar","Arch","Waterfall","Trailhead","Viewpoint","Cliff","Gap")
        val launches=setOf("Hand carry / nonmotor","Ramp + hand carry","Trailered ramp","Boat facility")
        val boatKinds=launches+setOf("Boating · check restrictions","Dock · launch unknown","Boat access")
    }
    val displayZoom get()=when {
        hint=="restricted" -> maxOf(14,rank)
        hint=="oprd" -> 8
        hint=="odfw" -> 9
        hint=="large" -> 10
        prominent -> rank
        kind=="Trail" -> maxOf(rank,12)
        hint=="mapped" -> 11
        kind=="Lake & pond" -> 14
        kind=="Park & reserve" -> maxOf(11,rank)
        kind in listOf("Boat access","Camping","Trailhead","Day use","Viewpoint") -> 13
        else -> rank
    }
    fun feature()=Feature.fromGeometry(Point.fromLngLat(x,y)).apply {
        addStringProperty("name",name)
    }
    val symbol get()=when(kind){
            "Community" -> "town"
            "Lake & pond","River & stream","Waterfall" -> "water"
            "Camping" -> "tent"
            "Rock","Summit","Pillar","Arch","Cliff","Gap","Viewpoint" -> "peak"
            "Hand carry / nonmotor" -> "paddle"
            "Boat access","Ramp + hand carry","Trailered ramp","Boat facility" -> "boat"
            "Trail","Trailhead" -> "walk"
            "Forest","Park & reserve","Day use" -> "tree"
            else -> "town"
        }
}

// Each query owns its read-only connection. No cursor or SQLite page cache survives the work item.
internal class Discovery(context:Context,packages:List<MapPackage>) {
    // Hints refer only to immutable v0.13.0 row IDs. Extension records default to neutral.
    private val hints=context.resources.openRawResource(R.raw.priorities).bufferedReader().useLines { lines ->
        lines.associate { it.substringBefore('\t').toLong() to it.substringAfter('\t') }
    }
    private val files=buildList {
        val base=File(context.filesDir,"discovery-0150.sqlite")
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
                db.rawQuery("SELECT name,kind,county,x,y,z,key,aliases,spots.rowid FROM spots $sql",args).use { c ->
                    buildList {
                        while(c.moveToNext()) add(Spot(c.getString(0),c.getString(1),c.getString(2),
                            c.getDouble(3),c.getDouble(4),c.getInt(5),c.getString(6),c.getString(7),
                            if(file==files.first()) hints[c.getLong(8)].orEmpty() else ""))
                    }
                }
            }
        }.getOrElse { android.util.Log.e("Discovery","Index read failed",it); emptyList() }
    }

    fun visible(bounds:LatLngBounds,zoom:Int):List<Spot> {
        val dy=bounds.latitudeSpan*.15
        val dx=bounds.longitudeSpan*.15
        val rows=query("WHERE z<=? AND y BETWEEN ? AND ? AND x BETWEEN ? AND ? ORDER BY z LIMIT 2400",
            (if(zoom<8) zoom else maxOf(zoom,11)).toString(),(bounds.latitudeSouth-dy).toString(),(bounds.latitudeNorth+dy).toString(),
            (bounds.longitudeWest-dx).toString(),(bounds.longitudeEast+dx).toString())
        return rows.filter { it.displayZoom<=zoom }.sortedWith(compareBy<Spot>(
            { when { it.hint=="oprd" && zoom<12 -> -1; it.kind=="Community" && it.rank<=8 -> 0; it.kind=="Hand carry / nonmotor" -> if("floating kayak dock" in it.aliases) 0 else 1
                it.kind=="Trailhead" || it.hint=="oprd" || it.hint=="odfw" -> 2
                it.boating && it.prominent -> 3
                it.prominent || it.kind=="Community" -> 4
                it.recreation || it.kind=="Trail" -> 5
                else -> 6 } },
            { it.displayZoom },{ it.rank })).distinctBy { Triple(it.key,if(it.kind=="Pillar" || it.kind=="Rock") "Summit" else it.kind,it.county) }.take(500)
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
