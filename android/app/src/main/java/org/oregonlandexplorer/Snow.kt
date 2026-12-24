package org.oregonlandexplorer

import java.io.*
import java.net.*
import java.nio.channels.FileChannel
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.*

class Snow(file: File) {
    companion object {
        const val width = 990
        const val height = 540
        val colors = intArrayOf(0,0xff97faff.toInt(),0xff37c3fc.toInt(),0xff1774ed.toInt(),
            0xff4230ce.toInt(),0xffa121cc.toInt(),0xffef2473.toInt())
        fun category(mm: Int) = when {
            mm <= 0 -> 0
            mm <= 50 -> 1
            mm <= 152 -> 2
            mm <= 304 -> 3
            mm <= 609 -> 4
            mm <= 1219 -> 5
            else -> 6
        }
        @Volatile var current: Snow? = null
        @Volatile var message = ""
        val busy = java.util.concurrent.atomic.AtomicBoolean()

        fun refresh(file: File) {
            val today = LocalDate.now(ZoneOffset.UTC)
            for (offset in 0L..6L) {
                val date = today.minusDays(offset)
                if (current?.day == date) return
                val path = date.format(DateTimeFormatter.ofPattern("yyyy/MM_MMM",Locale.US))
                val stamp = date.format(DateTimeFormatter.BASIC_ISO_DATE)
                val url = URL("https://noaadata.apps.nsidc.org/NOAA/G02158/masked/$path/SNODAS_$stamp.tar")
                val conn = url.openConnection() as HttpURLConnection
                try {
                    conn.connectTimeout = 15000
                    conn.readTimeout = 30000
                    if (conn.responseCode == 404) continue
                    require(conn.responseCode == 200)
                    conn.inputStream.buffered(65536).use { extract(it,date,file) }
                    return
                } finally { conn.disconnect() }
            }
            error("No recent data")
        }

        // Sequential tar scan. Only inflate product 1036, checking gzip CRC through EOF.
        fun extract(stream: InputStream,date: LocalDate,file: File) {
            val input = DataInputStream(stream)
            val header = ByteArray(512)
            val tmp = File(file.path+".part")
            val stamp = date.format(DateTimeFormatter.BASIC_ISO_DATE)
            val prefix = "us_ssmv11036tS__T0001TTNATS${stamp}05HP001."
            var checked = false
            try {
                repeat(64) {
                    input.readFully(header)
                    val name = String(header,0,100).substringBefore('\u0000')
                    val size = String(header,124,12).trim { it <= ' ' }.toInt(8)
                    require(size in 1..50000000)
                    if (name.startsWith(prefix)) {
                        val member = object: InputStream() {
                            var left = size
                            override fun read(): Int = if(left > 0) { left--; input.readUnsignedByte() } else -1
                            override fun read(b: ByteArray,o:Int,n:Int):Int {
                                if(left<=0) return -1
                                val count = min(n,left)
                                input.readFully(b,o,count)
                                left -= count
                                return count
                            }
                        }
                        val gz = GZIPInputStream(member,32768)
                        if(name.endsWith(".txt.gz")) {
                            val meta = gz.bufferedReader().readLines().associate {
                                it.substringBefore(':') to it.substringAfter(':').trim()
                            }
                            require(meta["Data units"]=="Meters / 1000.000000" &&
                                meta["No data value"]?.toDouble()==-9999.0 &&
                                meta["Start hour"]=="6" && meta["Number of columns"]=="6935" &&
                                meta["Number of rows"]=="3351" &&
                                listOf("year","month","day").map { meta["Start $it"]!!.toInt() } ==
                                    listOf(date.year,date.monthValue,date.dayOfMonth))
                            checked = true
                        } else {
                            require(checked && name.endsWith(".dat.gz"))
                            val data = DataInputStream(gz)
                            val row = ByteArray(6935*2)
                            FileOutputStream(tmp).use { out ->
                                DataOutputStream(out).writeLong(date.toEpochDay())
                                repeat(3351) { y ->
                                    data.readFully(row)
                                    if(y in 780 until 780+height) out.write(row,0,width*2)
                                }
                                require(data.read()==-1)
                                out.fd.sync()
                            }
                            val next = Snow(tmp)
                            require(next.mm(44.94,-123.03) >= 0)
                            check(tmp.renameTo(file))
                            current = next
                            return
                        }
                        require(member.left==0)
                    } else require(input.skipBytes(size)==size)
                    val pad = (512-size%512)%512
                    require(input.skipBytes(pad)==pad)
                }
                error("Missing depth")
            } finally { tmp.delete() }
        }
    }
    private val grid = FileInputStream(file).channel.use {
        require(it.size()==8L+width*height*2)
        it.map(FileChannel.MapMode.READ_ONLY,0,it.size())
    }
    val day = LocalDate.ofEpochDay(grid.getLong(0))
    val key = "snow-$day"
    fun status(): String {
        val hours = Duration.between(day.atTime(6,0).toInstant(ZoneOffset.UTC),Instant.now()).toHours()
        return "$day 06:00 UTC · ${hours}h old" + if(hours>=48) " · STALE" else ""
    }
    private fun col(lon:Double) = floor(lon*120+14968).toInt()
    private fun row(lat:Double) = floor(46.375*120-lat*120).toInt()
    private fun value(x:Int,y:Int) = if(x in 0 until width && y in 0 until height)
        grid.getShort(8+2*(y*width+x)).toInt() else -9999
    fun mm(lat:Double,lon:Double) = value(col(lon),row(lat))

    fun pixels(z:Int,x:Int,y:Int):IntArray {
        val span = 256.0*(1 shl z)
        val columns = IntArray(256) { col((x*256+it+0.5)/span*360-180) }
        val rows = IntArray(256) { row(Math.toDegrees(atan(sinh(PI*(1-2*(y*256+it+0.5)/span))))) }
        return IntArray(65536) { colors[category(value(columns[it%256],rows[it/256]))] }
    }
}
