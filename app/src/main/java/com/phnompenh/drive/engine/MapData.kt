package com.phnompenh.drive.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object RoadClass {
    const val TRUNK = 0
    const val PRIMARY = 1
    const val SECONDARY = 2
    const val TERTIARY = 3
    const val RESIDENTIAL = 4
    const val SERVICE = 5
    const val FOOT = 6
}

object BuildingKind {
    const val OTHER = 0
    const val RESIDENTIAL = 1
    const val SHOP = 2
    const val APARTMENT = 3
    const val HOTEL = 4
    const val SCHOOL = 5
    const val TEMPLE = 6
    const val MARKET = 7
    const val GOVERNMENT = 8
    const val INDUSTRIAL = 9
}

class Road(
    @JvmField val nameOff: Int,
    @JvmField var cls: Int,
    @JvmField val lanes: Int,
    @JvmField val flags: Int,
    @JvmField val firstPt: Int,
    @JvmField val ptCount: Int
)

class Building(
    @JvmField val nameOff: Int,
    @JvmField val kind: Int,
    @JvmField var tile: Int,
    @JvmField val levels: Int,
    @JvmField var height: Float,
    @JvmField val firstPt: Int,
    @JvmField val ptCount: Int,
    @JvmField var roofShape: String = "",
    @JvmField var roofHeight: Float = -1f,
    @JvmField var roofColorRgb: Int = -1,
    @JvmField var wallColorRgb: Int = -1,
    @JvmField var wallMat: String = "",
    @JvmField var roofMat: String = ""
)

class WaterPoly(
    @JvmField val firstPt: Int,
    @JvmField val ptCount: Int
)

class BridgeSeg(
    @JvmField val ax: Float,
    @JvmField val az: Float,
    @JvmField val bx: Float,
    @JvmField val bz: Float,
    @JvmField val halfW: Float,
    @JvmField val ya: Float,
    @JvmField val yb: Float,
    @JvmField val elevated: Boolean
)

data class LiveBuildingFootprint(
    val name: String,
    val kind: Int,
    val levels: Int,
    val height: Float,
    val latPts: DoubleArray,
    val lonPts: DoubleArray,
    val roofShape: String = "",
    val roofHeight: Float = -1f,
    val roofColorRgb: Int = -1,
    val wallColorRgb: Int = -1
)

class BuildingGrid {
    var cellSize: Float = 50f
        private set
    var originX: Float = 0f
        private set
    var originZ: Float = 0f
        private set
    var cellsX: Int = 0
        private set
    var cellsZ: Int = 0
        private set

    private var cellStart: IntArray = IntArray(0)
    private var items: IntArray = IntArray(0)
    private var collStart: IntArray = IntArray(0)
    private var collItems: IntArray = IntArray(0)
    private var stamp: IntArray = IntArray(0)
    private var curStamp: Int = 1

    val empty: Boolean get() = items.isEmpty()

    fun build(buildings: List<Building>, ptsX: FloatArray, ptsZ: FloatArray, cellSize: Float) {
        this.cellSize = if (cellSize > 1f) cellSize else 50f
        cellStart = IntArray(0)
        items = IntArray(0)
        collStart = IntArray(0)
        collItems = IntArray(0)
        stamp = IntArray(0)
        curStamp = 1
        if (buildings.isEmpty() || ptsX.isEmpty()) {
            cellsX = 0
            cellsZ = 0
            return
        }

        var minX = 1e30f
        var maxX = -1e30f
        var minZ = 1e30f
        var maxZ = -1e30f
        for (i in ptsX.indices) {
            val px = ptsX[i]
            val pz = ptsZ[i]
            if (px < minX) minX = px
            if (px > maxX) maxX = px
            if (pz < minZ) minZ = pz
            if (pz > maxZ) maxZ = pz
        }
        originX = minX
        originZ = minZ
        cellsX = max(1, ((maxX - minX) / this.cellSize).toInt() + 1)
        cellsZ = max(1, ((maxZ - minZ) / this.cellSize).toInt() + 1)
        if (cellsX.toLong() * cellsZ.toLong() > 4_000_000L) {
            cellsX = 0
            cellsZ = 0
            return
        }

        val cells = cellsX * cellsZ
        val counts = IntArray(cells + 1)
        val collCounts = IntArray(cells + 1)

        fun clampCx(x: Float): Int {
            var cx = ((x - originX) / this.cellSize).toInt()
            if (cx < 0) cx = 0
            if (cx >= cellsX) cx = cellsX - 1
            return cx
        }

        fun clampCz(z: Float): Int {
            var cz = ((z - originZ) / this.cellSize).toInt()
            if (cz < 0) cz = 0
            if (cz >= cellsZ) cz = cellsZ - 1
            return cz
        }

        val bCount = buildings.size
        val bcell = IntArray(bCount)
        val sx0 = IntArray(bCount)
        val sz0 = IntArray(bCount)
        val sx1 = IntArray(bCount)
        val sz1 = IntArray(bCount)
        var totalCollRefs = 0

        for (i in 0 until bCount) {
            val b = buildings[i]
            var sx = 0f
            var sz = 0f
            var bMinX = 1e30f
            var bMaxX = -1e30f
            var bMinZ = 1e30f
            var bMaxZ = -1e30f
            val n = b.ptCount
            for (k in 0 until n) {
                val vx = ptsX[b.firstPt + k]
                val vz = ptsZ[b.firstPt + k]
                sx += vx
                sz += vz
                if (vx < bMinX) bMinX = vx
                if (vx > bMaxX) bMaxX = vx
                if (vz < bMinZ) bMinZ = vz
                if (vz > bMaxZ) bMaxZ = vz
            }
            val cx = clampCx(sx / n)
            val cz = clampCz(sz / n)
            val c = cz * cellsX + cx
            bcell[i] = c
            counts[c + 1]++

            val x0 = clampCx(bMinX)
            val z0 = clampCz(bMinZ)
            val x1 = clampCx(bMaxX)
            val z1 = clampCz(bMaxZ)
            sx0[i] = x0
            sz0[i] = z0
            sx1[i] = x1
            sz1[i] = z1
            for (gz in z0..z1) {
                for (gx in x0..x1) {
                    collCounts[gz * cellsX + gx + 1]++
                    totalCollRefs++
                }
            }
        }

        for (c in 0 until cells) {
            counts[c + 1] += counts[c]
            collCounts[c + 1] += collCounts[c]
        }

        cellStart = counts
        items = IntArray(bCount)
        val cursor = counts.copyOf(cells)
        for (i in 0 until bCount) {
            items[cursor[bcell[i]]++] = i
        }

        collStart = collCounts
        collItems = IntArray(totalCollRefs)
        val collCursor = collCounts.copyOf(cells)
        for (i in 0 until bCount) {
            for (gz in sz0[i]..sz1[i]) {
                for (gx in sx0[i]..sx1[i]) {
                    collItems[collCursor[gz * cellsX + gx]++] = i
                }
            }
        }
        stamp = IntArray(bCount)
    }

