package org.oregonlandexplorer

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.maplibre.android.geometry.LatLng
import java.io.File
import kotlin.math.*

internal data class Opportunity(
    val point:LatLng, val name:String, val mapped:Boolean, val documented:Boolean,
    val exploration:Int, val seclusion:Int, val flags:Int, val miles:Double
) {
    val score get()=3*exploration+2*seclusion
    fun reasons():String {
        val labels=listOf("Woodland","Nearby water","Natural landmark nearby","Mixed habitats",
            "Natural pocket","Park setting","Trail network","Unnamed paths nearby",
            "Few mapped facilities","Sparse infrastructure")
        val order=if(mapped) listOf(6,7,2,1,3,4,0,5) else listOf(3,2,4,1,0,5)
        val evidence=order.filter { flags and (1 shl it)!=0 }.take(2).map { labels[it] }
        return (evidence.ifEmpty { listOf(if(mapped) "Mapped route" else "Natural cover") }+
            when {
                flags and 512!=0 -> listOf(labels[9])
                flags and 256!=0 -> listOf(labels[8])
                else -> emptyList()
            }).joinToString(" · ")
    }
}

internal data class NearbyResult(val site:Opportunity,val ownership:String,val management:String,val access:String) {
    fun label(center:LatLng)=with(site) {
        val angle=atan2((point.longitude-center.longitude)*cos(Math.toRadians(center.latitude)),
            point.latitude-center.latitude)
        val direction=if(miles<.05) "" else " "+listOf("N","NE","E","SE","S","SW","W","NW")[(8+(angle*4/PI).roundToInt())%8]
        "$name · %.1f mi$direction\n".format(miles)+
            (if(mapped) "Mapped" else "Inferred area")+" · Explore $exploration · Est. seclusion $seclusion\n"+
            reasons()+"\n"+access+"\n"+ownership+management
    }
}

internal object Nearby {
    @Synchronized private fun index(context:Context):File {
        val file=File(context.filesDir,"nearby-0160.sqlite")
        if(!file.exists()) {
            val tmp=File(file.path+".part")
            context.resources.openRawResource(R.raw.nearby).use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            }
            check(tmp.renameTo(file))
        }
        return file
    }

    fun search(context:Context,region:Region,center:LatLng,radius:Int,mapped:Boolean,
               inferred:Boolean,documented:Boolean,cancelled:()->Boolean={false}):List<NearbyResult> {
        if(!mapped && !inferred) return emptyList()
        val dy=radius/68.0
        val dx=dy/cos(Math.toRadians(abs(center.latitude)+dy)).coerceAtLeast(.01)
        val args=arrayOf(center.latitude-dy,center.latitude+dy,center.longitude-dx,center.longitude+dx)
        val sql="SELECT x,y,name,mapped,documented,exploration,seclusion,reasons FROM candidates WHERE y BETWEEN ? AND ? AND x BETWEEN ? AND ?"+
            (if(mapped && inferred) "" else if(mapped) " AND mapped=1" else " AND mapped=0")+
            (if(documented) " AND documented=1" else "")
        val rows=ArrayList<Opportunity>()
        SQLiteDatabase.openDatabase(index(context).path,null,SQLiteDatabase.OPEN_READONLY).use { db ->
            check(db.version==1)
            db.rawQuery(sql,args.map { it.toString() }.toTypedArray()).use { c ->
                while(c.moveToNext()) {
                    if(cancelled()) return emptyList()
                    val point=LatLng(c.getDouble(1),c.getDouble(0))
                    val miles=center.distanceTo(point)/1609.344
                    if(miles<=radius) rows.add(Opportunity(point,c.getString(2),c.getInt(3)==1,
                        c.getInt(4)==1,c.getInt(5),c.getInt(6),c.getInt(7),miles))
                }
            }
        }
        rows.sortWith(compareByDescending<Opportunity> { it.score }.thenBy { it.miles })
        val found=ArrayList<NearbyResult>()
        for(site in rows) {
            if(cancelled()) break
            if(found.any {
                val other=it.site
                val separation=when {
                    !site.mapped && !other.mapped -> max(1200.0,radius*110.0)
                    site.mapped && other.mapped && site.name==other.name && site.name!="Unnamed trail" -> 8000.0
                    else -> 500.0
                }
                other.point.distanceTo(site.point)<separation
            }) continue
            refine(region,site)?.let { found.add(it) }
            if(found.size==25) break
        }
        return found
    }

    private fun refine(region:Region,site:Opportunity):NearbyResult? {
        val p=site.point
        val land=region.publicLandAt(p.latitude,p.longitude)
        val parcels=region.select(p.latitude,p.longitude)
        if(land.any { it.accessRestriction!=null } || parcels.any { f ->
            listOf("access","legal_access","foot").any { RecreationEvidence.restriction(f.field(it))!=null }
        }) return null
        val details=parcels.ifEmpty { listOf(null) }.map { PropertyDetails(it,land) }
        val kinds=details.flatMap { listOf(it.parcelOwnership,it.pointOwnership) }.distinct()-Ownership.UNKNOWN
        val owner=when {
            kinds.size>1 || details.any { it.discrepancy } -> "Ownership records differ"
            kinds.isEmpty() -> "Ownership unknown"
            else -> kinds.first().name.lowercase().replaceFirstChar { it.uppercase() }+" ownership"
        }
        val manager=land.mapNotNull { it.management?.let { m -> "Managed by $m" } ?: if(it.role=="Owned or managed") it.agency?.let { a -> "Owned or managed by $a" } else null }
            .distinct().joinToString(", ")
        val evidence=when {
            site.documented -> "Documented access · OSM access tag"
            Ownership.PRIVATE in kinds || Ownership.TRIBAL in kinds -> "Access unverified · Check permission"
            land.any { it.recreation!=null } -> "Access unverified · General recreation area"
            else -> "Access unverified"
        }
        return NearbyResult(site,owner,if(manager.isBlank()) "" else " · $manager",evidence)
    }
}
