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
            0xff4230ce.toInt(),0xffa121cc.toInt(),0xff162D60.toInt())
        private val limits = intArrayOf(0,50,152,304,609,1219)
        val depthLabels = listOf("Clear · zero snow or unavailable","Trace – 2 in","2 – 6 in",
            "6 – 12 in","12 – 24 in","24 – 48 in","Over 48 in").mapIndexed { i,label ->
            when (i) {
                0 -> label
                limits.size -> "$label (≥ ${limits.last()+1} mm)"
                else -> "$label (${limits[i-1]+1}–${limits[i]} mm)"
            }
        }
        fun category(mm: Int): Int {
            for (i in limits.indices) if (mm <= limits[i]) return i
            return limits.size
        }
        @Volatile var current: Snow? = null
        @Volatile var message = ""
        val busy = java.util.concurrent.atomic.AtomicBoolean()

        private const val MIRROR = "https://github.com/imissthefuhrer/Oregon-Land-Explorer/releases/download/snow-current/oregon-v1.gz"

        fun installCompact(source:InputStream,file:File,report:(String)->Unit) {
            val tmp=File(file.path+".part")
            val size=8+width*height*2
            try {
                GZIPInputStream(source,32768).use { gz ->
                    FileOutputStream(tmp).use { out ->
                        val buffer=ByteArray(32768)
                        var total=0
                        while(true) {
                            val n=gz.read(buffer)
                            if(n<0) break
                            total+=n
                            require(total<=size) { "Oversized snow file" }
                            out.write(buffer,0,n)
                            if(total%131072<n) report("Unpacking Oregon · ${total*100/size}%")
                        }
                        require(total==size) { "Incomplete Oregon grid" }
                        out.fd.sync()
                    }
                }
                val grid=Snow(tmp)
                require(grid.day<=LocalDate.now(ZoneOffset.UTC) && grid.mm(44.94,-123.03)>=0) {
                    "Check device date or snow file"
                }
                if(current?.day?.let { it>=grid.day }==true) return
                check(tmp.renameTo(file)) { "Check available storage" }
                current=grid
            } finally { tmp.delete() }
        }

        fun refresh(file: File, report: (String)->Unit):String {
            val today=LocalDate.now(ZoneOffset.UTC)
            val previous=current?.day
            val mirrorError=try {
                report("Downloading Oregon SNODAS · GitHub")
                val conn=URL(MIRROR).openConnection() as javax.net.ssl.HttpsURLConnection
                try {
                    conn.instanceFollowRedirects=true
                    conn.connectTimeout=15000
                    conn.readTimeout=30000
                    conn.useCaches=false
                    conn.setRequestProperty("Accept-Encoding","identity")
                    val code=conn.responseCode
                    if(code!=200) throw IOException("HTTP $code")
                    conn.inputStream.buffered().use { installCompact(it,file,report) }
                    android.util.Log.i("SnowRefresh","GitHub $code ${conn.url.host} saved ${current?.day}")
                } finally { conn.disconnect() }
                if(current?.day==today) return "Oregon SNODAS · GitHub"
                null
            } catch(e:Exception) {
                android.util.Log.w("SnowRefresh","GitHub unavailable",e)
                failure(e)
            }
            try {
                direct(file,report)
                if(mirrorError!=null && previous==current?.day) {
                    return "GitHub unavailable · saved data retained"
                }
                return "Latest available analysis saved"
            } catch(e:Exception) {
                if(mirrorError==null) return "GitHub data saved · newer NOAA data unavailable"
                throw IOException("GitHub: $mirrorError · NSIDC: ${failure(e)}",e)
            }
        }

        private fun direct(file: File, report: (String)->Unit) {

            val today = LocalDate.now(ZoneOffset.UTC)
            for (offset in 0L..6L) {
                val date = today.minusDays(offset)
                if (current?.day == date) return
                report("Checking NOAA · $date")
                val path = date.format(DateTimeFormatter.ofPattern("yyyy/MM_MMM",Locale.US))
                val stamp = date.toString().replace("-","")
                val url = URL("https://noaadata.apps.nsidc.org/NOAA/G02158/masked/$path/SNODAS_$stamp.tar")
                val conn = url.openConnection() as HttpURLConnection
                try {
                    conn.connectTimeout = 20000
                    conn.readTimeout = 60000
                    conn.useCaches = false
                    conn.setRequestProperty("Accept-Encoding","identity")
                    val code = conn.responseCode
                    android.util.Log.i("SnowRefresh","$date HTTP $code ${conn.url.host} ${conn.contentLengthLong} bytes")
                    if (code in listOf(404,410,204)) continue
                    if (code != 200) throw IOException("NOAA HTTP $code · retry later")
                    val counted = object: FilterInputStream(conn.inputStream) {
                        var total=0L
                        var next=0L
                        override fun read(b:ByteArray,off:Int,len:Int):Int {
                            val n=super.read(b,off,len)
                            if(n>0) total+=n
                            if(total>=next) {
                                report("$date · ${total/1024} KB received")
                                next=total+524288
                            }
                            return n
                        }
                    }
                    counted.buffered(65536).use { extract(it,date,file,report) }
                    return
                } finally { conn.disconnect() }
            }
            throw IOException("No NOAA archive in seven days · check device date")
        }

        fun failure(e:Exception):String = when(e) {
            is javax.net.ssl.SSLException -> "TLS failed · check clock and network"
            is UnknownHostException -> "Cannot resolve host · check internet or DNS"
            is SocketTimeoutException -> "Download timed out · retry on a stronger connection"
            is EOFException, is java.util.zip.ZipException -> "Incomplete NOAA archive · retry download"
            is SocketException -> "Connection interrupted · reconnect and retry"
            is FileNotFoundException, is SyncFailedException -> "Storage error · check free space"
            else -> e.message?.take(140) ?: e.javaClass.simpleName
        }

        // Sequential tar scan. Only inflate product 1036, checking gzip CRC through EOF.
        fun extract(stream: InputStream,date: LocalDate,file: File,report:(String)->Unit) {
            val input = DataInputStream(stream)
            val scratch=ByteArray(32768)
            fun discard(bytes:Int) {
                var left=bytes
                while(left>0) {
                    val n=min(left,scratch.size)
                    input.readFully(scratch,0,n)
                    left-=n
                }
            }
            val header = ByteArray(512)
            val tmp = File(file.path+".part")
            val stamp = date.toString().replace("-","")
            val prefix = "us_ssmv11036tS__T0001TTNATS${stamp}05HP001."
            var checked = false
            try {
                repeat(64) {
                    input.readFully(header)
                    val name = String(header,0,100).substringBefore('\u0000')
                    val size = String(header,124,12).trim { it <= ' ' }.toInt(8)
                    require(size in 1..50000000) { "Invalid NOAA archive member size" }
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
                                    listOf(date.year,date.monthValue,date.dayOfMonth)) { "Unexpected NOAA grid or date" }
                            checked = true
                        } else {
                            require(checked && name.endsWith(".dat.gz")) { "Missing NOAA depth header" }
                            val data = DataInputStream(gz)
                            val row = ByteArray(6935*2)
                            FileOutputStream(tmp).use { out ->
                                DataOutputStream(out).writeLong(date.toEpochDay())
                                repeat(3351) { y ->
                                    data.readFully(row)
                                    if(y in 780 until 780+height) out.write(row,0,width*2)
                                }
                                require(data.read()==-1)
                                report("Validating and saving $date")
                                out.fd.sync()
                            }
                            val next = Snow(tmp)
                            require(next.mm(44.94,-123.03) >= 0) { "Invalid Oregon depth grid" }
                            check(tmp.renameTo(file)) { "Cannot replace snow file · check storage" }
                            current = next
                            return
                        }
                        discard(member.left)
                    } else discard(size)
                    val pad = (512-size%512)%512
                    discard(pad)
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
    // MapLibre caches these PNGs as immutable. Version the palette independently of the raw grid.
    val key = "snow-v2-$day"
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