    fun cellRange(x: Float, z: Float, radius: Float, out: IntArray) {
        if (cellsX <= 0 || cellsZ <= 0) {
            out[0] = 0; out[1] = 0; out[2] = -1; out[3] = -1
            return
        }
        var x0 = ((x - radius - originX) / cellSize).toInt()
        var x1 = ((x + radius - originX) / cellSize).toInt()
        var z0 = ((z - radius - originZ) / cellSize).toInt()
        var z1 = ((z + radius - originZ) / cellSize).toInt()
        if (x0 < 0) x0 = 0
        if (z0 < 0) z0 = 0
        if (x1 >= cellsX) x1 = cellsX - 1
        if (z1 >= cellsZ) z1 = cellsZ - 1
        if (x1 < x0) x1 = x0 - 1
        if (z1 < z0) z1 = z0 - 1
        out[0] = x0; out[1] = z0; out[2] = x1; out[3] = z1
    }

    inline fun query(x: Float, z: Float, radius: Float, fn: (Int) -> Unit) {
        if (collItemsEmpty() || cellsX <= 0 || cellsZ <= 0) return
        val range = queryRangeTmp
        cellRange(x, z, radius, range)
        val x0 = range[0]
        val z0 = range[1]
        val x1 = range[2]
        val z1 = range[3]
        if (x1 < x0 || z1 < z0) return
        val s = nextStamp()
        val cStart = collStartRaw()
        val cItems = collItemsRaw()
        val st = stampRaw()
        for (cz in z0..z1) {
            for (cx in x0..x1) {
                val c = cz * cellsX + cx
                for (k in cStart[c] until cStart[c + 1]) {
                    val idx = cItems[k]
                    if (st[idx] != s) {
                        st[idx] = s
                        fn(idx)
                    }
                }
            }
        }
    }

    inline fun forEachInCell(cx: Int, cz: Int, fn: (Int) -> Unit) {
        if (cx < 0 || cz < 0 || cx >= cellsX || cz >= cellsZ) return
        val c = cz * cellsX + cx
        val start = cellStartRaw()
        val it = itemsRaw()
        for (k in start[c] until start[c + 1]) {
            fn(it[k])
        }
    }

    @PublishedApi internal val queryRangeTmp = IntArray(4)
    @PublishedApi internal fun collItemsEmpty() = collItems.isEmpty()
    @PublishedApi internal fun collStartRaw() = collStart
    @PublishedApi internal fun collItemsRaw() = collItems
    @PublishedApi internal fun cellStartRaw() = cellStart
    @PublishedApi internal fun itemsRaw() = items
    @PublishedApi internal fun stampRaw() = stamp
    @PublishedApi internal fun nextStamp(): Int {
        curStamp++
        if (curStamp == 0) {
            stamp.fill(0)
            curStamp = 1
        }
        return curStamp
    }
}

class MapData {
    var lat0: Double = 0.0
    var lon0: Double = 0.0
    var minX: Float = 0f
    var maxX: Float = 0f
    var minZ: Float = 0f
    var maxZ: Float = 0f

    var names: ByteArray = ByteArray(0)
    var roads: ArrayList<Road> = ArrayList()
    var roadPtsX: FloatArray = FloatArray(0)
    var roadPtsZ: FloatArray = FloatArray(0)
    var buildings: ArrayList<Building> = ArrayList()
    var buildPtsX: FloatArray = FloatArray(0)
    var buildPtsZ: FloatArray = FloatArray(0)
    var waters: ArrayList<WaterPoly> = ArrayList()
    var waterPtsX: FloatArray = FloatArray(0)
    var waterPtsZ: FloatArray = FloatArray(0)
    var bridgeSegs: ArrayList<BridgeSeg> = ArrayList()

    val grid: BuildingGrid = BuildingGrid()
    var lastError: String = ""
        private set

    private var roadSegAx = FloatArray(0)
    private var roadSegAz = FloatArray(0)
    private var roadSegBx = FloatArray(0)
    private var roadSegBz = FloatArray(0)
    private var roadSegHalf = FloatArray(0)
    private var roadSegRoad = IntArray(0)
    private var roadGridOffsets = IntArray(0)
    private var roadGridData = IntArray(0)

    fun worldFromLatLon(lat: Double, lon: Double, outXZ: FloatArray) {
        val mPerDegLat = 110574.0
        val mPerDegLon = 111320.0 * kotlin.math.cos(lat0 * kotlin.math.PI / 180.0)
        outXZ[0] = ((lon - lon0) * mPerDegLon).toFloat()
        outXZ[1] = ((lat0 - lat) * mPerDegLat).toFloat()
    }

    fun latLonFromWorld(x: Float, z: Float): Pair<Double, Double> {
        val mPerDegLat = 110574.0
        val mPerDegLon = 111320.0 * kotlin.math.cos(lat0 * kotlin.math.PI / 180.0)
        val lat = lat0 - (z.toDouble() / mPerDegLat)
        val lon = lon0 + (x.toDouble() / mPerDegLon)
        return lat to lon
    }

    fun roadWidth(cls: Int): Float = when (cls) {
        RoadClass.TRUNK -> 18f
        RoadClass.PRIMARY -> 15f
        RoadClass.SECONDARY -> 12f
        RoadClass.TERTIARY -> 10f
        RoadClass.RESIDENTIAL -> 7.5f
        RoadClass.SERVICE -> 5f
        else -> 2.2f
    }

    fun drivable(cls: Int): Boolean = cls <= RoadClass.RESIDENTIAL

    fun name(off: Int): String {
        if (off == -1 || off < 0 || off >= names.size) return ""
        var end = off
        while (end < names.size && names[end].toInt() != 0) end++
        return String(names, off, end - off, Charsets.UTF_8)
    }

    private fun saneShape(first: Long, count: Long, total: Int, minCount: Int = 3): Boolean {
        if (count < minCount.toLong()) return false
        if (first < 0L || first > total.toLong()) return false
        return first + count <= total.toLong()
    }

    fun load(data: ByteArray): Boolean {
        roads.clear()
        buildings.clear()
        waters.clear()
        bridgeSegs.clear()
        lastError = ""

        fun fail(why: String): Boolean {
            lastError = why
            return false
        }

        if (data.size < 64) return fail("buffer too small")
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)

        val magic = ByteArray(8)
        buf.get(magic)
        if (!magic.contentEquals("PPMAP001".toByteArray(Charsets.US_ASCII))) return fail("bad magic")
        val version = buf.int
        if (version != 1) return fail("bad version")
        /* val flags = */ buf.int
        val namesBytes = buf.int.toLong() and 0xFFFFFFFFL
        lat0 = buf.double
        lon0 = buf.double
        minX = buf.float
        maxX = buf.float
        minZ = buf.float
        maxZ = buf.float
        if (!(maxX > minX) || !(maxZ > minZ)) return fail("degenerate bounds")
        if (namesBytes > buf.remaining().toLong()) return fail("name blob larger than file")

        val nRoadsL = buf.int.toLong() and 0xFFFFFFFFL
        val nRoadPtsL = buf.int.toLong() and 0xFFFFFFFFL
        val nBuildingsL = buf.int.toLong() and 0xFFFFFFFFL
        val nBuildPtsL = buf.int.toLong() and 0xFFFFFFFFL
        val nWatersL = buf.int.toLong() and 0xFFFFFFFFL
        val nWaterPtsL = buf.int.toLong() and 0xFFFFFFFFL

        if (nRoadsL > 400_000L || nBuildingsL > 600_000L || nRoadPtsL > 8_000_000L || nBuildPtsL > 8_000_000L) {
            return fail("implausible counts")
        }

        val nRoads = nRoadsL.toInt()
        val nRoadPts = nRoadPtsL.toInt()
        val nBuildings = nBuildingsL.toInt()
        val nBuildPts = nBuildPtsL.toInt()
        val nWaters = nWatersL.toInt()
        val nWaterPts = nWaterPtsL.toInt()

        names = ByteArray(namesBytes.toInt())
        if (names.isNotEmpty()) {
            if (buf.remaining() < names.size) return fail("name blob truncated")
            buf.get(names)
            names[names.size - 1] = 0
        }

        if (buf.remaining() < nRoads * 16) return fail("road table truncated")
        roads = ArrayList(nRoads)
        for (i in 0 until nRoads) {
            val nameOff = buf.int
            val clsRaw = buf.get().toInt() and 0xFF
            val lanes = buf.get().toInt() and 0xFF
            val rFlags = buf.get().toInt() and 0xFF
            /* pad */ buf.get()
            val firstPt = buf.int.toLong() and 0xFFFFFFFFL
            val ptCount = buf.int.toLong() and 0xFFFFFFFFL
            if (!saneShape(firstPt, ptCount, nRoadPts, 2)) return fail("road shape out of range")
            val cls = if (clsRaw > RoadClass.FOOT) RoadClass.SERVICE else clsRaw
            roads.add(Road(nameOff, cls, lanes, rFlags, firstPt.toInt(), ptCount.toInt()))
        }

        if (buf.remaining() < nRoadPts * 8) return fail("road points truncated")
        roadPtsX = FloatArray(nRoadPts)
        roadPtsZ = FloatArray(nRoadPts)
        for (i in 0 until nRoadPts) {
            roadPtsX[i] = buf.float
            roadPtsZ[i] = buf.float
        }

        if (buf.remaining() < nBuildings * 20) return fail("building table truncated")
        buildings = ArrayList(nBuildings)
        for (i in 0 until nBuildings) {
            val nameOff = buf.int
            val kind = buf.get().toInt() and 0xFF
            var tile = buf.get().toInt() and 0xFF
            val levels = buf.short.toInt() and 0xFFFF
            var height = buf.float
            val firstPt = buf.int.toLong() and 0xFFFFFFFFL
            val ptCount = buf.int.toLong() and 0xFFFFFFFFL
            if (!saneShape(firstPt, ptCount, nBuildPts, 3)) return fail("building shape out of range")
            if (tile > 7) tile = 0
            if (!(height >= 2f && height <= 400f)) height = 10f
            buildings.add(Building(nameOff, kind, tile, levels, height, firstPt.toInt(), ptCount.toInt()))
        }

        if (buf.remaining() < nBuildPts * 8) return fail("building points truncated")
        buildPtsX = FloatArray(nBuildPts)
        buildPtsZ = FloatArray(nBuildPts)
        val limit = 60_000f
        for (i in 0 until nBuildPts) {
            val px = buf.float
            val pz = buf.float
            if (!(px > -limit && px < limit && pz > -limit && pz < limit)) {
                return fail("building coordinate out of range")
            }
            buildPtsX[i] = px
            buildPtsZ[i] = pz
        }

        if (buf.remaining() < nWaters * 8) return fail("water table truncated")
        waters = ArrayList(nWaters)
        for (i in 0 until nWaters) {
            val firstPt = buf.int.toLong() and 0xFFFFFFFFL
            val ptCount = buf.int.toLong() and 0xFFFFFFFFL
            if (!saneShape(firstPt, ptCount, nWaterPts, 3)) return fail("water shape out of range")
            waters.add(WaterPoly(firstPt.toInt(), ptCount.toInt()))
        }

        if (buf.remaining() < nWaterPts * 8) return fail("water points truncated")
        waterPtsX = FloatArray(nWaterPts)
        waterPtsZ = FloatArray(nWaterPts)
        for (i in 0 until nWaterPts) {
            waterPtsX[i] = buf.float
            waterPtsZ[i] = buf.float
        }

        grid.build(buildings, buildPtsX, buildPtsZ, 50f)
        buildBridgeTable()
        buildRoadGrid()
        return true
    }

    private fun buildBridgeTable() {
        bridgeSegs.clear()
        for (rd in roads) {
            if ((rd.flags and 1) == 0 || rd.ptCount < 2) continue
            var totalLen = 0f
            for (k in 0 until rd.ptCount - 1) {
                val i0 = rd.firstPt + k
                val i1 = i0 + 1
                totalLen += hypot(roadPtsX[i1] - roadPtsX[i0], roadPtsZ[i1] - roadPtsZ[i0])
            }
            if (totalLen < 0.5f) continue

            val elevated = totalLen >= 20f
            val ramp = if (elevated) min(totalLen * 0.30f, 18f) else 1f
            val halfW = max(2.2f, rd.lanes * 1.85f)

            val yStart = terrainY(roadPtsX[rd.firstPt], roadPtsZ[rd.firstPt])
            val yEnd = terrainY(roadPtsX[rd.firstPt + rd.ptCount - 1], roadPtsZ[rd.firstPt + rd.ptCount - 1])
            val deckPeak = max(yStart, yEnd) + (if (totalLen >= 35f) 4.60f else 3.20f)

            fun heightAtS(s: Float): Float {
                val base = lerpf(yStart, yEnd, clampf(s / max(0.5f, totalLen), 0f, 1f))
                if (!elevated) return base + 0.06f
                var t = 1f
                if (s < ramp) t = s / ramp
                else if (totalLen - s < ramp) t = (totalLen - s) / ramp
                t = clampf(t, 0f, 1f)
                t = t * t * (3f - 2f * t)
                return lerpf(base + 0.06f, deckPeak, t)
            }

            var acc = 0f
            for (k in 0 until rd.ptCount - 1) {
                val i0 = rd.firstPt + k
                val i1 = i0 + 1
                val ax = roadPtsX[i0]
                val az = roadPtsZ[i0]
                val bx = roadPtsX[i1]
                val bz = roadPtsZ[i1]
                val segLen = hypot(bx - ax, bz - az)
                if (segLen < 0.3f) {
                    acc += segLen
                    continue
                }
                val steps = if (elevated) max(1, ceil(segLen / 12f).toInt()) else 1
                for (st in 0 until steps) {
                    val u0 = st.toFloat() / steps
                    val u1 = (st + 1).toFloat() / steps
                    bridgeSegs.add(
                        BridgeSeg(
                            ax = lerpf(ax, bx, u0),
                            az = lerpf(az, bz, u0),
                            bx = lerpf(ax, bx, u1),
                            bz = lerpf(az, bz, u1),
                            halfW = halfW,
                            ya = heightAtS(acc + segLen * u0),
                            yb = heightAtS(acc + segLen * u1),
                            elevated = elevated
                        )
                    )
                }
                acc += segLen
            }
        }
    }

    private fun buildRoadGrid() {
        val kCell = 40f
        val kGridW = 220
        val kHalf = kGridW / 2
        val totalCells = kGridW * kGridW
        val counts = IntArray(totalCells + 1)

        var segCount = 0
        for (rd in roads) {
            if (rd.ptCount < 2) continue
            for (k in 0 until rd.ptCount - 1) {
                val i0 = rd.firstPt + k
                val i1 = i0 + 1
                if (hypot(roadPtsX[i1] - roadPtsX[i0], roadPtsZ[i1] - roadPtsZ[i0]) >= 0.3f) {
                    segCount++
                }
            }
        }

        roadSegAx = FloatArray(segCount)
        roadSegAz = FloatArray(segCount)
        roadSegBx = FloatArray(segCount)
        roadSegBz = FloatArray(segCount)
        roadSegHalf = FloatArray(segCount)
        roadSegRoad = IntArray(segCount)

        var si = 0
        var totalRefs = 0
        for (ri in roads.indices) {
            val rd = roads[ri]
            if (rd.ptCount < 2) continue
            val hw = roadWidth(rd.cls) * 0.5f
            for (k in 0 until rd.ptCount - 1) {
                val i0 = rd.firstPt + k
                val i1 = i0 + 1
                val ax = roadPtsX[i0]
                val az = roadPtsZ[i0]
                val bx = roadPtsX[i1]
                val bz = roadPtsZ[i1]
                if (hypot(bx - ax, bz - az) < 0.3f) continue
                roadSegAx[si] = ax
                roadSegAz[si] = az
                roadSegBx[si] = bx
                roadSegBz[si] = bz
                roadSegHalf[si] = hw
                roadSegRoad[si] = ri

                val gx0 = max(0, min(kGridW - 1, floor((min(ax, bx) - hw - 3f) / kCell).toInt() + kHalf))
                val gx1 = max(0, min(kGridW - 1, floor((max(ax, bx) + hw + 3f) / kCell).toInt() + kHalf))
                val gz0 = max(0, min(kGridW - 1, floor((min(az, bz) - hw - 3f) / kCell).toInt() + kHalf))
                val gz1 = max(0, min(kGridW - 1, floor((max(az, bz) + hw + 3f) / kCell).toInt() + kHalf))
                for (gz in gz0..gz1) {
                    for (gx in gx0..gx1) {
                        counts[gz * kGridW + gx + 1]++
                        totalRefs++
                    }
                }
                si++
            }
        }

        for (c in 0 until totalCells) counts[c + 1] += counts[c]
        roadGridOffsets = counts
        roadGridData = IntArray(totalRefs)
        val cursor = counts.copyOf(totalCells)

        for (idx in 0 until segCount) {
            val ax = roadSegAx[idx]
            val az = roadSegAz[idx]
            val bx = roadSegBx[idx]
            val bz = roadSegBz[idx]
            val hw = roadSegHalf[idx]
            val gx0 = max(0, min(kGridW - 1, floor((min(ax, bx) - hw - 3f) / kCell).toInt() + kHalf))
            val gx1 = max(0, min(kGridW - 1, floor((max(ax, bx) + hw + 3f) / kCell).toInt() + kHalf))
            val gz0 = max(0, min(kGridW - 1, floor((min(az, bz) - hw - 3f) / kCell).toInt() + kHalf))
            val gz1 = max(0, min(kGridW - 1, floor((max(az, bz) + hw + 3f) / kCell).toInt() + kHalf))
            for (gz in gz0..gz1) {
                for (gx in gx0..gx1) {
                    roadGridData[cursor[gz * kGridW + gx]++] = idx
                }
            }
        }
    }

    fun nearestRoadName(x: Float, z: Float, maxDist: Float = 45f): String {
        if (roadGridOffsets.isEmpty()) return ""
        val kCell = 40f
        val kGridW = 220
        val kHalf = kGridW / 2
        val gxCenter = floor(x / kCell).toInt() + kHalf
        val gzCenter = floor(z / kCell).toInt() + kHalf
        var bestD2 = maxDist * maxDist
        var bestName = ""
        for (dzCell in -1..1) {
            val gz = gzCenter + dzCell
            if (gz < 0 || gz >= kGridW) continue
            for (dxCell in -1..1) {
                val gx = gxCenter + dxCell
                if (gx < 0 || gx >= kGridW) continue
                val cell = gz * kGridW + gx
                val start = roadGridOffsets[cell]
                val end = roadGridOffsets[cell + 1]
                for (k in start until end) {
                    val si = roadGridData[k]
                    val rd = roads[roadSegRoad[si]]
                    if (rd.nameOff < 0) continue
                    val ax = roadSegAx[si]
                    val az = roadSegAz[si]
                    val vx = roadSegBx[si] - ax
                    val vz = roadSegBz[si] - az
                    val l2 = vx * vx + vz * vz
                    if (l2 < 0.01f) continue
                    var t = ((x - ax) * vx + (z - az) * vz) / l2
                    if (t < 0f) t = 0f else if (t > 1f) t = 1f
                    val dx = x - (ax + vx * t)
                    val dz = z - (az + vz * t)
                    val d2 = dx * dx + dz * dz
                    if (d2 < bestD2) {
                        val candidate = name(rd.nameOff)
                        if (candidate.isNotBlank()) {
                            bestD2 = d2
                            bestName = candidate
                        }
                    }
                }
            }
        }
        return bestName
    }

    fun nearestRoadPoint(x: Float, z: Float, maxDist: Float, out3: FloatArray, drivableOnly: Boolean = true): Boolean {
        var best = maxDist * maxDist
        var found = false
        for (rd in roads) {
            if (drivableOnly && !drivable(rd.cls)) continue
            for (k in 0 until rd.ptCount - 1) {
                val i0 = rd.firstPt + k
                val i1 = i0 + 1
                val ax = roadPtsX[i0]
                val az = roadPtsZ[i0]
                val ex = roadPtsX[i1] - ax
                val ez = roadPtsZ[i1] - az
                val len2 = ex * ex + ez * ez
                var t = 0f
                if (len2 > 1e-6f) t = clampf(((x - ax) * ex + (z - az) * ez) / len2, 0f, 1f)
                val px = ax + ex * t
                val pz = az + ez * t
                val d2 = (px - x) * (px - x) + (pz - z) * (pz - z)
                if (d2 < best) {
                    best = d2
                    found = true
                    out3[0] = px
                    out3[1] = pz
                    out3[2] = kotlin.math.atan2(ex, ez)
                }
            }
        }
        return found
    }

    fun onBridge(x: Float, z: Float): Boolean {
        for (i in bridgeSegs.indices) {
            val seg = bridgeSegs[i]
            val ex = seg.bx - seg.ax
            val ez = seg.bz - seg.az
            val len2 = ex * ex + ez * ez
            if (len2 < 1e-4f) continue
            val t = clampf(((x - seg.ax) * ex + (z - seg.az) * ez) / len2, 0f, 1f)
            val px = seg.ax + ex * t
            val pz = seg.az + ez * t
            val r = seg.halfW + 0.8f
            if ((x - px) * (x - px) + (z - pz) * (z - pz) <= r * r) return true
        }
        return false
    }

    private var watPhnomX = -556.22f
    private var watPhnomZ = -2192.99f

    private val terrainGridN = 128
    private var terrainLandWeight = FloatArray(0)

    private fun buildTerrainMask() {
        val n = terrainGridN
        var w = FloatArray(n * n)
        val span = 9000f
        val cell = span / (n - 1)
        for (gz in 0 until n) {
            val z = -4500f + gz * cell
            for (gx in 0 until n) {
                val x = -4500f + gx * cell
                var water = false
                for (wi in waters.indices) {
                    val wp = waters[wi]
                    if (pointInPolygon(waterPtsX, waterPtsZ, wp.firstPt, wp.ptCount, x, z)) {
                        water = true
                        break
                    }
                }
                val dwp2 = (x - watPhnomX) * (x - watPhnomX) + (z - watPhnomZ) * (z - watPhnomZ)
                val nearWat = dwp2 < 85f * 85f
                w[gz * n + gx] = if (water || nearWat) 0f else 1f
            }
        }
        // 3 passes of 3x3 box blur so terrain slopes smoothly down to 0m at rivers, lakes, and Wat Phnom
        var tmp = FloatArray(n * n)
        for (pass in 0 until 3) {
            for (gz in 0 until n) {
                for (gx in 0 until n) {
                    var sum = 0f
                    var cnt = 0
                    for (dz in -1..1) {
                        val nz = gz + dz
                        if (nz !in 0 until n) continue
                        for (dx in -1..1) {
                            val nx = gx + dx
                            if (nx !in 0 until n) continue
                            sum += w[nz * n + nx]
                            cnt++
                        }
                    }
                    // Keep water cells strictly 0 on first pass so riverbanks stay flat
                    val cVal = sum / cnt
                    tmp[gz * n + gx] = if (pass == 0 && w[gz * n + gx] == 0f) 0f else min(w[gz * n + gx], cVal)
                }
            }
            val sw = w; w = tmp; tmp = sw
        }
        terrainLandWeight = w
    }

    fun landWeightAt(x: Float, z: Float): Float {
        if (terrainLandWeight.isEmpty()) return 1f
        val n = terrainGridN
        val fx = clampf((x + 4500f) / 9000f * (n - 1), 0f, (n - 1.001f))
        val fz = clampf((z + 4500f) / 9000f * (n - 1), 0f, (n - 1.001f))
        val ix = fx.toInt()
        val iz = fz.toInt()
        val tx = fx - ix
        val tz = fz - iz
        val row0 = iz * n + ix
        val row1 = row0 + n
        val w0 = lerpf(terrainLandWeight[row0], terrainLandWeight[row0 + 1], tx)
        val w1 = lerpf(terrainLandWeight[row1], terrainLandWeight[row1 + 1], tx)
        return lerpf(w0, w1, tz)
    }

    fun coastSignedDist(x: Float, z: Float): Float {
        val cx = (minX + maxX) * 0.5f
        val cz = (minZ + maxZ) * 0.5f
        val rx = max(600f, (maxX - minX) * 0.5f + 70f)
        val rz = max(600f, (maxZ - minZ) * 0.5f + 70f)
        val corner = 240f
        val qx = kotlin.math.abs(x - cx) - (rx - corner)
        val qz = kotlin.math.abs(z - cz) - (rz - corner)
        val outD = hypot(max(qx, 0f), max(qz, 0f))
        val inD = min(max(qx, qz), 0f)
        val dBox = outD + inD - corner
        val theta = kotlin.math.atan2(z - cz, x - cx)
        val wave = kotlin.math.sin(theta * 3f + 0.5f) * 85f +
            kotlin.math.cos(theta * 7f - 1.1f) * 45f +
            kotlin.math.sin(theta * 13f + 2.3f) * 22f +
            kotlin.math.sin(x * 0.0038f) * kotlin.math.cos(z * 0.0038f) * 28f
        return dBox + wave
    }

    fun terrainY(x: Float, z: Float): Float {
        val sd = coastSignedDist(x, z)
        if (sd > -55f) {
            // Sloping GTA-style sandy beach (-55..+35m) into seafloor (-2.2m)
            val bt = clampf((sd + 55f) / 90f, 0f, 1f)
            val smoothBt = bt * bt * (3f - 2f * bt)
            return -2.2f * smoothBt
        }
        if (terrainLandWeight.isEmpty()) return 0f
        val landW = landWeightAt(x, z)
        if (landW <= 0.002f) return 0f

        // Keep downtown Phnom Penh (r <= 960m) 100% flat so urban buildings and monuments sit flush;
        // smoothly rise into GTA-style rolling hills on outer/countryside roads (r > 960m).
        val distFromCenter = hypot(x, z)
        if (distFromCenter <= 960f) return 0f
        val ct = clampf((distFromCenter - 960f) / 420f, 0f, 1f)
        val cityMask = ct * ct * (3f - 2f * ct)
        val h1 = kotlin.math.sin(x * 0.0042f + 0.6f) * kotlin.math.cos(z * 0.0038f - 0.4f)
        val h2 = kotlin.math.sin((x + z) * 0.0075f + 1.4f) * 0.48f
        val h3 = kotlin.math.cos((x - z) * 0.0115f) * 0.22f
        val rawHill = max(0f, (h1 + h2 + h3 + 0.55f) * 7.8f)
        return rawHill * cityMask * landW
    }

    fun watPhnomSurfaceY(x: Float, z: Float): Float {
        val baseT = terrainY(x, z)
        val dx = x - watPhnomX
        val dz = z - watPhnomZ
        val d2 = dx * dx + dz * dz
        if (d2 >= 38.5f * 38.5f) return baseT + 0.06f
        // East grand staircase ramp (dx from 37.5m base up to 15.5m summit)
        if (dx >= 14.5f && dx <= 37.5f && kotlin.math.abs(dz) <= 4.2f) {
            val t = clampf((37.5f - dx) / (37.5f - 15.5f), 0f, 1f)
            return max(baseT + 0.06f, 0.06f + (11.5f - 0.06f) * t)
        }
        val r = sqrt(d2)
        if (r <= 16.2f) return max(baseT + 0.06f, 11.5f)
        if (r >= 34.0f) return baseT + 0.06f
        val t = clampf((34.0f - r) / (34.0f - 16.2f), 0f, 1f)
        return max(baseT + 0.06f, 0.06f + (11.5f - 0.06f) * t)
    }

    fun surfaceRoughnessAt(x: Float, z: Float): Float {
        if (roadGridOffsets.isEmpty()) return 0.085f
        val kCell = 40f
        val kGridW = 220
        val kHalf = kGridW / 2
        val gx = max(0, min(kGridW - 1, floor(x / kCell).toInt() + kHalf))
        val gz = max(0, min(kGridW - 1, floor(z / kCell).toInt() + kHalf))
        val cell = gz * kGridW + gx
        val start = roadGridOffsets[cell]
        val end = roadGridOffsets[cell + 1]
        for (k in start until end) {
            val si = roadGridData[k]
            val ax = roadSegAx[si]
            val az = roadSegAz[si]
            val vx = roadSegBx[si] - ax
            val vz = roadSegBz[si] - az
            val l2 = vx * vx + vz * vz
            if (l2 < 0.01f) continue
            var t = ((x - ax) * vx + (z - az) * vz) / l2
            if (t < 0f) t = 0f
            if (t > 1f) t = 1f
            val dx = x - (ax + vx * t)
            val dz = z - (az + vz * t)
            val r = roadSegHalf[si]
            if (dx * dx + dz * dz <= r * r) {
                val cls = roads[roadSegRoad[si]].cls
                return when (cls) {
                    RoadClass.TRUNK, RoadClass.PRIMARY -> 0.012f
                    RoadClass.SECONDARY, RoadClass.TERTIARY -> 0.022f
                    RoadClass.RESIDENTIAL -> 0.038f
                    else -> 0.055f
                }
            }
        }
        return 0.085f // off-road dirt/grass
    }

    fun groundBumpY(x: Float, z: Float): Float {
        val amp = surfaceRoughnessAt(x, z)
        val w1 = kotlin.math.sin(x * 0.42f + z * 0.31f)
        val w2 = kotlin.math.cos(x * 0.95f - z * 0.87f) * 0.55f
        val w3 = kotlin.math.sin(x * 2.15f + z * 1.95f) * 0.25f
        return (w1 + w2 + w3) * amp
    }

    fun roadSurfaceY(x: Float, z: Float): Float {
        var bestY = watPhnomSurfaceY(x, z)
        var bestD2 = 1e30f
        for (i in bridgeSegs.indices) {
            val seg = bridgeSegs[i]
            if (!seg.elevated) continue
            val ex = seg.bx - seg.ax
            val ez = seg.bz - seg.az
            val len2 = ex * ex + ez * ez
            if (len2 < 1e-4f) continue
            val t = clampf(((x - seg.ax) * ex + (z - seg.az) * ez) / len2, 0f, 1f)
            val px = seg.ax + ex * t
            val pz = seg.az + ez * t
            val d2 = (x - px) * (x - px) + (z - pz) * (z - pz)
            val r = seg.halfW + 0.8f
            if (d2 <= r * r && d2 < bestD2) {
                bestD2 = d2
                bestY = lerpf(seg.ya, seg.yb, t)
            }
        }
        return bestY
    }

    fun inWater(x: Float, z: Float): Boolean {
        if (onBridge(x, z)) return false
        for (i in waters.indices) {
            val w = waters[i]
            if (pointInPolygon(waterPtsX, waterPtsZ, w.firstPt, w.ptCount, x, z)) return true
        }
        return false
    }

    fun isOnRoad(x: Float, z: Float, pad: Float = 0f): Boolean {
        if (roadGridOffsets.isEmpty()) return false
        val kCell = 40f
        val kGridW = 220
        val kHalf = kGridW / 2
        val gx = max(0, min(kGridW - 1, floor(x / kCell).toInt() + kHalf))
        val gz = max(0, min(kGridW - 1, floor(z / kCell).toInt() + kHalf))
        val cell = gz * kGridW + gx
        val start = roadGridOffsets[cell]
        val end = roadGridOffsets[cell + 1]
        for (k in start until end) {
            val si = roadGridData[k]
            val ax = roadSegAx[si]
            val az = roadSegAz[si]
            val vx = roadSegBx[si] - ax
            val vz = roadSegBz[si] - az
            val l2 = vx * vx + vz * vz
            if (l2 < 0.01f) continue
            var t = ((x - ax) * vx + (z - az) * vz) / l2
            if (t < 0f) t = 0f
            if (t > 1f) t = 1f
            val dx = x - (ax + vx * t)
            val dz = z - (az + vz * t)
            val r = roadSegHalf[si] + pad
            if (dx * dx + dz * dz < r * r) return true
        }
        return false
    }

    private var baseBuildingCount: Int = -1
    private val liveReplacedBuildings = HashSet<Int>()

    fun loadOsmRoofs(jsonBytes: ByteArray?) {
        if (jsonBytes == null || jsonBytes.isEmpty()) return
        try {
            val arr = org.json.JSONArray(String(jsonBytes, Charsets.UTF_8))
            for (i in 0 until arr.length()) {
                val rec = arr.optJSONArray(i) ?: continue
                val bIdx = rec.optInt(0, -1)
                if (bIdx !in buildings.indices) continue
                val b = buildings[bIdx]
                b.roofShape = rec.optString(1, "")
                b.roofHeight = rec.optDouble(2, -1.0).toFloat()
                b.roofColorRgb = rec.optInt(3, -1)
                b.wallColorRgb = rec.optInt(4, -1)
                b.wallMat = rec.optString(5, "")
                b.roofMat = rec.optString(6, "")
            }
        } catch (_: Throwable) {
        }
    }

    fun mergeLiveBuildings(footprints: List<LiveBuildingFootprint>): Int {
        if (footprints.isEmpty()) return 0
        if (baseBuildingCount < 0) baseBuildingCount = buildings.size
        val xz = FloatArray(2)
        val extraPtsX = ArrayList<Float>(footprints.size * 6)
        val extraPtsZ = ArrayList<Float>(footprints.size * 6)
        val extraNames = java.io.ByteArrayOutputStream()
        val baseNameOff = if (names.isEmpty()) 0 else names.size
        val basePt = buildPtsX.size
        var added = 0
        var replaced = 0

        for (fp in footprints) {
            val ptCount = min(fp.latPts.size, fp.lonPts.size)
            if (ptCount < 3) continue
            val xs = FloatArray(ptCount)
            val zs = FloatArray(ptCount)
            var cx = 0f
            var cz = 0f
            for (k in 0 until ptCount) {
                worldFromLatLon(fp.latPts[k], fp.lonPts[k], xz)
                xs[k] = xz[0]
                zs[k] = xz[1]
                cx += xz[0]
                cz += xz[1]
            }
            cx /= ptCount
            cz /= ptCount
            if (cx < -15_000f || cx > 15_000f || cz < -15_000f || cz > 15_000f) continue

            var dup = false
            var replaceIdx = -1
            var bestReplaceDist = 9.0f
            grid.query(cx, cz, 9.0f) { bIdx ->
                if (!dup) {
                    val b = buildings[bIdx]
                    var bx = 0f
                    var bz = 0f
                    for (k in 0 until b.ptCount) {
                        bx += buildPtsX[b.firstPt + k]
                        bz += buildPtsZ[b.firstPt + k]
                    }
                    bx /= max(1, b.ptCount)
                    bz /= max(1, b.ptCount)
                    val d = hypot(bx - cx, bz - cz)
                    val isOldMapBld = bIdx < baseBuildingCount && !liveReplacedBuildings.contains(bIdx)
                    if (isOldMapBld) {
                        if (d < bestReplaceDist) {
                            bestReplaceDist = d
                            replaceIdx = bIdx
                        }
                    } else if (d < 4.5f) {
                        dup = true
                    }
                }
            }
            if (dup) continue

            // Also check newly queued live buildings in this batch
            for (idx in (buildings.size - added) until buildings.size) {
                val b = buildings[idx]
                val localFirst = b.firstPt - basePt
                var bx = 0f
                var bz = 0f
                for (k in 0 until b.ptCount) {
                    bx += extraPtsX[localFirst + k]
                    bz += extraPtsZ[localFirst + k]
                }
                bx /= max(1, b.ptCount)
                bz /= max(1, b.ptCount)
                if (hypot(bx - cx, bz - cz) < 4.5f) {
                    dup = true
                    break
                }
            }
            if (dup) continue

            val nameOff = if (fp.name.isNotBlank()) {
                val off = baseNameOff + extraNames.size()
                extraNames.write(fp.name.trim().toByteArray(Charsets.UTF_8))
                extraNames.write(0)
                off
            } else {
                -1
            }

            val firstPt = basePt + extraPtsX.size
            for (k in 0 until ptCount) {
                extraPtsX.add(xs[k])
                extraPtsZ.add(zs[k])
                if (xs[k] < minX) minX = xs[k]
                if (xs[k] > maxX) maxX = xs[k]
                if (zs[k] < minZ) minZ = zs[k]
                if (zs[k] > maxZ) maxZ = zs[k]
            }

            val tile = ((buildings.size * 3 + fp.kind) and 7)
            val h = clampf(fp.height, 3.2f, 380f)
            val lv = fp.levels.coerceIn(1, 100)
            val newBld = Building(
                nameOff = nameOff,
                kind = fp.kind,
                tile = tile,
                levels = lv,
                height = h,
                firstPt = firstPt,
                ptCount = ptCount,
                roofShape = fp.roofShape,
                roofHeight = fp.roofHeight,
                roofColorRgb = fp.roofColorRgb,
                wallColorRgb = fp.wallColorRgb
            )
            if (replaceIdx >= 0) {
                buildings[replaceIdx] = newBld
                liveReplacedBuildings.add(replaceIdx)
                replaced++
            } else {
                buildings.add(newBld)
                added++
            }
        }

        if (added == 0 && replaced == 0) return 0

        if (extraNames.size() > 0) {
            val appended = extraNames.toByteArray()
            val newNames = ByteArray(baseNameOff + appended.size)
            if (names.isNotEmpty()) System.arraycopy(names, 0, newNames, 0, names.size)
            System.arraycopy(appended, 0, newNames, baseNameOff, appended.size)
            names = newNames
        }

        val newPtsX = buildPtsX.copyOf(basePt + extraPtsX.size)
        val newPtsZ = buildPtsZ.copyOf(basePt + extraPtsZ.size)
        for (i in extraPtsX.indices) {
            newPtsX[basePt + i] = extraPtsX[i]
            newPtsZ[basePt + i] = extraPtsZ[i]
        }
        buildPtsX = newPtsX
        buildPtsZ = newPtsZ

        grid.build(buildings, buildPtsX, buildPtsZ, 50f)
        return added
    }
}

fun pointInPolygon(
    ptsX: FloatArray,
    ptsZ: FloatArray,
    first: Int,
    count: Int,
    x: Float,
    z: Float
): Boolean {
    var inside = false
    var j = count - 1
    for (i in 0 until count) {
        val xi = ptsX[first + i]
        val zi = ptsZ[first + i]
        val xj = ptsX[first + j]
        val zj = ptsZ[first + j]
        if (((zi > z) != (zj > z)) && (x < (xj - xi) * (z - zi) / (zj - zi) + xi)) {
            inside = !inside
        }
        j = i
    }
    return inside
}

fun pushCircleOutOfPolygon(
    map: MapData,
    b: Building,
    x: Float,
    z: Float,
    radius: Float,
    outDxDz: FloatArray
): Boolean {
    val n = b.ptCount
    if (n < 3) return false
    val pxArr = map.buildPtsX
    val pzArr = map.buildPtsZ

    var minX = 1e30f
    var maxX = -1e30f
    var minZ = 1e30f
    var maxZ = -1e30f
    for (i in 0 until n) {
        val qx = pxArr[b.firstPt + i]
        val qz = pzArr[b.firstPt + i]
        if (qx < minX) minX = qx
        if (qx > maxX) maxX = qx
        if (qz < minZ) minZ = qz
        if (qz > maxZ) maxZ = qz
    }
    if (x < minX - radius || x > maxX + radius || z < minZ - radius || z > maxZ + radius) {
        return false
    }

    val inside = pointInPolygon(pxArr, pzArr, b.firstPt, n, x, z)

    var bestD2 = 1e30f
    var bestX = x
    var bestZ = z
    var bestNx = 0f
    var bestNz = 0f
    for (i in 0 until n) {
        val ax = pxArr[b.firstPt + i]
        val az = pzArr[b.firstPt + i]
        val nextIdx = if (i + 1 < n) i + 1 else 0
        val cx = pxArr[b.firstPt + nextIdx]
        val cz = pzArr[b.firstPt + nextIdx]
        val ex = cx - ax
        val ez = cz - az
        val len2 = ex * ex + ez * ez
        var t = 0f
        if (len2 > 1e-6f) t = clampf(((x - ax) * ex + (z - az) * ez) / len2, 0f, 1f)
        val px = ax + ex * t
        val pz = az + ez * t
        val d2 = (px - x) * (px - x) + (pz - z) * (pz - z)
        if (d2 < bestD2) {
            bestD2 = d2
            bestX = px
            bestZ = pz
            val l = sqrt(len2)
            bestNx = if (l > 1e-6f) -ez / l else 0f
            bestNz = if (l > 1e-6f) ex / l else 0f
        }
    }
    if (bestD2 > radius * radius && !inside) return false

    if (inside) {
        val d = sqrt(bestD2)
        val ux: Float
        val uz: Float
        if (d > 1e-3f) {
            ux = (bestX - x) / d
            uz = (bestZ - z) / d
        } else {
            ux = bestNx
            uz = bestNz
        }
        outDxDz[0] = ux * (d + radius + 0.02f)
        outDxDz[1] = uz * (d + radius + 0.02f)
    } else {
        val d = sqrt(bestD2)
        val need = radius - d
        val denom = if (d > 1e-5f) d else 1f
        outDxDz[0] = ((x - bestX) / denom) * need
        outDxDz[1] = ((z - bestZ) / denom) * need
    }
    return true
}

class BuildingEntranceTmp {
    @JvmField var valid = false
    @JvmField var edgeIdx = -1
    @JvmField var cx = 0f
    @JvmField var cz = 0f
    @JvmField var doorX = 0f
    @JvmField var doorZ = 0f
    @JvmField var ex = 0f
    @JvmField var ez = 0f
    @JvmField var nx = 0f
    @JvmField var nz = 0f
    @JvmField var halfW = 1.15f
    @JvmField var edgeLen = 0f
    @JvmField var minSpan = 0f
}

fun computeBuildingEntrance(
    map: MapData,
    b: Building,
    out: BuildingEntranceTmp
) {
    out.valid = false
    out.edgeIdx = -1
    return
    val n = b.ptCount
    if (n < 3 || b.kind == BuildingKind.TEMPLE || b.height < 3.2f) return
    val pxArr = map.buildPtsX
    val pzArr = map.buildPtsZ

    var cx = 0f
    var cz = 0f
    var minX = 1e30f
    var maxX = -1e30f
    var minZ = 1e30f
    var maxZ = -1e30f
    var area2 = 0f
    for (i in 0 until n) {
        val xk = pxArr[b.firstPt + i]
        val zk = pzArr[b.firstPt + i]
        cx += xk
        cz += zk
        if (xk < minX) minX = xk
        if (xk > maxX) maxX = xk
        if (zk < minZ) minZ = zk
        if (zk > maxZ) maxZ = zk
        val j = if (i + 1 < n) i + 1 else 0
        area2 += xk * pzArr[b.firstPt + j] - pxArr[b.firstPt + j] * zk
    }
    cx /= n
    cz /= n
    val area = abs(area2) * 0.5f
    val minSpan = min(maxX - minX, maxZ - minZ)
    if (area < 42f || minSpan < 4.5f) return

    var bestIdx = -1
    var bestLen = 4.2f
    for (i in 0 until n) {
        val j = if (i + 1 < n) i + 1 else 0
        val ax = pxArr[b.firstPt + i]
        val az = pzArr[b.firstPt + i]
        val bx = pxArr[b.firstPt + j]
        val bz = pzArr[b.firstPt + j]
        val len = hypot(bx - ax, bz - az)
        if (len >= bestLen) {
            bestLen = len
            bestIdx = i
        }
    }
    if (bestIdx < 0) return

    val j = if (bestIdx + 1 < n) bestIdx + 1 else 0
    val ax = pxArr[b.firstPt + bestIdx]
    val az = pzArr[b.firstPt + bestIdx]
    val bx = pxArr[b.firstPt + j]
    val bz = pzArr[b.firstPt + j]
    val ex = (bx - ax) / bestLen
    val ez = (bz - az) / bestLen
    var nx = -ez
    var nz = ex
    val mx = (ax + bx) * 0.5f
    val mz = (az + bz) * 0.5f
    if (nx * (mx - cx) + nz * (mz - cz) < 0f) {
        nx = -nx
        nz = -nz
    }

    out.valid = true
    out.edgeIdx = bestIdx
    out.cx = cx
    out.cz = cz
    out.doorX = mx
    out.doorZ = mz
    out.ex = ex
    out.ez = ez
    out.nx = nx
    out.nz = nz
    out.halfW = min(1.15f, bestLen * 0.28f)
    out.edgeLen = bestLen
    out.minSpan = minSpan
}

fun pushCircleInsidePolygon(
    map: MapData,
    b: Building,
    x: Float,
    z: Float,
    insetMargin: Float,
    outDxDz: FloatArray
): Boolean {
    val n = b.ptCount
    if (n < 3) return false
    val pxArr = map.buildPtsX
    val pzArr = map.buildPtsZ

    var pushed = false
    var pushX = 0f
    var pushZ = 0f
    val curX = x
    val curZ = z
    for (i in 0 until n) {
        val ax = pxArr[b.firstPt + i]
        val az = pzArr[b.firstPt + i]
        val nextIdx = if (i + 1 < n) i + 1 else 0
        val cx = pxArr[b.firstPt + nextIdx]
        val cz = pzArr[b.firstPt + nextIdx]
        val ex = cx - ax
        val ez = cz - az
        val len2 = ex * ex + ez * ez
        if (len2 <= 1e-6f) continue
        val t = clampf(((curX - ax) * ex + (curZ - az) * ez) / len2, 0f, 1f)
        val qx = ax + ex * t
        val qz = az + ez * t
        val dx = curX - qx
        val dz = curZ - qz
        val d2 = dx * dx + dz * dz
        if (d2 < insetMargin * insetMargin) {
            val d = sqrt(d2)
            if (d > 1e-4f) {
                val need = insetMargin - d
                pushX += (dx / d) * need
                pushZ += (dz / d) * need
                pushed = true
            }
        }
    }
    if (pushed) {
        outDxDz[0] = pushX
        outDxDz[1] = pushZ
    }
    return pushed
}
