package com.phnompenh.drive.gl

import android.opengl.GLES30
import com.phnompenh.drive.engine.BuildingEntranceTmp
import com.phnompenh.drive.engine.BuildingKind
import com.phnompenh.drive.engine.computeBuildingEntrance
import com.phnompenh.drive.engine.Game
import com.phnompenh.drive.engine.HouseModelCatalog
import com.phnompenh.drive.engine.MapData
import com.phnompenh.drive.engine.RoadClass
import com.phnompenh.drive.engine.V3
import com.phnompenh.drive.engine.clampf
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

internal val SUN_DIR = V3(0.44f, 0.62f, 0.35f)

internal class FloatVec(initialCap: Int = 256) {
    var data: FloatArray = FloatArray(initialCap)
    var size: Int = 0

    fun clear() {
        size = 0
    }

    fun clearAndRelease() {
        size = 0
        data = FloatArray(0)
    }

    private fun ensure(extra: Int) {
        val req = size + extra
        if (req > data.size) {
            val grow = when {
                data.size >= 16_777_216 -> data.size + 4_194_304
                data.size >= 2_097_152 -> data.size + (data.size ushr 1)
                else -> data.size * 2
            }
            data = data.copyOf(max(req, max(256, grow)))
        }
    }

    fun push(v: Float) {
        ensure(1)
        data[size++] = v
    }

    fun push6(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) {
        ensure(6)
        val arr = data
        var k = size
        arr[k++] = a; arr[k++] = b; arr[k++] = c; arr[k++] = d; arr[k++] = e; arr[k++] = f
        size = k
    }

    fun push8(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float, g: Float, h: Float) {
        ensure(8)
        val arr = data
        var k = size
        arr[k++] = a; arr[k++] = b; arr[k++] = c; arr[k++] = d
        arr[k++] = e; arr[k++] = f; arr[k++] = g; arr[k++] = h
        size = k
    }

    fun tri8(
        x0: Float, y0: Float, z0: Float, u0: Float, v0: Float,
        x1: Float, y1: Float, z1: Float, u1: Float, v1: Float,
        x2: Float, y2: Float, z2: Float, u2: Float, v2: Float,
        r: Float, g: Float, b: Float
    ) {
        ensure(24)
        val arr = data
        var k = size
        arr[k++] = x0; arr[k++] = y0; arr[k++] = z0; arr[k++] = u0; arr[k++] = v0; arr[k++] = r; arr[k++] = g; arr[k++] = b
        arr[k++] = x1; arr[k++] = y1; arr[k++] = z1; arr[k++] = u1; arr[k++] = v1; arr[k++] = r; arr[k++] = g; arr[k++] = b
        arr[k++] = x2; arr[k++] = y2; arr[k++] = z2; arr[k++] = u2; arr[k++] = v2; arr[k++] = r; arr[k++] = g; arr[k++] = b
        size = k
    }

    val vertCount8: Int get() = size / 8
    val vertCount6: Int get() = size / 6
}

internal class IntVec(initialCap: Int = 64) {
    var data: IntArray = IntArray(initialCap)
    var size: Int = 0

    fun clear() {
        size = 0
    }

    fun push(v: Int) {
        if (size >= data.size) {
            data = data.copyOf(max(size + 1, data.size * 2))
        }
        data[size++] = v
    }

    fun removeAt(idx: Int) {
        val tail = size - idx - 1
        if (tail > 0) System.arraycopy(data, idx + 1, data, idx, tail)
        size--
    }
}

internal class ChunkGpu(
    var vbo: Int = 0,
    var vertices: Int = 0,
    var buildings: Int = 0,
    var x: Float = 0f,
    var z: Float = 0f,
    var lastSeen: Long = 0L
)

internal class StaticWorldBuffers(
    val roadVbo: Int,
    val roadVerts: Int,
    val waterVbo: Int,
    val waterVerts: Int,
    val minimapVbo: Int,
    val minimapVerts: Int
)

internal class DirectUploadScratch {
    companion object {
        private const val STREAM_CHUNK_BYTES = 2 * 1024 * 1024 // 2 MB native scratch cap for streaming huge VBOs/IBOs
        private const val STREAM_CHUNK_ELEMS = STREAM_CHUNK_BYTES / 4
    }

    private var byteBuf: ByteBuffer = ByteBuffer.allocateDirect(256 * 1024).order(ByteOrder.nativeOrder())

    fun asFloatBuffer(src: FloatArray, floatCount: Int, offsetFloats: Int = 0): ByteBuffer {
        val needed = floatCount * 4
        if (byteBuf.capacity() < needed) {
            byteBuf = ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder())
        }
        byteBuf.clear()
        val fb = byteBuf.asFloatBuffer()
        fb.put(src, offsetFloats, floatCount)
        byteBuf.position(0)
        byteBuf.limit(needed)
        return byteBuf
    }

    fun asIntBuffer(src: IntArray, intCount: Int, offsetInts: Int = 0): ByteBuffer {
        val needed = intCount * 4
        if (byteBuf.capacity() < needed) {
            byteBuf = ByteBuffer.allocateDirect(needed).order(ByteOrder.nativeOrder())
        }
        byteBuf.clear()
        val ib = byteBuf.asIntBuffer()
        ib.put(src, offsetInts, intCount)
        byteBuf.position(0)
        byteBuf.limit(needed)
        return byteBuf
    }

    fun uploadExistingVbo(vbo: Int, src: FloatArray, floatCount: Int, usage: Int = GLES30.GL_STATIC_DRAW) {
        if (vbo == 0) return
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        if (floatCount <= 0) {
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 0, null, usage)
            return
        }
        if (floatCount <= STREAM_CHUNK_ELEMS) {
            val buf = asFloatBuffer(src, floatCount, 0)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, floatCount * 4, buf, usage)
            return
        }
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, floatCount * 4, null, usage)
        var off = 0
        while (off < floatCount) {
            val chunk = min(STREAM_CHUNK_ELEMS, floatCount - off)
            val buf = asFloatBuffer(src, chunk, off)
            GLES30.glBufferSubData(GLES30.GL_ARRAY_BUFFER, off * 4, chunk * 4, buf)
            off += chunk
        }
    }

    fun uploadExistingIbo(ibo: Int, src: IntArray, intCount: Int, usage: Int = GLES30.GL_STATIC_DRAW) {
        if (ibo == 0) return
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        if (intCount <= 0) {
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0, null, usage)
            return
        }
        if (intCount <= STREAM_CHUNK_ELEMS) {
            val buf = asIntBuffer(src, intCount, 0)
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, intCount * 4, buf, usage)
            return
        }
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, intCount * 4, null, usage)
        var off = 0
        while (off < intCount) {
            val chunk = min(STREAM_CHUNK_ELEMS, intCount - off)
            val buf = asIntBuffer(src, chunk, off)
            GLES30.glBufferSubData(GLES30.GL_ELEMENT_ARRAY_BUFFER, off * 4, chunk * 4, buf)
            off += chunk
        }
    }

    fun uploadNewVbo(src: FloatArray, floatCount: Int, usage: Int = GLES30.GL_STATIC_DRAW): Int {
        if (floatCount <= 0) return 0
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        val vbo = ids[0]
        if (vbo == 0) return 0
        uploadExistingVbo(vbo, src, floatCount, usage)
        return vbo
    }
}

internal object WorldGeometryBuilder {
    private fun blockTint(id: Int): Float {
        val h = id.toLong() * 2654435761L
        return 0.86f + ((h ushr 9) and 0xFFL).toFloat() / 255f * 0.22f
    }

    private fun roadTint(cls: Int): V3 = when (cls) {
        RoadClass.TRUNK -> V3(0.15f, 0.15f, 0.16f)
        RoadClass.PRIMARY -> V3(0.16f, 0.16f, 0.17f)
        RoadClass.SECONDARY -> V3(0.17f, 0.17f, 0.18f)
        RoadClass.TERTIARY -> V3(0.19f, 0.19f, 0.20f)
        RoadClass.RESIDENTIAL -> V3(0.22f, 0.21f, 0.20f)
        RoadClass.SERVICE -> V3(0.26f, 0.24f, 0.22f)
        else -> V3(0.41f, 0.39f, 0.36f)
    }

    private fun triangulate(px: FloatVec, pz: FloatVec, idxScratch: IntVec, out: IntVec) {
        val n = px.size
        out.clear()
        if (n < 3) return
        val pxArr = px.data
        val pzArr = pz.data
        idxScratch.clear()
        for (i in 0 until n) idxScratch.push(i)

        var area = 0f
        for (i in 0 until n) {
            val j = (i + 1) % n
            area += pxArr[i] * pzArr[j] - pxArr[j] * pzArr[i]
        }
        val ccw = area > 0f

        var guard = 0
        val maxGuard = n * n
        while (idxScratch.size > 3 && guard++ < maxGuard) {
            var clipped = false
            val sz = idxScratch.size
            val arr = idxScratch.data
            for (k in 0 until sz) {
                val i0 = arr[(k + sz - 1) % sz]
                val i1 = arr[k]
                val i2 = arr[(k + 1) % sz]
                val ax = pxArr[i0]; val az = pzArr[i0]
                val bx = pxArr[i1]; val bz = pzArr[i1]
                val cx = pxArr[i2]; val cz = pzArr[i2]
                val cross = (bx - ax) * (cz - az) - (bz - az) * (cx - ax)
                val convex = if (ccw) cross > 0f else cross < 0f
                if (!convex || abs(cross) < 1e-6f) continue
                var contains = false
                for (m in 0 until sz) {
                    val p = arr[m]
                    if (p == i0 || p == i1 || p == i2) continue
                    val ppx = pxArr[p]; val ppz = pzArr[p]
                    val d1 = (bx - ax) * (ppz - az) - (bz - az) * (ppx - ax)
                    val d2 = (cx - bx) * (ppz - bz) - (cz - bz) * (ppx - bx)
                    val d3 = (ax - cx) * (ppz - cz) - (az - cz) * (ppx - cx)
                    val neg = d1 < 0f || d2 < 0f || d3 < 0f
                    val pos = d1 > 0f || d2 > 0f || d3 > 0f
                    if (!(neg && pos)) {
                        contains = true
                        break
                    }
                }
                if (contains) continue
                out.push(i0)
                out.push(i1)
                out.push(i2)
                idxScratch.removeAt(k)
                clipped = true
                break
            }
            if (!clipped) break
        }
        if (idxScratch.size == 3) {
            out.push(idxScratch.data[0])
            out.push(idxScratch.data[1])
            out.push(idxScratch.data[2])
        } else if (idxScratch.size > 3) {
            val anchor = idxScratch.data[0]
            for (k in 1 until idxScratch.size - 1) {
                out.push(anchor)
                out.push(idxScratch.data[k])
                out.push(idxScratch.data[k + 1])
            }
        }
    }

    internal fun buildRoadVertices(game: Game): FloatVec {
        val map = game.map
        val ptCount = map.roadPtsX.size
        val segAx = FloatArray(ptCount)
        val segAz = FloatArray(ptCount)
        val segBx = FloatArray(ptCount)
        val segBz = FloatArray(ptCount)
        val segHalf = FloatArray(ptCount)
        val segCls = IntArray(ptCount)
        val segRoad = IntArray(ptCount)
        var segCount = 0

        val cellSize = 40f
        val gridW = 220
        val gridHalf = gridW / 2
        val gridCells = gridW * gridW
        val cellCounts = IntArray(gridCells + 1)

        // First pass: collect road segments and count grid entries
        for (ri in map.roads.indices) {
            val rd = map.roads[ri]
            val half = if (rd.cls < RoadClass.FOOT && rd.lanes in 1..8) {
                clampf(rd.lanes * 1.75f, 2.2f, 15.0f)
            } else {
                map.roadWidth(rd.cls) * 0.5f
            }
            for (k in 0 until rd.ptCount - 1) {
                val i0 = rd.firstPt + k
                val i1 = i0 + 1
                val ax = map.roadPtsX[i0]; val az = map.roadPtsZ[i0]
                val bx = map.roadPtsX[i1]; val bz = map.roadPtsZ[i1]
                if (hypot(bx - ax, bz - az) < 0.3f) continue
                val sIdx = segCount++
                segAx[sIdx] = ax; segAz[sIdx] = az
                segBx[sIdx] = bx; segBz[sIdx] = bz
                segHalf[sIdx] = half
                segCls[sIdx] = rd.cls
                segRoad[sIdx] = ri

                val pad = half + 4f
                val gx0 = clampf(floor((min(ax, bx) - pad) / cellSize) + gridHalf, 0f, (gridW - 1).toFloat()).toInt()
                val gx1 = clampf(floor((max(ax, bx) + pad) / cellSize) + gridHalf, 0f, (gridW - 1).toFloat()).toInt()
                val gz0 = clampf(floor((min(az, bz) - pad) / cellSize) + gridHalf, 0f, (gridW - 1).toFloat()).toInt()
                val gz1 = clampf(floor((max(az, bz) + pad) / cellSize) + gridHalf, 0f, (gridW - 1).toFloat()).toInt()
                for (gz in gz0..gz1) {
                    for (gx in gx0..gx1) {
                        cellCounts[gz * gridW + gx + 1]++
                    }
                }
            }
        }
        for (c in 0 until gridCells) {
            cellCounts[c + 1] += cellCounts[c]
        }
        val gridItems = IntArray(cellCounts[gridCells])
        val cursor = cellCounts.copyOf(gridCells)
        for (sIdx in 0 until segCount) {
            val pad = segHalf[sIdx] + 4f
            val ax = segAx[sIdx]; val az = segAz[sIdx]
            val bx = segBx[sIdx]; val bz = segBz[sIdx]
            val gx0 = clampf(floor((min(ax, bx) - pad) / cellSize) + gridHalf, 0f, (gridW - 1).toFloat()).toInt()
            val gx1 = clampf(floor((max(ax, bx) + pad) / cellSize) + gridHalf, 0f, (gridW - 1).toFloat()).toInt()
            val gz0 = clampf(floor((min(az, bz) - pad) / cellSize) + gridHalf, 0f, (gridW - 1).toFloat()).toInt()
            val gz1 = clampf(floor((max(az, bz) + pad) / cellSize) + gridHalf, 0f, (gridW - 1).toFloat()).toInt()
            for (gz in gz0..gz1) {
                for (gx in gx0..gx1) {
                    gridItems[cursor[gz * gridW + gx]++] = sIdx
                }
            }
        }

        fun overlapsOtherRoad(x: Float, z: Float, selfRi: Int, maxCls: Int, pad: Float): Boolean {
            val gx = clampf(floor(x / cellSize) + gridHalf, 0f, (gridW - 1).toFloat()).toInt()
            val gz = clampf(floor(z / cellSize) + gridHalf, 0f, (gridW - 1).toFloat()).toInt()
            val cell = gz * gridW + gx
            for (k in cellCounts[cell] until cellCounts[cell + 1]) {
                val sIdx = gridItems[k]
                if (segRoad[sIdx] == selfRi || segCls[sIdx] > maxCls) continue
                val ax = segAx[sIdx]; val az = segAz[sIdx]
                val vx = segBx[sIdx] - ax; val vz = segBz[sIdx] - az
                val len2 = vx * vx + vz * vz
                if (len2 < 0.01f) continue
                var t = ((x - ax) * vx + (z - az) * vz) / len2
                if (t < 0f) t = 0f else if (t > 1f) t = 1f
                val cx = ax + vx * t; val cz = az + vz * t
                val r = segHalf[sIdx] + pad
                val dx = x - cx; val dz = z - cz
                if (dx * dx + dz * dz < r * r) return true
            }
            return false
        }

        val roads = FloatVec(max(65536, min(5_242_880, map.roads.size * 1024)))
        val sides = floatArrayOf(-1f, 1f)
        val centerOffs = floatArrayOf(-0.22f, 0.22f)

        for (ri in map.roads.indices) {
            val rd = map.roads[ri]
            if ((rd.flags and 1) != 0 && rd.ptCount >= 2) {
                var bridgeLen = 0f
                for (k in 0 until rd.ptCount - 1) {
                    val i0 = rd.firstPt + k
                    bridgeLen += hypot(map.roadPtsX[i0 + 1] - map.roadPtsX[i0], map.roadPtsZ[i0 + 1] - map.roadPtsZ[i0])
                }
                if (bridgeLen >= 20f) continue
            }
            val half = if (rd.cls < RoadClass.FOOT && rd.lanes in 1..8) {
                clampf(rd.lanes * 1.75f, 2.2f, 15.0f)
            } else {
                map.roadWidth(rd.cls) * 0.5f
            }
            val tint = roadTint(rd.cls)
            val y = (if (rd.cls >= RoadClass.FOOT) 0.056f else 0.044f + (RoadClass.FOOT - min(rd.cls, RoadClass.FOOT)) * 0.0080f) + (ri % 13) * 0.0004f

            if (rd.cls < RoadClass.FOOT) {
                val segs = if (rd.cls <= RoadClass.TERTIARY) 8 else 5
                for (k in 0 until rd.ptCount) {
                    var emitCap = (k == 0 || k == rd.ptCount - 1)
                    val ptIdx = rd.firstPt + k
                    val ptx = map.roadPtsX[ptIdx]; val ptz = map.roadPtsZ[ptIdx]
                    if (!emitCap) {
                        val dx0 = ptx - map.roadPtsX[ptIdx - 1]
                        val dz0 = ptz - map.roadPtsZ[ptIdx - 1]
                        val dx1 = map.roadPtsX[ptIdx + 1] - ptx
                        val dz1 = map.roadPtsZ[ptIdx + 1] - ptz
                        val l0 = hypot(dx0, dz0)
                        val l1 = hypot(dx1, dz1)
                        if (l0 > 0.3f && l1 > 0.3f) {
                            val dot = (dx0 * dx1 + dz0 * dz1) / (l0 * l1)
                            if (dot < 0.992f) emitCap = true
                        }
                    }
                    if (!emitCap) continue
                    val capCy = map.terrainY(ptx, ptz) + y
                    for (s in 0 until segs) {
                        val a0 = 6.2831853f * s / segs
                        val a1 = 6.2831853f * (s + 1) / segs
                        val cx0 = ptx + cos(a0) * half; val cz0 = ptz + sin(a0) * half
                        val cx1 = ptx + cos(a1) * half; val cz1 = ptz + sin(a1) * half
                        roads.tri8(
                            ptx, capCy, ptz, -1f, -1f,
                            cx0, map.terrainY(cx0, cz0) + y, cz0, -1f, -1f,
                            cx1, map.terrainY(cx1, cz1) + y, cz1, -1f, -1f,
                            tint.x, tint.y, tint.z
                        )
                    }
                }
            }

            val segUx = FloatArray(max(1, rd.ptCount - 1))
            val segUz = FloatArray(max(1, rd.ptCount - 1))
            for (k in 0 until rd.ptCount - 1) {
                val i0 = rd.firstPt + k
                val dx = map.roadPtsX[i0 + 1] - map.roadPtsX[i0]
                val dz = map.roadPtsZ[i0 + 1] - map.roadPtsZ[i0]
                val len = hypot(dx, dz)
                if (len >= 0.3f) {
                    segUx[k] = -dz / len
                    segUz[k] = dx / len
                }
            }
            val miterUx = FloatArray(rd.ptCount)
            val miterUz = FloatArray(rd.ptCount)
            for (k in 0 until rd.ptCount) {
                val hasPrev = k > 0 && (segUx[k - 1] != 0f || segUz[k - 1] != 0f)
                val hasNext = k < rd.ptCount - 1 && (segUx[k] != 0f || segUz[k] != 0f)
                when {
                    hasPrev && hasNext -> {
                        var mx = segUx[k - 1] + segUx[k]
                        var mz = segUz[k - 1] + segUz[k]
                        val ml = hypot(mx, mz)
                        if (ml > 0.05f) {
                            mx /= ml; mz /= ml
                            val dot = mx * segUx[k] + mz * segUz[k]
                            val scale = min(1.55f, 1f / max(0.62f, dot))
                            miterUx[k] = mx * scale
                            miterUz[k] = mz * scale
                        } else {
                            miterUx[k] = segUx[k]
                            miterUz[k] = segUz[k]
                        }
                    }
                    hasNext -> { miterUx[k] = segUx[k]; miterUz[k] = segUz[k] }
                    hasPrev -> { miterUx[k] = segUx[k - 1]; miterUz[k] = segUz[k - 1] }
                }
            }

            for (k in 0 until rd.ptCount - 1) {
                val i0 = rd.firstPt + k
                val i1 = i0 + 1
                val ax = map.roadPtsX[i0]; val az = map.roadPtsZ[i0]
                val bx = map.roadPtsX[i1]; val bz = map.roadPtsZ[i1]
                var dx = bx - ax; var dz = bz - az
                val len = hypot(dx, dz)
                if (len < 0.3f) continue
                dx /= len; dz /= len
                val nx = -dz * half; val nz = dx * half
                val ux = nx / half; val uz = nz / half
                val roadStep = 8.0f
                var rs = 0f
                while (rs < len) {
                    val rs0 = rs; val rs1 = min(len, rs + roadStep)
                    val axR = ax + dx * rs0; val azR = az + dz * rs0
                    val bxR = ax + dx * rs1; val bzR = az + dz * rs1
                    val yAL = map.terrainY(axR + nx, azR + nz) + y
                    val yAR = map.terrainY(axR - nx, azR - nz) + y
                    val yBL = map.terrainY(bxR + nx, bzR + nz) + y
                    val yBR = map.terrainY(bxR - nx, bzR - nz) + y
                    roads.tri8(axR + nx, yAL, azR + nz, -1f, -1f, axR - nx, yAR, azR - nz, -1f, -1f, bxR - nx, yBR, bzR - nz, -1f, -1f, tint.x, tint.y, tint.z)
                    roads.tri8(axR + nx, yAL, azR + nz, -1f, -1f, bxR - nx, yBR, bzR - nz, -1f, -1f, bxR + nx, yBL, bzR + nz, -1f, -1f, tint.x, tint.y, tint.z)
                    rs += roadStep
                }

                val segMx = 0.5f * (ax + bx)
                val segMz = 0.5f * (az + bz)
                val inCBD = abs(segMx) < 950f && abs(segMz) < 950f

                if (rd.cls <= RoadClass.TERTIARY || (rd.cls == RoadClass.RESIDENTIAL && inCBD)) {
                    val curbW = 0.22f
                    val swW = 1.60f
                    val swH = 0.14f
                    val mux0 = miterUx[k]; val muz0 = miterUz[k]
                    val mux1 = miterUx[k + 1]; val muz1 = miterUz[k + 1]
                    val chunkStep = when {
                        rd.cls <= RoadClass.PRIMARY -> if (inCBD) 4.0f else 8.0f
                        rd.cls <= RoadClass.TERTIARY -> if (inCBD) 4.5f else 10.0f
                        else -> 6.0f
                    }
                    for (side in sides) {
                        val ox0 = (half + 0.01f) * side
                        val oxCurb = (half + curbW) * side
                        val ox1 = (half + swW) * side
                        val chkOff = (half + swW * 0.5f) * side
                        var prevEmitted = false
                        var s = 0f
                        while (s < len) {
                            val s0 = s; val s1 = min(len, s + chunkStep)
                            val t0 = s0 / len; val t1 = s1 / len
                            val ax0 = ax + dx * s0; val az0 = az + dz * s0
                            val bx0 = ax + dx * s1; val bz0 = az + dz * s1
                            val u0x = mux0 + (mux1 - mux0) * t0; val u0z = muz0 + (muz1 - muz0) * t0
                            val u1x = mux0 + (mux1 - mux0) * t1; val u1z = muz0 + (muz1 - muz0) * t1
                            val umx = 0.5f * (u0x + u1x); val umz = 0.5f * (u0z + u1z)
                            val mx = 0.5f * (ax0 + bx0); val mz = 0.5f * (az0 + bz0)
                            val chkX = mx + umx * chkOff; val chkZ = mz + umz * chkOff
                            val chkAx = ax0 + u0x * chkOff; val chkAz = az0 + u0z * chkOff
                            val chkBx = bx0 + u1x * chkOff; val chkBz = bz0 + u1z * chkOff
                            val blocked = overlapsOtherRoad(chkX, chkZ, ri, RoadClass.RESIDENTIAL, -0.35f)
                            val p0x = ax0 + u0x * ox0; val p0z = az0 + u0z * ox0
                            val p1x = bx0 + u1x * ox0; val p1z = bz0 + u1z * ox0
                            val c0x = ax0 + u0x * oxCurb; val c0z = az0 + u0z * oxCurb
                            val c1x = bx0 + u1x * oxCurb; val c1z = bz0 + u1z * oxCurb
                            val q0x = ax0 + u0x * ox1; val q0z = az0 + u0z * ox1
                            val q1x = bx0 + u1x * ox1; val q1z = bz0 + u1z * ox1
                            val ty0 = map.terrainY(p0x, p0z)
                            val ty1 = map.terrainY(p1x, p1z)
                            val y0Base = ty0 + y; val y1Base = ty1 + y
                            val topY0 = y0Base + swH; val topY1 = y1Base + swH
                            val outBase0 = map.terrainY(q0x, q0z) - 0.14f
                            val outBase1 = map.terrainY(q1x, q1z) - 0.14f
                            if (blocked) {
                                if (prevEmitted) {
                                    roads.tri8(p0x, y0Base, p0z, -1f, -1f, q0x, outBase0, q0z, -1f, -1f, q0x, topY0, q0z, -1f, -1f, 0.44f, 0.43f, 0.41f)
                                    roads.tri8(p0x, y0Base, p0z, -1f, -1f, q0x, topY0, q0z, -1f, -1f, p0x, topY0, p0z, -1f, -1f, 0.44f, 0.43f, 0.41f)
                                    prevEmitted = false
                                }
                                s += chunkStep
                                continue
                            }
                            if (!prevEmitted && s0 > 0.01f) {
                                roads.tri8(p0x, y0Base, p0z, -1f, -1f, q0x, outBase0, q0z, -1f, -1f, q0x, topY0, q0z, -1f, -1f, 0.44f, 0.43f, 0.41f)
                                roads.tri8(p0x, y0Base, p0z, -1f, -1f, q0x, topY0, q0z, -1f, -1f, p0x, topY0, p0z, -1f, -1f, 0.44f, 0.43f, 0.41f)
                            }
                            // 1. Inner vertical granite curb face (road edge)
                            roads.tri8(p0x, y0Base, p0z, -1f, -1f, p1x, y1Base, p1z, -1f, -1f, p1x, topY1, p1z, -1f, -1f, 0.29f, 0.29f, 0.27f)
                            roads.tri8(p0x, y0Base, p0z, -1f, -1f, p1x, topY1, p1z, -1f, -1f, p0x, topY0, p0z, -1f, -1f, 0.29f, 0.29f, 0.27f)
                            // 2. Top of granite curb stone (22cm border)
                            roads.tri8(p0x, topY0, p0z, -1f, -1f, p1x, topY1, p1z, -1f, -1f, c1x, topY1, c1z, -1f, -1f, 0.34f, 0.34f, 0.32f)
                            roads.tri8(p0x, topY0, p0z, -1f, -1f, c1x, topY1, c1z, -1f, -1f, c0x, topY0, c0z, -1f, -1f, 0.34f, 0.34f, 0.32f)
                            // 3. Main sandstone/concrete paver walkway
                            roads.tri8(c0x, topY0, c0z, -1f, -1f, c1x, topY1, c1z, -1f, -1f, q1x, topY1, q1z, -1f, -1f, 0.42f, 0.40f, 0.37f)
                            roads.tri8(c0x, topY0, c0z, -1f, -1f, q1x, topY1, q1z, -1f, -1f, q0x, topY0, q0z, -1f, -1f, 0.42f, 0.40f, 0.37f)
                            // 4. Outer back-curb down to sloped grass
                            roads.tri8(q0x, outBase0, q0z, -1f, -1f, q1x, outBase1, q1z, -1f, -1f, q1x, topY1, q1z, -1f, -1f, 0.42f, 0.41f, 0.38f)
                            roads.tri8(q0x, outBase0, q0z, -1f, -1f, q1x, topY1, q1z, -1f, -1f, q0x, topY0, q0z, -1f, -1f, 0.42f, 0.41f, 0.38f)
                            prevEmitted = true
                            s += chunkStep
                        }
                    }
                }

                val markOff = y + 0.008f
                if (rd.cls <= RoadClass.PRIMARY) {
                    val mux0 = miterUx[k]; val muz0 = miterUz[k]
                    val mux1 = miterUx[k + 1]; val muz1 = miterUz[k + 1]
                    // Crisp white shoulder/edge lines using mitered normals & intersection clipping
                    val edgeOff = half - 0.35f
                    if (edgeOff > 2.2f) {
                        val edgeStep = if (inCBD) 4.0f else 6.0f
                        var es = 0f
                        while (es < len) {
                            val s0 = es; val s1 = min(len, es + edgeStep)
                            val t0 = s0 / len; val t1 = s1 / len
                            val x0 = ax + dx * s0; val z0 = az + dz * s0
                            val x1 = ax + dx * s1; val z1 = az + dz * s1
                            val mx = 0.5f * (x0 + x1); val mz = 0.5f * (z0 + z1)
                            val u0x = mux0 + (mux1 - mux0) * t0; val u0z = muz0 + (muz1 - muz0) * t0
                            val u1x = mux0 + (mux1 - mux0) * t1; val u1z = muz0 + (muz1 - muz0) * t1
                            val umx = 0.5f * (u0x + u1x); val umz = 0.5f * (u0z + u1z)
                            for (side in sides) {
                                val ex0 = x0 + u0x * (side * edgeOff); val ez0 = z0 + u0z * (side * edgeOff)
                                val exm = mx + umx * (side * edgeOff); val ezm = mz + umz * (side * edgeOff)
                                val ex1 = x1 + u1x * (side * edgeOff); val ez1 = z1 + u1z * (side * edgeOff)
                                if (!overlapsOtherRoad(exm, ezm, ri, RoadClass.RESIDENTIAL, -0.45f)) {
                                    val eo0 = side * edgeOff - 0.08f
                                    val eo1 = side * edgeOff + 0.08f
                                    val ym0 = map.terrainY(x0 + u0x * eo0, z0 + u0z * eo0) + markOff
                                    val ym1 = map.terrainY(x1 + u1x * eo0, z1 + u1z * eo0) + markOff
                                    roads.tri8(x0 + u0x * eo0, ym0, z0 + u0z * eo0, -1f, -1f, x1 + u1x * eo0, ym1, z1 + u1z * eo0, -1f, -1f, x1 + u1x * eo1, ym1, z1 + u1z * eo1, -1f, -1f, 0.92f, 0.92f, 0.90f)
                                    roads.tri8(x0 + u0x * eo0, ym0, z0 + u0z * eo0, -1f, -1f, x1 + u1x * eo1, ym1, z1 + u1z * eo1, -1f, -1f, x0 + u0x * eo1, ym0, z0 + u0z * eo1, -1f, -1f, 0.92f, 0.92f, 0.90f)
                                }
                            }
                            es += edgeStep
                        }
                    }
                    val markStep = 5.0f
                    var s = 0f
                    while (s < len) {
                        val s0 = s; val s1 = min(len, s + markStep)
                        val t0 = s0 / len; val t1 = s1 / len
                        val x0 = ax + dx * s0; val z0 = az + dz * s0
                        val x1 = ax + dx * s1; val z1 = az + dz * s1
                        val mx = 0.5f * (x0 + x1); val mz = 0.5f * (z0 + z1)
                        val u0x = mux0 + (mux1 - mux0) * t0; val u0z = muz0 + (muz1 - muz0) * t0
                        val u1x = mux0 + (mux1 - mux0) * t1; val u1z = muz0 + (muz1 - muz0) * t1
                        if (!overlapsOtherRoad(mx, mz, ri, RoadClass.RESIDENTIAL, -0.35f)) {
                            val ym0 = map.terrainY(x0, z0) + markOff
                            val ym1 = map.terrainY(x1, z1) + markOff
                            for (off in centerOffs) {
                                val lw = 0.11f
                                val ox0 = off - lw; val ox1 = off + lw
                                roads.tri8(x0 + u0x * ox0, ym0, z0 + u0z * ox0, -1f, -1f, x1 + u1x * ox0, ym1, z1 + u1z * ox0, -1f, -1f, x1 + u1x * ox1, ym1, z1 + u1z * ox1, -1f, -1f, 0.92f, 0.74f, 0.16f)
                                roads.tri8(x0 + u0x * ox0, ym0, z0 + u0z * ox0, -1f, -1f, x1 + u1x * ox1, ym1, z1 + u1z * ox1, -1f, -1f, x0 + u0x * ox1, ym0, z0 + u0z * ox1, -1f, -1f, 0.92f, 0.74f, 0.16f)
                            }
                        }
                        s += markStep
                    }
                    val laneOff = half * 0.50f
                    val dashStep = if (inCBD) 9f else 16f
                    s = 0f
                    while (s < len) {
                        val s0 = s; val s1 = min(len, s + 3.4f)
                        val t0 = s0 / len; val t1 = s1 / len
                        val x0 = ax + dx * s0; val z0 = az + dz * s0
                        val x1 = ax + dx * s1; val z1 = az + dz * s1
                        val mx = 0.5f * (x0 + x1); val mz = 0.5f * (z0 + z1)
                        val u0x = mux0 + (mux1 - mux0) * t0; val u0z = muz0 + (muz1 - muz0) * t0
                        val u1x = mux0 + (mux1 - mux0) * t1; val u1z = muz0 + (muz1 - muz0) * t1
                        val umx = 0.5f * (u0x + u1x); val umz = 0.5f * (u0z + u1z)
                        for (side in sides) {
                            val lx0 = x0 + u0x * (side * laneOff); val lz0 = z0 + u0z * (side * laneOff)
                            val lxm = mx + umx * (side * laneOff); val lzm = mz + umz * (side * laneOff)
                            val lx1 = x1 + u1x * (side * laneOff); val lz1 = z1 + u1z * (side * laneOff)
                            if (!overlapsOtherRoad(lxm, lzm, ri, RoadClass.RESIDENTIAL, -0.35f)) {
                                val lo = side * laneOff - 0.10f
                                val hi = side * laneOff + 0.10f
                                val ym0 = map.terrainY(x0 + u0x * lo, z0 + u0z * lo) + markOff
                                val ym1 = map.terrainY(x1 + u1x * lo, z1 + u1z * lo) + markOff
                                roads.tri8(x0 + u0x * lo, ym0, z0 + u0z * lo, -1f, -1f, x1 + u1x * lo, ym1, z1 + u1z * lo, -1f, -1f, x1 + u1x * hi, ym1, z1 + u1z * hi, -1f, -1f, 0.90f, 0.90f, 0.88f)
                                roads.tri8(x0 + u0x * lo, ym0, z0 + u0z * lo, -1f, -1f, x1 + u1x * hi, ym1, z1 + u1z * hi, -1f, -1f, x0 + u0x * hi, ym0, z0 + u0z * hi, -1f, -1f, 0.90f, 0.90f, 0.88f)
                            }
                        }
                        s += dashStep
                    }
                    // Zebra crosswalk stripes at major CBD avenue ends
                    if (inCBD && len > 28f && (k == 0 || k == rd.ptCount - 2)) {
                        val cwS = if (k == 0) 2.2f else len - 5.2f
                        val cx0 = ax + dx * cwS
                        val cz0 = az + dz * cwS
                        val cx1 = cx0 + dx * 2.8f
                        val cz1 = cz0 + dz * 2.8f
                        val ym0 = map.terrainY(cx0, cz0) + markOff
                        val ym1 = map.terrainY(cx1, cz1) + markOff
                        var stripeLat = -half + 1.0f
                        while (stripeLat < half - 0.8f) {
                            val sw0 = stripeLat - 0.34f
                            val sw1 = stripeLat + 0.34f
                            roads.tri8(cx0 + ux * sw0, ym0, cz0 + uz * sw0, -1f, -1f, cx1 + ux * sw0, ym1, cz1 + uz * sw0, -1f, -1f, cx1 + ux * sw1, ym1, cz1 + uz * sw1, -1f, -1f, 0.94f, 0.94f, 0.92f)
                            roads.tri8(cx0 + ux * sw0, ym0, cz0 + uz * sw0, -1f, -1f, cx1 + ux * sw1, ym1, cz1 + uz * sw1, -1f, -1f, cx0 + ux * sw1, ym0, cz0 + uz * sw1, -1f, -1f, 0.94f, 0.94f, 0.92f)
                            stripeLat += 1.55f
                        }
                    }
                } else if (rd.cls <= RoadClass.TERTIARY) {
                    val dashStep = if (inCBD) 9f else 16f
                    var s = 0f
                    while (s < len) {
                        val s0 = s; val s1 = min(len, s + 3.4f)
                        val x0 = ax + dx * s0; val z0 = az + dz * s0
                        val x1 = ax + dx * s1; val z1 = az + dz * s1
                        val mx = 0.5f * (x0 + x1); val mz = 0.5f * (z0 + z1)
                        if (!overlapsOtherRoad(mx, mz, ri, rd.cls, 0.8f)) {
                            val w = 0.16f
                            val ym0 = map.terrainY(x0, z0) + markOff
                            val ym1 = map.terrainY(x1, z1) + markOff
                            roads.tri8(x0 - ux * w, ym0, z0 - uz * w, -1f, -1f, x1 - ux * w, ym1, z1 - uz * w, -1f, -1f, x1 + ux * w, ym1, z1 + uz * w, -1f, -1f, 0.88f, 0.86f, 0.78f)
                            roads.tri8(x0 - ux * w, ym0, z0 - uz * w, -1f, -1f, x1 + ux * w, ym1, z1 + uz * w, -1f, -1f, x0 + ux * w, ym0, z0 + uz * w, -1f, -1f, 0.88f, 0.86f, 0.78f)
                        }
                        s += dashStep
                    }
                }
            }
        }
        // Riverfront terracotta-brick promenade & stone seawall along map.waters (Sisowath Quay style)
        val riverRoadPad = 0.8f
        for (w in map.waters) {
            if (w.ptCount < 3) continue
            // Compute rough centroid to orient outward land normal
            var wcx = 0f; var wcz = 0f
            for (k in 0 until w.ptCount) {
                wcx += map.waterPtsX[w.firstPt + k]
                wcz += map.waterPtsZ[w.firstPt + k]
            }
            wcx /= w.ptCount; wcz /= w.ptCount

            val wSegNx = FloatArray(w.ptCount)
            val wSegNz = FloatArray(w.ptCount)
            val wSegValid = BooleanArray(w.ptCount)
            for (k in 0 until w.ptCount) {
                val i0 = w.firstPt + k
                val i1 = w.firstPt + ((k + 1) % w.ptCount)
                val ax = map.waterPtsX[i0]; val az = map.waterPtsZ[i0]
                val bx = map.waterPtsX[i1]; val bz = map.waterPtsZ[i1]
                val segLen = hypot(bx - ax, bz - az)
                if (segLen < 2.5f) continue
                val dx = (bx - ax) / segLen
                val dz = (bz - az) / segLen
                var nx = -dz; var nz = dx
                val mx = 0.5f * (ax + bx); val mz = 0.5f * (az + bz)
                if (map.inWater(mx + nx * 2.5f, mz + nz * 2.5f)) {
                    nx = -nx; nz = -nz
                }
                if (map.inWater(mx + nx * 2.5f, mz + nz * 2.5f)) continue
                wSegNx[k] = nx; wSegNz[k] = nz; wSegValid[k] = true
            }
            val wMiterNx = FloatArray(w.ptCount)
            val wMiterNz = FloatArray(w.ptCount)
            for (k in 0 until w.ptCount) {
                val prev = (k - 1 + w.ptCount) % w.ptCount
                val hp = wSegValid[prev]
                val hn = wSegValid[k]
                when {
                    hp && hn -> {
                        var mx = wSegNx[prev] + wSegNx[k]
                        var mz = wSegNz[prev] + wSegNz[k]
                        val ml = hypot(mx, mz)
                        if (ml > 0.05f) {
                            mx /= ml; mz /= ml
                            val dot = mx * wSegNx[k] + mz * wSegNz[k]
                            val scale = min(1.60f, 1f / max(0.55f, dot))
                            wMiterNx[k] = mx * scale
                            wMiterNz[k] = mz * scale
                        } else {
                            wMiterNx[k] = wSegNx[k]; wMiterNz[k] = wSegNz[k]
                        }
                    }
                    hn -> { wMiterNx[k] = wSegNx[k]; wMiterNz[k] = wSegNz[k] }
                    hp -> { wMiterNx[k] = wSegNx[prev]; wMiterNz[k] = wSegNz[prev] }
                }
            }

            for (k in 0 until w.ptCount) {
                if (!wSegValid[k]) continue
                val kNext = (k + 1) % w.ptCount
                val i0 = w.firstPt + k
                val i1 = w.firstPt + kNext
                val ax = map.waterPtsX[i0]; val az = map.waterPtsZ[i0]
                val bx = map.waterPtsX[i1]; val bz = map.waterPtsZ[i1]
                val segLen = hypot(bx - ax, bz - az)
                val dx = (bx - ax) / segLen
                val dz = (bz - az) / segLen
                val nx = wSegNx[k]; val nz = wSegNz[k]
                val mnx0 = wMiterNx[k]; val mnz0 = wMiterNz[k]
                val mnx1 = wMiterNx[kNext]; val mnz1 = wMiterNz[kNext]

                val stepLen = 6f
                var s = 0f
                while (s < segLen) {
                    val s0 = s; val s1 = min(segLen, s + stepLen)
                    val t0 = s0 / segLen; val t1 = s1 / segLen
                    val ax0 = ax + dx * s0; val az0 = az + dz * s0
                    val bx0 = ax + dx * s1; val bz0 = az + dz * s1
                    val n0x = mnx0 + (mnx1 - mnx0) * t0; val n0z = mnz0 + (mnz1 - mnz0) * t0
                    val n1x = mnx0 + (mnx1 - mnx0) * t1; val n1z = mnz0 + (mnz1 - mnz0) * t1
                    val smx = 0.5f * (ax0 + bx0); val smz = 0.5f * (az0 + bz0)
                    s += stepLen

                    if (map.onBridge(smx, smz) || map.onBridge(ax0, az0) || map.onBridge(bx0, bz0)) continue
                    if (overlapsOtherRoad(smx, smz, -1, RoadClass.RESIDENTIAL, 2.5f) ||
                        overlapsOtherRoad(smx + nx * 2.8f, smz + nz * 2.8f, -1, RoadClass.RESIDENTIAL, 2.5f)) continue

                    // Terracotta / red-brick riverside promenade (5.2m wide, y = 0.16f) with seamless mitered corners
                    val promY = 0.16f
                    val pW = 5.2f
                    val px0 = ax0 + n0x * 0.45f; val pz0 = az0 + n0z * 0.45f
                    val px1 = bx0 + n1x * 0.45f; val pz1 = bz0 + n1z * 0.45f
                    val qx0 = ax0 + n0x * pW; val qz0 = az0 + n0z * pW
                    val qx1 = bx0 + n1x * pW; val qz1 = bz0 + n1z * pW
                    roads.tri8(px0, promY, pz0, -1f, -1f, px1, promY, pz1, -1f, -1f, qx1, promY, qz1, -1f, -1f, 0.66f, 0.35f, 0.28f)
                    roads.tri8(px0, promY, pz0, -1f, -1f, qx1, promY, qz1, -1f, -1f, qx0, promY, qz0, -1f, -1f, 0.66f, 0.35f, 0.28f)

                    // Outer concrete curb on inland edge of promenade
                    roads.tri8(qx0, 0.01f, qz0, -1f, -1f, qx1, 0.01f, qz1, -1f, -1f, qx1, promY, qz1, -1f, -1f, 0.48f, 0.47f, 0.45f)
                    roads.tri8(qx0, 0.01f, qz0, -1f, -1f, qx1, promY, qz1, -1f, -1f, qx0, promY, qz0, -1f, -1f, 0.48f, 0.47f, 0.45f)

                    // Low stone seawall & parapet railing at water edge (y = 0.0 .. 0.86m) + light coping cap (0.86 .. 0.94m)
                    val wH = 0.86f
                    val capH = 0.94f
                    // Water-facing vertical wall
                    roads.tri8(ax0, 0.0f, az0, -1f, -1f, bx0, 0.0f, bz0, -1f, -1f, bx0, wH, bz0, -1f, -1f, 0.64f, 0.62f, 0.58f)
                    roads.tri8(ax0, 0.0f, az0, -1f, -1f, bx0, wH, bz0, -1f, -1f, ax0, wH, az0, -1f, -1f, 0.64f, 0.62f, 0.58f)
                    // Land-facing parapet inner wall
                    roads.tri8(px0, promY, pz0, -1f, -1f, px1, promY, pz1, -1f, -1f, px1, wH, pz1, -1f, -1f, 0.68f, 0.66f, 0.62f)
                    roads.tri8(px0, promY, pz0, -1f, -1f, px1, wH, pz1, -1f, -1f, px0, wH, pz0, -1f, -1f, 0.68f, 0.66f, 0.62f)
                    // Top coping stone cap
                    val cx0 = ax0 - n0x * 0.06f; val cz0 = az0 - n0z * 0.06f
                    val cx1 = bx0 - n1x * 0.06f; val cz1 = bz0 - n1z * 0.06f
                    val dx0 = ax0 + n0x * 0.51f; val dz0 = az0 + n0z * 0.51f
                    val dx1 = bx0 + n1x * 0.51f; val dz1 = bz0 + n1z * 0.51f
                    roads.tri8(cx0, capH, cz0, -1f, -1f, cx1, capH, cz1, -1f, -1f, dx1, capH, dz1, -1f, -1f, 0.78f, 0.76f, 0.72f)
                    roads.tri8(cx0, capH, cz0, -1f, -1f, dx1, capH, dz1, -1f, -1f, dx0, capH, dz0, -1f, -1f, 0.78f, 0.76f, 0.72f)
                    // Coping edge lip
                    roads.tri8(cx0, wH, cz0, -1f, -1f, cx1, wH, cz1, -1f, -1f, cx1, capH, cz1, -1f, -1f, 0.72f, 0.70f, 0.66f)
                    roads.tri8(cx0, wH, cz0, -1f, -1f, cx1, capH, cz1, -1f, -1f, cx0, capH, cz0, -1f, -1f, 0.72f, 0.70f, 0.66f)
                }
            }
        }

        // Landscaped park stone walkways & manicured green garden rings at Phnom Penh's major parks
        val parkSpecs = arrayOf(
            doubleArrayOf(11.55638, 104.92821, 34.0), // Independence Monument roundabout lawn
            doubleArrayOf(11.55656, 104.93086, 38.0), // Neak Banh Tuek Park
            doubleArrayOf(11.55860, 104.93290, 56.0), // Wat Botum Park
            doubleArrayOf(11.56480, 104.93280, 44.0), // Royal Palace / Sisowath Quay Park
            doubleArrayOf(11.57610, 104.92310, 40.0), // Wat Phnom Park
            doubleArrayOf(11.55580, 104.93580, 54.0)  // Samdech Hun Sen Park
        )
        val pkXZ = FloatArray(2)
        for (pk in parkSpecs) {
            map.worldFromLatLon(pk[0], pk[1], pkXZ)
            val cxP = pkXZ[0]; val czP = pkXZ[1]
            val rad = pk[2].toFloat()
            if (map.inWater(cxP, czP)) continue
            val segs = 20
            val innerR = rad * 0.36f
            val outerR = rad * 0.50f
            for (i in 0 until segs) {
                val a0 = 6.2831853f * i / segs
                val a1 = 6.2831853f * (i + 1) / segs
                val mx = cxP + cos((a0 + a1) * 0.5f) * ((innerR + outerR) * 0.5f)
                val mz = czP + sin((a0 + a1) * 0.5f) * ((innerR + outerR) * 0.5f)
                if (map.inWater(mx, mz) || overlapsOtherRoad(mx, mz, -1, RoadClass.RESIDENTIAL, 1.0f)) continue
                val x0i = cxP + cos(a0) * innerR; val z0i = czP + sin(a0) * innerR
                val x1i = cxP + cos(a1) * innerR; val z1i = czP + sin(a1) * innerR
                val x0o = cxP + cos(a0) * outerR; val z0o = czP + sin(a0) * outerR
                val x1o = cxP + cos(a1) * outerR; val z1o = czP + sin(a1) * outerR
                val py = 0.13f
                roads.tri8(x0i, py, z0i, -1f, -1f, x1i, py, z1i, -1f, -1f, x1o, py, z1o, -1f, -1f, 0.72f, 0.48f, 0.40f)
                roads.tri8(x0i, py, z0i, -1f, -1f, x1o, py, z1o, -1f, -1f, x0o, py, z0o, -1f, -1f, 0.72f, 0.48f, 0.40f)
                val ly = 0.09f
                roads.tri8(cxP, ly, czP, -1f, -1f, x0i, ly, z0i, -1f, -1f, x1i, ly, z1i, -1f, -1f, 0.16f, 0.48f, 0.15f)
            }
        }
        return roads
    }

    fun buildStaticGeometry(game: Game, upload: DirectUploadScratch, existingMinimapVbo: Int): StaticWorldBuffers {
        val map = game.map
        val roads = buildRoadVertices(game)
        val roadVerts = roads.vertCount8
        val roadVbo = upload.uploadNewVbo(roads.data, roads.size, GLES30.GL_STATIC_DRAW)
        roads.clearAndRelease()

        val water = FloatVec(8192)
        val px = FloatVec(128)
        val pz = FloatVec(128)
        val idxScratch = IntVec(128)
        val tris = IntVec(256)

        for (w in map.waters) {
            px.clear(); pz.clear()
            for (k in 0 until w.ptCount) {
                px.push(map.waterPtsX[w.firstPt + k])
                pz.push(map.waterPtsZ[w.firstPt + k])
            }
            triangulate(px, pz, idxScratch, tris)
            var t = 0
            while (t + 2 < tris.size) {
                for (c in 0 until 3) {
                    val i = tris.data[t + c]
                    water.push8(px.data[i], 0.10f, pz.data[i], 0f, 0f, 1f, 1f, 1f)
                }
                t += 3
            }
        }
        // Outer GTA-style Ocean surrounding Phnom Penh island coastline (y = -0.28m)
        val oceanSpan = 9000f
        val oceanHalf = oceanSpan * 0.5f
        val oceanN = 44
        val oceanStep = oceanSpan / oceanN
        val oceanY = -0.28f
        for (oz in 0 until oceanN) {
            val z0 = -oceanHalf + oz * oceanStep
            val z1 = z0 + oceanStep
            for (ox in 0 until oceanN) {
                val x0 = -oceanHalf + ox * oceanStep
                val x1 = x0 + oceanStep
                val cxCell = (x0 + x1) * 0.5f
                val czCell = (z0 + z1) * 0.5f
                if (map.coastSignedDist(cxCell, czCell) < -oceanStep * 0.9f) continue
                water.push8(x0, oceanY, z0, 0f, 0f, 1f, 1f, 1f)
                water.push8(x1, oceanY, z0, 0f, 0f, 1f, 1f, 1f)
                water.push8(x1, oceanY, z1, 0f, 0f, 1f, 1f, 1f)
                water.push8(x0, oceanY, z0, 0f, 0f, 1f, 1f, 1f)
                water.push8(x1, oceanY, z1, 0f, 0f, 1f, 1f, 1f)
                water.push8(x0, oceanY, z1, 0f, 0f, 1f, 1f, 1f)
            }
        }

        val waterVerts = water.vertCount8
        val waterVbo = upload.uploadNewVbo(water.data, water.size, GLES30.GL_STATIC_DRAW)
        water.clearAndRelease()

        // Minimap static mesh (ocean background + sandy beach rim + city landmass)
        val mm = FloatVec(65536)
        val mmCx = (map.minX + map.maxX) * 0.5f
        val mmCz = (map.minZ + map.maxZ) * 0.5f
        val mmOceanR = 9000f
        mm.push6(mmCx - mmOceanR, mmCz - mmOceanR, 0.04f, 0.13f, 0.24f, 1f)
        mm.push6(mmCx + mmOceanR, mmCz - mmOceanR, 0.04f, 0.13f, 0.24f, 1f)
        mm.push6(mmCx + mmOceanR, mmCz + mmOceanR, 0.04f, 0.13f, 0.24f, 1f)
        mm.push6(mmCx - mmOceanR, mmCz - mmOceanR, 0.04f, 0.13f, 0.24f, 1f)
        mm.push6(mmCx + mmOceanR, mmCz + mmOceanR, 0.04f, 0.13f, 0.24f, 1f)
        mm.push6(mmCx - mmOceanR, mmCz + mmOceanR, 0.04f, 0.13f, 0.24f, 1f)

        val coastSegs = 80
        fun coastRadiusAt(angle: Float, targetSd: Float): Float {
            val ca = kotlin.math.cos(angle); val sa = kotlin.math.sin(angle)
            var lo = 200f; var hi = 5200f
            for (it in 0 until 16) {
                val mid = (lo + hi) * 0.5f
                if (map.coastSignedDist(mmCx + ca * mid, mmCz + sa * mid) < targetSd) lo = mid else hi = mid
            }
            return (lo + hi) * 0.5f
        }
        // Sandy beach fan (targetSd = -10f) then city landmass fan (targetSd = -55f)
        for (layer in arrayOf(
            floatArrayOf(-10f, 0.70f, 0.60f, 0.40f),
            floatArrayOf(-55f, 0.11f, 0.14f, 0.16f)
        )) {
            val sd = layer[0]; val colR = layer[1]; val colG = layer[2]; val colB = layer[3]
            var prevR = coastRadiusAt(0f, sd)
            for (si in 1..coastSegs) {
                val a0 = 6.2831853f * (si - 1) / coastSegs
                val a1 = 6.2831853f * si / coastSegs
                val r1 = coastRadiusAt(a1, sd)
                mm.push6(mmCx, mmCz, colR, colG, colB, 1f)
                mm.push6(mmCx + kotlin.math.cos(a0) * prevR, mmCz + kotlin.math.sin(a0) * prevR, colR, colG, colB, 1f)
                mm.push6(mmCx + kotlin.math.cos(a1) * r1, mmCz + kotlin.math.sin(a1) * r1, colR, colG, colB, 1f)
                prevR = r1
            }
        }
        val mtnDiscs = arrayOf(
            floatArrayOf(-3340f, -3500f, 620f, 0.16f, 0.30f, 0.16f),
            floatArrayOf(-3100f, -3720f, 520f, 0.18f, 0.34f, 0.17f),
            floatArrayOf(-3560f, -3300f, 480f, 0.18f, 0.34f, 0.17f),
            floatArrayOf(-3340f, -3500f, 360f, 0.28f, 0.44f, 0.22f),
            floatArrayOf(-3340f, -3500f, 180f, 0.44f, 0.52f, 0.30f)
        )
        for (md in mtnDiscs) {
            val segs = 24
            for (i in 0 until segs) {
                val a0 = 6.2831853f * i / segs
                val a1 = 6.2831853f * (i + 1) / segs
                mm.push6(md[0], md[1], md[3], md[4], md[5], 0.92f)
                mm.push6(md[0] + cos(a0) * md[2], md[1] + sin(a0) * md[2], md[3], md[4], md[5], 0.92f)
                mm.push6(md[0] + cos(a1) * md[2], md[1] + sin(a1) * md[2], md[3], md[4], md[5], 0.92f)
            }
        }

        for (w in map.waters) {
            px.clear(); pz.clear()
            for (k in 0 until w.ptCount) {
                px.push(map.waterPtsX[w.firstPt + k])
                pz.push(map.waterPtsZ[w.firstPt + k])
            }
            triangulate(px, pz, idxScratch, tris)
            var t = 0
            while (t + 2 < tris.size) {
                for (c in 0 until 3) {
                    val i = tris.data[t + c]
                    mm.push6(px.data[i], pz.data[i], 0.12f, 0.42f, 0.72f, 0.96f)
                }
                t += 3
            }
        }

        for (b in map.buildings) {
            if (b.ptCount < 3) continue
            px.clear(); pz.clear()
            for (k in 0 until b.ptCount) {
                px.push(map.buildPtsX[b.firstPt + k])
                pz.push(map.buildPtsZ[b.firstPt + k])
            }
            triangulate(px, pz, idxScratch, tris)
            var br = 0.24f; var bg = 0.27f; var bb = 0.32f
            if (b.kind == BuildingKind.TEMPLE) {
                br = 0.65f; bg = 0.54f; bb = 0.22f
            } else if (b.height > 45f) {
                br = 0.30f; bg = 0.42f; bb = 0.58f
            } else if (b.height > 18f) {
                br = 0.28f; bg = 0.33f; bb = 0.40f
            }
            var t = 0
            while (t + 2 < tris.size) {
                for (c in 0 until 3) {
                    val i = tris.data[t + c]
                    mm.push6(px.data[i], pz.data[i], br, bg, bb, 0.90f)
                }
                t += 3
            }
        }

        for (rd in map.roads) {
            val half = max(map.roadWidth(rd.cls) * 0.5f, 3f)
            val tint = when {
                rd.cls <= RoadClass.PRIMARY -> V3(0.95f, 0.78f, 0.35f)
                rd.cls <= RoadClass.TERTIARY -> V3(0.80f, 0.72f, 0.55f)
                else -> V3(0.55f, 0.58f, 0.62f)
            }
            for (k in 0 until rd.ptCount - 1) {
                val i0 = rd.firstPt + k
                val i1 = i0 + 1
                val ax = map.roadPtsX[i0]; val az = map.roadPtsZ[i0]
                val bx = map.roadPtsX[i1]; val bz = map.roadPtsZ[i1]
                var dx = bx - ax; var dz = bz - az
                val len = hypot(dx, dz)
                if (len < 0.3f) continue
                dx /= len; dz /= len
                val nx = -dz * half; val nz = dx * half
                mm.push6(ax + nx, az + nz, tint.x, tint.y, tint.z, 1f)
                mm.push6(ax - nx, az - nz, tint.x, tint.y, tint.z, 1f)
                mm.push6(bx - nx, bz - nz, tint.x, tint.y, tint.z, 1f)
                mm.push6(ax + nx, az + nz, tint.x, tint.y, tint.z, 1f)
                mm.push6(bx - nx, bz - nz, tint.x, tint.y, tint.z, 1f)
                mm.push6(bx + nx, bz + nz, tint.x, tint.y, tint.z, 1f)
            }
        }

        val minimapVerts = mm.vertCount6
        upload.uploadExistingVbo(existingMinimapVbo, mm.data, mm.size, GLES30.GL_STATIC_DRAW)
        mm.clearAndRelease()

        return StaticWorldBuffers(roadVbo, roadVerts, waterVbo, waterVerts, existingMinimapVbo, minimapVerts)
    }

    private val kGlassPal = arrayOf(
        V3(0.44f, 0.76f, 1.00f), // Vivid sky-blue curtain glass
        V3(0.32f, 0.80f, 0.82f), // Tropical emerald-teal glass
        V3(0.95f, 0.82f, 0.44f), // Warm golden-amber tower glass
        V3(0.36f, 0.60f, 0.94f), // Deep royal-cobalt glass
        V3(0.72f, 0.88f, 1.00f), // Crisp ice-blue glass
        V3(0.40f, 0.72f, 0.86f), // Ocean cyan-blue glass
        V3(0.60f, 0.66f, 0.90f), // Cool indigo-slate glass
        V3(0.48f, 0.82f, 0.72f)  // Seafoam-jade tower glass
    )

    private val kKhmerWallPal = arrayOf(
        V3(0.98f, 0.93f, 0.78f), // Classic Phnom Penh warm cream
        V3(0.98f, 0.78f, 0.28f), // Vibrant Colonial ochre yellow
        V3(0.97f, 0.97f, 0.96f), // Crisp bright white townhouse
        V3(0.96f, 0.62f, 0.42f), // Rich Khmer terracotta orange
        V3(0.56f, 0.88f, 0.74f), // Fresh tropical mint green
        V3(0.48f, 0.78f, 0.98f), // Bright sky-blue shophouse
        V3(0.95f, 0.70f, 0.56f), // Warm apricot-salmon stucco
        V3(0.94f, 0.46f, 0.46f), // Vibrant Khmer coral-red
        V3(0.96f, 0.86f, 0.48f), // Sunny marigold-champagne
        V3(0.78f, 0.70f, 0.94f), // Pastel lavender-lilac facade
        V3(0.46f, 0.82f, 0.86f), // Tropical turquoise shophouse
        V3(0.58f, 0.82f, 0.54f), // Lush tropical leaf-green
        V3(0.54f, 0.68f, 0.92f), // Crisp periwinkle-blue tower
        V3(0.94f, 0.62f, 0.74f), // Rose-pink Phnom Penh villa
        V3(0.92f, 0.74f, 0.34f), // Golden mustard sandstone
        V3(0.84f, 0.86f, 0.90f)  // Clean modern pearl-silver
    )

    /**
     * Computes oriented bounding box fit for a GLB building strictly inside [0.88] of its parcel
     * so adjacent buildings never overlap or protrude onto roads.
     * outFit: [0]=cx, [1]=cz, [2]=yaw, [3]=fitW, [4]=height, [5]=fitL, [6]=cat (0=house,1=shop,2=tower,3=building)
     */
    internal fun computeGlbBuildingFit(
        map: MapData, index: Int, px: FloatVec, pz: FloatVec, outFit: FloatArray
    ): Boolean {
        val b = map.buildings[index]
        val n = b.ptCount
        if (n < 3) return false
        px.clear(); pz.clear()
        var cxs = 0f; var czs = 0f
        for (k in 0 until n) {
            val ptx = map.buildPtsX[b.firstPt + k]
            val ptz = map.buildPtsZ[b.firstPt + k]
            px.push(ptx); pz.push(ptz)
            cxs += ptx; czs += ptz
        }
        cxs /= n; czs /= n

        var area2 = 0f
        var bestLen2 = -1f
        var ux = 1f; var uz = 0f
        for (k in 0 until n) {
            val k2 = (k + 1) % n
            val x0 = px.data[k]; val z0 = pz.data[k]
            val x1 = px.data[k2]; val z1 = pz.data[k2]
            area2 += x0 * z1 - x1 * z0
            val dx = x1 - x0; val dz = z1 - z0
            val l2 = dx * dx + dz * dz
            if (l2 > bestLen2) {
                bestLen2 = l2
                val l = kotlin.math.sqrt(max(1e-6f, l2))
                ux = dx / l; uz = dz / l
            }
        }
        val footprintArea = abs(area2) * 0.5f
        if (footprintArea < 24f) return false

        val vx = -uz; val vz = ux
        var minU = Float.MAX_VALUE; var maxU = -Float.MAX_VALUE
        var minV = Float.MAX_VALUE; var maxV = -Float.MAX_VALUE
        for (k in 0 until n) {
            val dx = px.data[k] - cxs
            val dz = pz.data[k] - czs
            val pu = dx * ux + dz * uz
            val pv = dx * vx + dz * vz
            if (pu < minU) minU = pu; if (pu > maxU) maxU = pu
            if (pv < minV) minV = pv; if (pv > maxV) maxV = pv
        }
        val spanU = maxU - minU
        val spanV = maxV - minV
        if (spanU < 5.5f || spanV < 5.5f || spanU > 42f || spanV > 42f) return false
        val aspect = max(spanU, spanV) / min(spanU, spanV)
        if (aspect > 2.3f) return false
        val fillRatio = footprintArea / max(1f, spanU * spanV)
        if (fillRatio < 0.72f) return false

        val bName = if (b.nameOff >= 0) map.name(b.nameOff).lowercase() else ""
        val isTemple = b.kind == BuildingKind.TEMPLE ||
            bName.contains("wat ") || bName.contains("វត្ត") || bName.contains("pagoda") ||
            bName.contains("ព្រះទីនាំង") || bName.contains("វិហារ") || bName.contains("mondop")
        val isGovHeritage = b.kind == BuildingKind.GOVERNMENT || b.kind == BuildingKind.SCHOOL ||
            bName.contains("ក្រសួង") || bName.contains("សាលារាជធានី") || bName.contains("ប្រៃសណីយ៍") ||
            bName.contains("ស្ថានីយ៍") || bName.contains("embassy") || bName.contains("ស្ថានទូត") ||
            bName.contains("chaktomuk") || bName.contains("ចតុមុខ")
        val isNamedHouse = b.kind == BuildingKind.RESIDENTIAL ||
            bName.contains("house") || bName.contains("villa") || bName.contains("ផ្ទះ")
        val isNamedTower = bName.contains("vattanac") || bName.contains("canadia") ||
            bName.contains("exchange") || bName.contains("morgan") || bName.contains("peak")

        var hh = (index.toLong() * 2654435761L) and 0xFFFFFFFFL
        hh = hh xor (hh ushr 13)
        hh = (hh * 2246822519L) and 0xFFFFFFFFL
        hh = hh xor (hh ushr 15)
        if (isTemple || isGovHeritage || isNamedTower) return false

        val cbdDist = hypot(cxs, czs)
        val inHeritageZone = (cxs in -240f..640f && czs in -1180f..240f) || cbdDist < 340f
        val inDaunPenhCbd = (cxs in -1550f..-550f && czs in -2150f..-1180f)
        val inBkkKohPich = (cxs in -450f..1700f && czs in 240f..1450f) ||
            (cxs in 820f..1720f && czs in -220f..960f)
        val inHighRiseZone = inDaunPenhCbd || inBkkKohPich
        val hv = ((hh ushr 9) and 1023L).toInt()
        var height = b.height
        val isDefaultPlaceholder = abs(height - 10f) < 0.05f
        if (isNamedTower) {
            height = if (!isDefaultPlaceholder && b.height > 20f) b.height else max(48f, b.levels.coerceAtLeast(24) * 3.8f)
        } else if (isGovHeritage) {
            height = if (!isDefaultPlaceholder && b.height > 12f) min(b.height, 22f) else 7.2f + (hv % 3) * 2.1f
        } else if (!isDefaultPlaceholder && b.height > 12f) {
            height = if (inHeritageZone && b.height > 24f) 14f + (hv % 4) * 2.2f else b.height
        } else if (b.levels >= 4 && !isNamedHouse) {
            val lvlH = b.levels * 3.25f
            height = if (inHeritageZone) min(lvlH, 16f) else if (inHighRiseZone) min(lvlH, 95f) else min(lvlH, 32f)
        } else {
            height = when {
                footprintArea < 95f -> 3.8f + (hv % 4) * 1.05f
                footprintArea < 260f -> when {
                    isNamedHouse || inHeritageZone -> 5.8f + (hv % 4) * 1.45f
                    inHighRiseZone -> 7.2f + (hv % 5) * 1.65f
                    else -> 6.0f + (hv % 4) * 1.50f
                }
                footprintArea < 460f -> when {
                    inHeritageZone -> 7.4f + (hv % 4) * 1.6f
                    inHighRiseZone -> 10.8f + (hv % 6) * 2.4f
                    else -> 8.5f + (hv % 5) * 1.8f
                }
                else -> when {
                    inHeritageZone -> 8.6f + (hv % 4) * 1.8f
                    inHighRiseZone && (hv % 5) == 0 -> 26.0f + (hv % 12) * 4.5f
                    inHighRiseZone -> 13.5f + (hv % 6) * 3.0f
                    else -> 10.5f + (hv % 5) * 2.4f
                }
            }
        }
        if (height < 6.5f || height > 36f) return false

        val midU = (minU + maxU) * 0.5f
        val midV = (minV + maxV) * 0.5f
        outFit[0] = cxs + ux * midU + vx * midV
        outFit[1] = czs + uz * midU + vz * midV
        outFit[2] = atan2(-uz, ux)
        outFit[3] = spanU * 0.94f
        outFit[4] = height
        outFit[5] = spanV * 0.94f
        outFit[6] = when {
            height > 20f || isNamedTower -> 2f // tall tower
            b.kind == BuildingKind.SHOP || b.kind == BuildingKind.MARKET || b.kind == BuildingKind.HOTEL || b.kind == BuildingKind.APARTMENT || height > 10.5f -> 1f // shop / mid-rise
            else -> 0f // low house / villa
        }
        return true
    }

    fun buildChunk(map: MapData, cx: Int, cz: Int, upload: DirectUploadScratch, hasGlbBuildings: Boolean = false): ChunkGpu {
        val mesh = FloatVec(16384)
        val count = buildChunkVertices(map, cx, cz, mesh, hasGlbBuildings)
        val cell = map.grid.cellSize
        val vbo = if (mesh.size > 0) upload.uploadNewVbo(mesh.data, mesh.size, GLES30.GL_STATIC_DRAW) else 0
        val vertCount = mesh.vertCount8
        mesh.clearAndRelease()
        return ChunkGpu(
            vbo = vbo,
            vertices = vertCount,
            buildings = count,
            x = map.grid.originX + (cx + 0.5f) * cell,
            z = map.grid.originZ + (cz + 0.5f) * cell
        )
    }

    internal fun buildChunkVertices(map: MapData, cx: Int, cz: Int, mesh: FloatVec, hasGlbBuildings: Boolean = false): Int {
        val glbFitTmp = if (hasGlbBuildings) FloatArray(7) else null
        var count = 0
        val px = FloatVec(64)
        val pz = FloatVec(64)
        val idxScratch = IntVec(64)
        val tris = IntVec(128)
        val uvTmp = FloatArray(4)
        val entTmp = BuildingEntranceTmp()
        val ix = FloatVec(64)
        val iz = FloatVec(64)

        fun tileUV(t: Int) {
            val col = t and 7
            uvTmp[0] = col * 0.125f + 0.0016f
            uvTmp[2] = (col + 1) * 0.125f - 0.0016f
            if (t < 16) {
                // Facade rows (t 0..7 = bottom row, t 8..15 = middle row) stored top-down in facade_atlas.
                val row = 2 - (t shr 3)
                uvTmp[1] = (row + 1) * 0.3333333f - 0.0016f
                uvTmp[3] = row * 0.3333333f + 0.0016f
            } else {
                uvTmp[1] = 0.3333333f - 0.0016f
                uvTmp[3] = 0.0016f
            }
        }

        val kConcrete = 16
        val kTrim = 17
        val kGold = 18
        val kRoofFlat = 19
        val kGlass = 20
        val kMetal = 21
        val kRoofTile = 22
        val kRoofZinc = 23

        map.grid.forEachInCell(cx, cz) { index ->
            if (glbFitTmp != null && computeGlbBuildingFit(map, index, px, pz, glbFitTmp)) {
                count++
                return@forEachInCell
            }
            val b = map.buildings[index]
            val n = b.ptCount
            if (n < 3) return@forEachInCell
            px.clear(); pz.clear()
            var cxs = 0f; var czs = 0f
            for (k in 0 until n) {
                val ptx = map.buildPtsX[b.firstPt + k]
                val ptz = map.buildPtsZ[b.firstPt + k]
                px.push(ptx); pz.push(ptz)
                cxs += ptx; czs += ptz
            }
            cxs /= n; czs /= n
            if (map.isOnRoad(cxs, czs, 0.8f)) return@forEachInCell
            for (k in 0 until n) {
                val vx = px.data[k]; val vz = pz.data[k]
                if (map.isOnRoad(vx, vz, 1.85f)) {
                    var lo = 0f; var hi = 0.72f
                    for (it in 0 until 6) {
                        val mid = (lo + hi) * 0.5f
                        val tx = vx + (cxs - vx) * mid
                        val tz = vz + (czs - vz) * mid
                        if (map.isOnRoad(tx, tz, 1.85f)) lo = mid else hi = mid
                    }
                    px.data[k] = vx + (cxs - vx) * hi
                    pz.data[k] = vz + (czs - vz) * hi
                }
            }

            var hh = (index.toLong() * 2654435761L) and 0xFFFFFFFFL
            hh = hh xor (hh ushr 13)
            hh = (hh * 2246822519L) and 0xFFFFFFFFL
            hh = hh xor (hh ushr 15)

            var minBx = px.data[0]; var maxBx = minBx
            var minBz = pz.data[0]; var maxBz = minBz
            var area2 = 0f
            for (k in 0 until n) {
                val xk = px.data[k]; val zk = pz.data[k]
                if (xk < minBx) minBx = xk; if (xk > maxBx) maxBx = xk
                if (zk < minBz) minBz = zk; if (zk > maxBz) maxBz = zk
                val k2 = (k + 1) % n
                area2 += xk * pz.data[k2] - px.data[k2] * zk
            }
            val footprintArea = abs(area2) * 0.5f
            val cbdDist = hypot(cxs, czs)

            val bName = if (b.nameOff >= 0) map.name(b.nameOff).lowercase() else ""
            val isTemple = b.kind == BuildingKind.TEMPLE ||
                bName.contains("wat ") || bName.contains("វត្ត") || bName.contains("pagoda") ||
                bName.contains("ព្រះទីនាំង") || bName.contains("វិហារ") || bName.contains("mondop")
            val isGovHeritage = b.kind == BuildingKind.GOVERNMENT || b.kind == BuildingKind.SCHOOL ||
                bName.contains("ក្រសួង") || bName.contains("សាលារាជធានី") || bName.contains("ប្រៃសណីយ៍") ||
                bName.contains("ស្ថានីយ៍") || bName.contains("embassy") || bName.contains("ស្ថានទូត") ||
                bName.contains("chaktomuk") || bName.contains("ចតុមុខ")
            val isNamedHouse = b.kind == BuildingKind.RESIDENTIAL ||
                bName.contains("house") || bName.contains("villa") || bName.contains("ផ្ទះ")
            val isNamedTower = bName.contains("vattanac") || bName.contains("canadia") ||
                bName.contains("exchange") || bName.contains("morgan") || bName.contains("peak")

            // Real Phnom Penh urban zoning from Google Maps / Sub-Decree 42:
            val inHeritageZone = (cxs in -240f..640f && czs in -1180f..240f) || cbdDist < 340f
            val inDaunPenhCbd = (cxs in -1550f..-550f && czs in -2150f..-1180f)
            val inBkkKohPich = (cxs in -450f..1700f && czs in 240f..1450f) ||
                (cxs in 820f..1720f && czs in -220f..960f)
            val inHighRiseZone = inDaunPenhCbd || inBkkKohPich

            val hv = ((hh ushr 9) and 1023L).toInt()
            var height = b.height
            val isDefaultPlaceholder = abs(height - 10f) < 0.05f
            if (isTemple) {
                height = if (!isDefaultPlaceholder && b.height > 6f) min(b.height, 14f) else 6.8f + (hv % 3) * 1.4f
            } else if (isNamedTower) {
                height = if (!isDefaultPlaceholder && b.height > 20f) b.height else max(48f, b.levels.coerceAtLeast(24) * 3.8f)
            } else if (isGovHeritage) {
                height = if (!isDefaultPlaceholder && b.height > 12f) min(b.height, 22f) else 7.2f + (hv % 3) * 2.1f
            } else if (!isDefaultPlaceholder && b.height > 12f) {
                height = if (inHeritageZone && b.height > 24f) 14f + (hv % 4) * 2.2f else b.height
            } else if (b.levels >= 4 && !isNamedHouse) {
                val lvlH = b.levels * 3.25f
                height = if (inHeritageZone) min(lvlH, 16f) else if (inHighRiseZone) min(lvlH, 95f) else min(lvlH, 32f)
            } else {
                height = when {
                    footprintArea < 95f -> 3.8f + (hv % 4) * 1.05f
                    footprintArea < 260f -> when {
                        isNamedHouse || inHeritageZone -> 5.8f + (hv % 4) * 1.45f
                        inHighRiseZone -> 7.2f + (hv % 5) * 1.65f
                        else -> 6.0f + (hv % 4) * 1.50f
                    }
                    footprintArea < 460f -> when {
                        inHeritageZone -> 7.4f + (hv % 4) * 1.6f
                        inHighRiseZone -> 10.8f + (hv % 6) * 2.4f
                        else -> 8.5f + (hv % 5) * 1.8f
                    }
                    else -> when {
                        inHeritageZone -> 8.6f + (hv % 4) * 1.8f
                        inHighRiseZone && (hv % 5) == 0 -> 26.0f + (hv % 12) * 4.5f
                        inHighRiseZone -> 13.5f + (hv % 6) * 3.0f
                        else -> 10.5f + (hv % 5) * 2.4f
                    }
                }
            }

            // Independent 64-bit spatial hash combining index, coordinates, footprint, and height
            // so every building & house has a unique appearance while keeping height untouched.
            var bh = (index.toLong() * 0x1E3779B97F4A7C15L) xor
                ((cxs * 13.7f).toInt().toLong() * 0x3F58476D1CE4E5B9L) xor
                ((czs * 17.3f).toInt().toLong() * 0x14D049BB133111EBL) xor
                ((footprintArea * 7.1f).toInt().toLong() shl 16) xor
                ((height * 19.3f).toInt().toLong() shl 32)
            bh = (bh xor (bh ushr 30)) * 0x3F58476D1CE4E5B9L
            bh = (bh xor (bh ushr 27)) * 0x14D049BB133111EBL
            bh = bh xor (bh ushr 31)
            val bh2 = ((bh * 0x1E3779B97F4A7C15L) xor (bh ushr 29))
            // Each real Phnom Penh building renders one of 5,200 distinct 3D house models.
            val houseModel = HouseModelCatalog.get(index % HouseModelCatalog.COUNT)

            fun hFrac(seed: Long, shift: Int): Float = (((seed ushr shift) and 0xFFL).toFloat() / 255f)
            fun tintJitter(base: V3, seed: Long, amt: Float = 0.085f, brightSpan: Float = 0.14f): V3 {
                val br = (1f - brightSpan * 0.5f) + hFrac(seed, 0) * brightSpan
                val dr = (hFrac(seed, 8) - 0.5f) * 2f * amt
                val dg = (hFrac(seed, 16) - 0.5f) * 2f * amt
                val db = (hFrac(seed, 24) - 0.5f) * 2f * amt
                return V3(
                    clampf(base.x * br + dr, 0.14f, 1.0f),
                    clampf(base.y * br + dg, 0.14f, 1.0f),
                    clampf(base.z * br + db, 0.14f, 1.0f)
                )
            }

            val isHighRise = height > 38f
            val isCommercialMid = height > 18f && !isHighRise
            val isIndustrial = b.kind == BuildingKind.INDUSTRIAL
            val archStyle = ((bh ushr 3) % 6L).toInt()
            val isShop = b.kind == BuildingKind.SHOP || b.kind == BuildingKind.MARKET ||
                (!isTemple && !isNamedHouse && !isHighRise && !isIndustrial && footprintArea in 50f..260f && height in 5.8f..15.5f && ((bh ushr 2) and 1L) == 0L)
            val isVilla = !isTemple && !isHighRise && !isCommercialMid && !isIndustrial &&
                (isNamedHouse || (!isShop && b.kind != BuildingKind.APARTMENT && b.kind != BuildingKind.HOTEL && height <= 10.5f && footprintArea in 48f..340f && ((bh ushr 5) % 3L) != 0L))
            val isShophouse = !isTemple && !isHighRise && !isIndustrial && !isVilla && !isGovHeritage &&
                (b.kind == BuildingKind.APARTMENT || b.kind == BuildingKind.HOTEL || isShop || (height in 6.5f..22f && footprintArea in 36f..420f))
            // Photo facade tiles (indices 0..15 in the atlas):
            // 0 Khmer shophouse bay, 1 open shopfront, 2 blue glass curtain wall, 3 heritage colonial bay,
            // 4 modern townhouse bay, 5 red brick bay, 6 teal glass curtain wall, 7 closed roller-shutter shopfront,
            // 8 Khmer wooden stilt house, 9 Khmer villa (blue shutters), 10 modern tube house, 11 terracotta villa,
            // 12 ochre heritage shophouse, 13 green wooden house, 14 grey concrete townhouse, 15 blue shophouse.
            val villaTiles = intArrayOf(9, 11, 13, 12, 8, 15, 10, 14)
            val shopTiles = intArrayOf(0, 12, 15, 10, 14, 4, 3, 5)
            val houseTiles = intArrayOf(8, 9, 11, 13, 14, 10, 15, 12)
            val hSel = houseModel.facadeVariant
            val tile = when {
                isHighRise -> if ((bh2 and 1L) == 0L) 2 else 6
                b.wallMat == "glass" -> if ((bh and 1L) == 0L) 2 else 6
                isTemple -> 0
                isIndustrial -> 14
                isCommercialMid -> when (((bh ushr 2) % 6L).toInt()) {
                    0 -> 0
                    1 -> 4
                    2 -> 3
                    3 -> 10
                    4 -> 14
                    else -> 2
                }
                isGovHeritage -> 3
                inHeritageZone -> when (archStyle) {
                    0, 3 -> 3
                    1 -> 12
                    2 -> 9
                    4 -> 0
                    else -> 4
                }
                isVilla -> villaTiles[hSel]
                isShop || isShophouse -> shopTiles[hSel]
                else -> houseTiles[hSel]
            }
            val altUpperTile = when (tile) {
                0 -> if ((bh2 and 1L) == 0L) 4 else 3
                3 -> if ((bh2 and 1L) == 0L) 12 else 3
                4 -> if ((bh2 and 1L) == 0L) 14 else 4
                5 -> if ((bh2 and 1L) == 0L) 11 else 5
                2 -> 6
                6 -> 2
                8 -> 13
                13 -> 8
                9 -> 11
                11 -> 9
                10 -> 14
                14 -> 10
                12 -> 9
                15 -> 12
                else -> tile
            }

            val shadeBase = blockTint(index)
            // Street-level facade: open shopfront or closed roller shutter on shop/commercial fronts.
            val groundTile = when {
                isHighRise || isTemple || isGovHeritage || isVilla -> tile
                isIndustrial || b.kind == BuildingKind.MARKET -> 7
                isShop || b.kind == BuildingKind.SHOP || b.kind == BuildingKind.APARTMENT || b.kind == BuildingKind.HOTEL ->
                    if (((bh2 ushr 2) and 1L) == 0L) 1 else 7
                else -> tile
            }
            var isConvexPoly = n in 3..6
            if (isConvexPoly) {
                var sign = 0
                for (k in 0 until n) {
                    val x0 = px.data[k]; val z0 = pz.data[k]
                    val x1 = px.data[(k + 1) % n]; val z1 = pz.data[(k + 1) % n]
                    val x2 = px.data[(k + 2) % n]; val z2 = pz.data[(k + 2) % n]
                    val cr = (x1 - x0) * (z2 - z1) - (z1 - z0) * (x2 - x1)
                    if (abs(cr) > 0.05f) {
                        val s = if (cr > 0f) 1 else -1
                        if (sign == 0) sign = s else if (sign != s) { isConvexPoly = false; break }
                    }
                }
            }
            // House-scale buildings use one of the 5,200 catalogue models with real 3D shape fields.
            val geoHouse = !isHighRise && !isTemple && !isGovHeritage && !isIndustrial && !isCommercialMid &&
                height in 3.0f..14.0f && footprintArea <= 700f
            val hmRoofForm = if (geoHouse && isConvexPoly) houseModel.roofForm else -1
            val osmFlatRoof = b.roofShape == "flat"
            val osmPitchedRoof = b.roofShape in listOf("gabled", "hipped", "pyramidal", "dome", "skillion", "mansard")
            val hasPitchedRoof = if (hmRoofForm >= 0) {
                hmRoofForm != 3 && hmRoofForm != 8
            } else {
                !isTemple && !osmFlatRoof && isConvexPoly && (
                    osmPitchedRoof || (
                        !isHighRise && height <= 13.5f &&
                        (isVilla || isGovHeritage || isIndustrial || b.kind == BuildingKind.MARKET ||
                            (footprintArea < 360f && (bh % 5L != 0L)))
                    )
                )
            }

            val wallCol: V3
            val groundWallCol: V3
            val trimCol: V3
            val roofCol: V3
            val pitchedRoofTile: Int
            if (isTemple) {
                wallCol = V3(0.98f, 0.95f, 0.86f)
                groundWallCol = wallCol
                trimCol = V3(0.98f, 0.84f, 0.34f)
                roofCol = V3(1.00f, 0.84f, 0.28f)
                pitchedRoofTile = kGold
            } else if (isGovHeritage) {
                val baseGov = if (((bh ushr 4) and 1L) != 0L) V3(0.96f, 0.83f, 0.46f) else V3(0.96f, 0.92f, 0.80f)
                wallCol = tintJitter(baseGov, bh, 0.04f, 0.08f)
                groundWallCol = V3(clampf(wallCol.x * 0.90f, 0.2f, 1f), clampf(wallCol.y * 0.90f, 0.2f, 1f), clampf(wallCol.z * 0.88f, 0.2f, 1f))
                trimCol = tintJitter(V3(0.97f, 0.96f, 0.93f), bh2, 0.02f, 0.05f)
                roofCol = tintJitter(V3(0.80f, 0.30f, 0.18f), bh xor bh2, 0.05f, 0.10f)
                pitchedRoofTile = kRoofTile
            } else if (isIndustrial || b.kind == BuildingKind.MARKET) {
                wallCol = tintJitter(V3(0.84f, 0.85f, 0.86f), bh, 0.06f, 0.12f)
                groundWallCol = V3(clampf(wallCol.x * 0.84f, 0.2f, 1f), clampf(wallCol.y * 0.84f, 0.2f, 1f), clampf(wallCol.z * 0.84f, 0.2f, 1f))
                trimCol = tintJitter(V3(0.68f, 0.70f, 0.74f), bh2, 0.05f, 0.10f)
                val baseIndRoof = if (((bh ushr 4) and 1L) != 0L) V3(0.24f, 0.48f, 0.80f) else V3(0.76f, 0.28f, 0.22f)
                roofCol = tintJitter(baseIndRoof, bh2, 0.06f, 0.12f)
                pitchedRoofTile = kRoofZinc
            } else if (isHighRise) {
                wallCol = tintJitter(kGlassPal[((bh ushr 11) % kGlassPal.size.toLong()).toInt()], bh, 0.06f, 0.12f)
                groundWallCol = V3(clampf(wallCol.x * 0.76f, 0.16f, 1f), clampf(wallCol.y * 0.76f, 0.16f, 1f), clampf(wallCol.z * 0.78f, 0.16f, 1f))
                trimCol = if ((bh2 and 1L) == 0L) tintJitter(V3(0.93f, 0.95f, 0.97f), bh2, 0.02f, 0.04f) else tintJitter(V3(0.24f, 0.27f, 0.33f), bh2, 0.05f, 0.10f)
                roofCol = tintJitter(V3(0.46f, 0.48f, 0.52f), bh xor bh2, 0.05f, 0.10f)
                pitchedRoofTile = kRoofFlat
            } else {
                val baseWall = if (inHeritageZone && ((bh ushr 10) % 3L) == 0L) {
                    V3(0.95f, 0.83f, 0.49f) // Heritage district iconic Phnom Penh yellow-ochre
                } else {
                    kKhmerWallPal[houseModel.wallColor.coerceIn(0, kKhmerWallPal.size - 1)]
                }
                wallCol = tintJitter(baseWall, bh, 0.135f, 0.24f)
                val hasTwoToneGround = ((bh2 ushr 5) % 3L) != 0L
                groundWallCol = if (hasTwoToneGround) {
                    val gStyle = ((bh2 ushr 7) % 3L).toInt()
                    when (gStyle) {
                        0 -> V3(clampf(wallCol.x * 0.80f, 0.18f, 1f), clampf(wallCol.y * 0.80f, 0.18f, 1f), clampf(wallCol.z * 0.79f, 0.18f, 1f))
                        1 -> tintJitter(V3(0.76f, 0.73f, 0.68f), bh2, 0.06f, 0.12f) // Stone/concrete plinth
                        else -> tintJitter(kKhmerWallPal[((bh2 ushr 11) % kKhmerWallPal.size.toLong()).toInt()], bh2, 0.06f, 0.12f)
                    }
                } else {
                    wallCol
                }
                trimCol = when {
                    isCommercialMid -> tintJitter(V3(0.36f, 0.39f, 0.45f), bh2, 0.06f, 0.12f)
                    houseModel.trimStyle == 0 -> tintJitter(V3(0.46f, 0.43f, 0.40f), bh2, 0.05f, 0.10f) // Dark bronze/charcoal trim
                    houseModel.trimStyle == 1 -> tintJitter(V3(0.88f, 0.82f, 0.70f), bh2, 0.04f, 0.08f) // Warm sandstone trim
                    houseModel.trimStyle == 2 -> tintJitter(V3(0.95f, 0.94f, 0.91f), bh2, 0.03f, 0.06f) // Crisp ivory/white trim
                    houseModel.trimStyle == 3 -> tintJitter(V3(0.62f, 0.66f, 0.70f), bh2, 0.04f, 0.08f) // Cool grey trim
                    else -> tintJitter(V3(0.78f, 0.88f, 0.84f), bh2, 0.04f, 0.08f) // Mint-tinted trim
                }
                val rp = houseModel.roofStyle
                when (rp) {
                    0, 1, 2 -> {
                        roofCol = tintJitter(V3(0.84f, 0.33f, 0.20f), bh xor bh2, 0.08f, 0.16f) // Classic Khmer terracotta clay tile
                        pitchedRoofTile = kRoofTile
                    }
                    3 -> {
                        roofCol = tintJitter(V3(0.22f, 0.45f, 0.78f), bh xor bh2, 0.07f, 0.14f) // Royal blue Khmer house zinc roof
                        pitchedRoofTile = kRoofZinc
                    }
                    4 -> {
                        roofCol = tintJitter(V3(0.20f, 0.54f, 0.38f), bh xor bh2, 0.07f, 0.14f) // Emerald zinc roof
                        pitchedRoofTile = kRoofZinc
                    }
                    5 -> {
                        roofCol = tintJitter(V3(0.60f, 0.22f, 0.22f), bh xor bh2, 0.06f, 0.12f) // Deep maroon roof
                        pitchedRoofTile = kRoofTile
                    }
                    6 -> {
                        roofCol = tintJitter(V3(0.22f, 0.24f, 0.28f), bh xor bh2, 0.04f, 0.08f) // Charcoal slate roof
                        pitchedRoofTile = kRoofZinc
                    }
                    7 -> {
                        roofCol = tintJitter(V3(0.56f, 0.58f, 0.62f), bh xor bh2, 0.06f, 0.12f) // Modern silver-grey zinc roof
                        pitchedRoofTile = kRoofZinc
                    }
                    8 -> {
                        roofCol = tintJitter(V3(0.42f, 0.56f, 0.68f), bh xor bh2, 0.06f, 0.12f) // Faded blue-grey zinc roof
                        pitchedRoofTile = kRoofZinc
                    }
                    else -> {
                        roofCol = tintJitter(V3(0.68f, 0.44f, 0.24f), bh xor bh2, 0.06f, 0.12f) // Warm brown clay tile roof
                        pitchedRoofTile = kRoofTile
                    }
                }
            }
            val finalWallCol = if (b.wallColorRgb >= 0) {
                V3(((b.wallColorRgb ushr 16) and 0xFF) / 255f, ((b.wallColorRgb ushr 8) and 0xFF) / 255f, (b.wallColorRgb and 0xFF) / 255f)
            } else wallCol
            val finalGroundWallCol = if (b.wallColorRgb >= 0) {
                V3(clampf(finalWallCol.x * 0.84f, 0.16f, 1f), clampf(finalWallCol.y * 0.84f, 0.16f, 1f), clampf(finalWallCol.z * 0.84f, 0.16f, 1f))
            } else groundWallCol
            val finalRoofCol = if (b.roofColorRgb >= 0) {
                V3(((b.roofColorRgb ushr 16) and 0xFF) / 255f, ((b.roofColorRgb ushr 8) and 0xFF) / 255f, (b.roofColorRgb and 0xFF) / 255f)
            } else roofCol
            val effectivePitchedRoofTile = when (b.roofMat) {
                "tile", "slate" -> kRoofTile
                "metal" -> kRoofZinc
                "concrete" -> if (osmPitchedRoof) pitchedRoofTile else kRoofFlat
                else -> pitchedRoofTile
            }
            val goldCol = V3(1.0f, 0.84f, 0.28f)

            // Photo facades keep their own photo colours; the building paint colour only adds a gentle cast.
            fun facadeCast(c: V3): V3 {
                if (tile == 2 || tile == 6) return V3(1f, 1f, 1f)
                val lum = 0.299f * c.x + 0.587f * c.y + 0.114f * c.z
                if (lum < 0.05f) return V3(1f, 1f, 1f)
                val k = 0.22f
                return V3(
                    clampf(1f + (c.x / lum - 1f) * k, 0.82f, 1.22f),
                    clampf(1f + (c.y / lum - 1f) * k, 0.82f, 1.22f),
                    clampf(1f + (c.z / lum - 1f) * k, 0.82f, 1.22f)
                )
            }
            val facadeTintCol = facadeCast(finalWallCol)
            val facadeTintGround = facadeCast(finalGroundWallCol)

            fun faceC(
                wx0: Float, wz0: Float, wx1: Float, wz1: Float, y0: Float, y1: Float,
                nx: Float, nz: Float, off: Float, t: Int, lt: Float, col: V3, flipU: Boolean = false
            ) {
                tileUV(t)
                val u0 = if (flipU) uvTmp[2] else uvTmp[0]
                val u1 = if (flipU) uvTmp[0] else uvTmp[2]
                val v0 = uvTmp[1]; val v1 = uvTmp[3]
                val ax0 = wx0 + nx * off; val az0 = wz0 + nz * off
                val ax1 = wx1 + nx * off; val az1 = wz1 + nz * off
                val r = lt * col.x; val g = lt * col.y; val bl = lt * col.z
                mesh.tri8(ax0, y0, az0, u0, v0, ax1, y0, az1, u1, v0, ax1, y1, az1, u1, v1, r, g, bl)
                mesh.tri8(ax0, y0, az0, u0, v0, ax1, y1, az1, u1, v1, ax0, y1, az0, u0, v1, r, g, bl)
            }

            fun face(wx0: Float, wz0: Float, wx1: Float, wz1: Float, y0: Float, y1: Float, nx: Float, nz: Float, off: Float, t: Int, lt: Float, useGroundCol: Boolean = false, flipU: Boolean = false) {
                val col = when {
                    t == kTrim -> trimCol
                    t == kGold -> goldCol
                    t == kRoofFlat || t == kRoofTile || t == kRoofZinc -> finalRoofCol
                    // Photo facade tiles (0..15) carry their own colours: only a mild paint-colour cast is applied.
                    t < 16 -> if (useGroundCol) facadeTintGround else facadeTintCol
                    else -> if (useGroundCol) finalGroundWallCol else finalWallCol
                }
                faceC(wx0, wz0, wx1, wz1, y0, y1, nx, nz, off, t, lt, col, flipU)
            }

            fun ledge(wx0: Float, wz0: Float, wx1: Float, wz1: Float, y: Float, nx: Float, nz: Float, off: Float, t: Int, lt: Float) {
                tileUV(t)
                val au = (uvTmp[0] + uvTmp[2]) * 0.5f; val av = (uvTmp[1] + uvTmp[3]) * 0.5f
                val ax1 = wx1 + nx * off; val az1 = wz1 + nz * off
                val ax0 = wx0 + nx * off; val az0 = wz0 + nz * off
                val col = if (t == kGold) goldCol else trimCol
                val r = lt * col.x; val g = lt * col.y; val bl = lt * col.z
                mesh.tri8(wx0, y, wz0, au, av, wx1, y, wz1, au, av, ax1, y, az1, au, av, r, g, bl)
                mesh.tri8(wx0, y, wz0, au, av, ax1, y, az1, au, av, ax0, y, az0, au, av, r, g, bl)
            }

            fun cap(cx0: Float, cz0: Float, cx1: Float, cz1: Float, y: Float, t: Int, lt: Float, col: V3 = roofCol) {
                tileUV(t)
                val u0 = uvTmp[0]; val v0 = uvTmp[1]; val u1 = uvTmp[2]; val v1 = uvTmp[3]
                val r = lt * col.x; val g = lt * col.y; val bl = lt * col.z
                mesh.tri8(cx0, y, cz0, u0, v0, cx1, y, cz0, u1, v0, cx1, y, cz1, u1, v1, r, g, bl)
                mesh.tri8(cx0, y, cz0, u0, v0, cx1, y, cz1, u1, v1, cx0, y, cz1, u0, v1, r, g, bl)
            }

            // 3D oriented box projecting outward along wall normal (nx, nz) and tangent (ex, ez)
            fun wallBox3D(
                bx0: Float, bz0: Float, bx1: Float, bz1: Float,
                ex: Float, ez: Float, nx: Float, nz: Float,
                d0: Float, d1: Float, y0: Float, y1: Float,
                t: Int, lt: Float, col: V3
            ) {
                tileUV(t)
                val u0 = uvTmp[0]; val v0 = uvTmp[1]; val u1 = uvTmp[2]; val v1 = uvTmp[3]
                val ax0 = bx0 + nx * d0; val az0 = bz0 + nz * d0
                val ax1 = bx1 + nx * d0; val az1 = bz1 + nz * d0
                val fx0 = bx0 + nx * d1; val fz0 = bz0 + nz * d1
                val fx1 = bx1 + nx * d1; val fz1 = bz1 + nz * d1
                // Front face
                val rf = lt * col.x; val gf = lt * col.y; val bf = lt * col.z
                mesh.tri8(fx0, y0, fz0, u0, v0, fx1, y0, fz1, u1, v0, fx1, y1, fz1, u1, v1, rf, gf, bf)
                mesh.tri8(fx0, y0, fz0, u0, v0, fx1, y1, fz1, u1, v1, fx0, y1, fz0, u0, v1, rf, gf, bf)
                // Side faces
                val sLt = lt * 0.82f
                val rs = sLt * col.x; val gs = sLt * col.y; val bs = sLt * col.z
                mesh.tri8(ax0, y0, az0, u0, v0, fx0, y0, fz0, u1, v0, fx0, y1, fz0, u1, v1, rs, gs, bs)
                mesh.tri8(ax0, y0, az0, u0, v0, fx0, y1, fz0, u1, v1, ax0, y1, az0, u0, v1, rs, gs, bs)
                mesh.tri8(fx1, y0, fz1, u0, v0, ax1, y0, az1, u1, v0, ax1, y1, az1, u1, v1, rs, gs, bs)
                mesh.tri8(fx1, y0, fz1, u0, v0, ax1, y1, az1, u1, v1, fx1, y1, fz1, u0, v1, rs, gs, bs)
                // Top & bottom faces
                val au = (u0 + u1) * 0.5f; val av = (v0 + v1) * 0.5f
                val rt = (lt * 1.06f).coerceAtMost(1.0f) * col.x
                val gt = (lt * 1.06f).coerceAtMost(1.0f) * col.y
                val bt = (lt * 1.06f).coerceAtMost(1.0f) * col.z
                mesh.tri8(ax0, y1, az0, au, av, ax1, y1, az1, au, av, fx1, y1, fz1, au, av, rt, gt, bt)
                mesh.tri8(ax0, y1, az0, au, av, fx1, y1, fz1, au, av, fx0, y1, fz0, au, av, rt, gt, bt)
                val rd = lt * 0.65f * col.x; val gd = lt * 0.65f * col.y; val bd = lt * 0.65f * col.z
                mesh.tri8(fx0, y0, fz0, au, av, fx1, y0, fz1, au, av, ax1, y0, az1, au, av, rd, gd, bd)
                mesh.tri8(fx0, y0, fz0, au, av, ax1, y0, az1, au, av, ax0, y0, az0, au, av, rd, gd, bd)
            }

            // 3D sloped Phnom Penh shop/shophouse awning with front valance
            fun slopedAwning3D(
                bx0: Float, bz0: Float, bx1: Float, bz1: Float,
                nx: Float, nz: Float, outDist: Float,
                yWall: Float, yEdge: Float, lt: Float, col: V3
            ) {
                tileUV(kTrim)
                val u0 = uvTmp[0]; val v0 = uvTmp[1]; val u1 = uvTmp[2]; val v1 = uvTmp[3]
                val fx0 = bx0 + nx * outDist; val fz0 = bz0 + nz * outDist
                val fx1 = bx1 + nx * outDist; val fz1 = bz1 + nz * outDist
                val topLt = (lt * 1.05f).coerceAtMost(1.0f)
                val r = topLt * col.x; val g = topLt * col.y; val bl = topLt * col.z
                // Sloped top canopy
                mesh.tri8(bx0, yWall, bz0, u0, v0, bx1, yWall, bz1, u1, v0, fx1, yEdge, fz1, u1, v1, r, g, bl)
                mesh.tri8(bx0, yWall, bz0, u0, v0, fx1, yEdge, fz1, u1, v1, fx0, yEdge, fz0, u0, v1, r, g, bl)
                // Front valance lip
                val valH = 0.22f
                val vr = lt * 0.88f * col.x; val vg = lt * 0.88f * col.y; val vb = lt * 0.88f * col.z
                mesh.tri8(fx0, yEdge - valH, fz0, u0, v0, fx1, yEdge - valH, fz1, u1, v0, fx1, yEdge, fz1, u1, v1, vr, vg, vb)
                mesh.tri8(fx0, yEdge - valH, fz0, u0, v0, fx1, yEdge, fz1, u1, v1, fx0, yEdge, fz0, u0, v1, vr, vg, vb)
                // Side end triangles
                val sr = lt * 0.72f * col.x; val sg2 = lt * 0.72f * col.y; val sb = lt * 0.72f * col.z
                mesh.tri8(bx0, yEdge, bz0, u0, v0, fx0, yEdge, fz0, u1, v0, bx0, yWall, bz0, u0, v1, sr, sg2, sb)
                mesh.tri8(fx1, yEdge, fz1, u0, v0, bx1, yEdge, bz1, u1, v0, bx1, yWall, bz1, u0, v1, sr, sg2, sb)
            }

            val floors = if (isHighRise) {
                clampf(floor(height / 4.2f + 0.5f), 10f, 32f).toInt()
            } else {
                clampf(floor(height / 3.3f + 0.5f), 1f, 12f).toInt()
            }
            val bMeshStart = mesh.size
            val fh = height / floors
            val lightTop = (0.78f + 0.22f * SUN_DIR.y) * shadeBase
            val baseLight = (0.62f + 0.38f * max(0f, SUN_DIR.x)) * shadeBase
            val lightDown = 0.34f * shadeBase
            // Per-building bay spacing, window proportions, recess depth, and trim projection
            val bayTarget = when {
                isHighRise -> 3.8f + hFrac(bh, 32) * 1.6f
                isShop -> 2.8f + hFrac(bh, 32) * 1.4f
                else -> 2.7f + hFrac(bh, 32) * 2.1f
            }
            val winRecess = -(0.07f + hFrac(bh2, 16) * 0.17f)
            val trimOut = 0.06f + hFrac(bh2, 24) * 0.18f
            val sillFrac = 0.14f + hFrac(bh2, 32) * 0.18f
            val headFrac = 0.08f + hFrac(bh2, 40) * 0.10f
            val mirrorAltBay = ((bh2 ushr 3) and 1L) != 0L
            val pierMode = if (isTemple) 0 else ((bh2 ushr 4) % 4L).toInt()
            val topFloorBand = floors >= 3 && ((bh2 ushr 6) and 1L) != 0L
            computeBuildingEntrance(map, b, entTmp)
            val isEnterable = false
            val entEdge = if (isEnterable) entTmp.edgeIdx else -1
            val doorHalfW = if (isEnterable) entTmp.halfW else 0f
            val doorH = min(2.65f, max(2.15f, fh - 0.24f))
            val wallThick = 0.35f
            val ceilY = min(fh - 0.10f, 3.25f)
            val hmWallForm = if (geoHouse) houseModel.wallForm else 0
            val hmBalcony = if (geoHouse) houseModel.balconyStyle else 0
            val hmCanopy = if (geoHouse) houseModel.canopyStyle else 0
            val hmOrnament = if (geoHouse) houseModel.ornament else 0
            val hasGoldEave = (hmOrnament and 4) != 0
            val hasQuoins = (hmOrnament and 1) != 0
            val hasFinials = (hmOrnament and 2) != 0
            // Front edge (longest wall) for entrance canopy / bay windows
            var frontEdgeK = -1
            var frontEdgeLen = 0f
            if (geoHouse && (hmCanopy > 0 || hmWallForm == 3) && height >= 3.2f && footprintArea >= 36f) {
                for (kk in 0 until n) {
                    val k2 = (kk + 1) % n
                    val el = hypot(px.data[k2] - px.data[kk], pz.data[k2] - pz.data[kk])
                    if (el > frontEdgeLen) { frontEdgeLen = el; frontEdgeK = kk }
                }
                if (frontEdgeLen < 3.8f) frontEdgeK = -1
            }
            var perimeter = 0f
            for (kk in 0 until n) {
                val k2 = (kk + 1) % n
                perimeter += hypot(px.data[k2] - px.data[kk], pz.data[k2] - pz.data[kk])
            }
            if (perimeter < 1f) perimeter = 1f
            // Bay budget keeps giant footprints and dense cells compact.
            val maxBays = when {
                isHighRise -> 42
                isTemple -> 44
                footprintArea > 1200f || perimeter > 240f -> 14
                footprintArea > 600f || perimeter > 140f -> 24
                footprintArea > 300f -> 42
                else -> 72
            }

            for (k in 0 until n) {
                val k2 = (k + 1) % n
                val wx0 = px.data[k]; val wz0 = pz.data[k]
                val wx1 = px.data[k2]; val wz1 = pz.data[k2]
                var ex = wx1 - wx0; var ez = wz1 - wz0
                val len = hypot(ex, ez)
                if (len < 0.4f) continue
                ex /= len; ez /= len
                var nx = -ez; var nz = ex
                val mx = (wx0 + wx1) * 0.5f - cxs
                val mz = (wz0 + wz1) * 0.5f - czs
                if (nx * mx + nz * mz < 0f) {
                    nx = -nx; nz = -nz
                }
                val ndl = max(0f, nx * SUN_DIR.x + nz * SUN_DIR.z)
                val light = (0.64f + 0.36f * ndl) * shadeBase
                val segBudget = max(1, (maxBays * len / perimeter).toInt())
                val segs = min(clampf(ceil(len / bayTarget), 1f, 10f).toInt(), segBudget)
                val awningCol = when (houseModel.awningStyle) {
                    0 -> tintJitter(V3(0.84f, 0.22f, 0.18f), bh2, 0.05f, 0.10f) // Khmer crimson
                    1 -> tintJitter(V3(0.16f, 0.44f, 0.78f), bh2, 0.05f, 0.10f) // Cobalt blue
                    2 -> tintJitter(V3(0.92f, 0.72f, 0.18f), bh2, 0.05f, 0.10f) // Warm gold
                    3 -> tintJitter(V3(0.20f, 0.56f, 0.34f), bh2, 0.05f, 0.10f) // Emerald
                    4 -> tintJitter(V3(0.86f, 0.44f, 0.16f), bh2, 0.05f, 0.10f) // Burnt orange
                    5 -> tintJitter(V3(0.18f, 0.56f, 0.58f), bh2, 0.05f, 0.10f) // Tropical teal
                    6 -> tintJitter(V3(0.56f, 0.18f, 0.26f), bh2, 0.05f, 0.10f) // Burgundy
                    else -> tintJitter(V3(0.32f, 0.35f, 0.40f), bh2, 0.05f, 0.10f) // Charcoal canopy
                }
                val showAwning = isShop && height >= 4.2f && len >= 4.4f && footprintArea >= 42f
                val awningY0 = 2.65f + hFrac(bh2, 48) * 0.40f
                val awningY1 = awningY0 + 0.24f + hFrac(bh2, 52) * 0.16f
                val awningOut = 0.95f + hFrac(bh2, 56) * 0.65f

                // 3D model shape: entrance canopy / porch (flat, gable porch, or Khmer portico)
                if (k == frontEdgeK && hmCanopy > 0) {
                    val porchHalf = min(1.55f, frontEdgeLen * 0.28f)
                    val midX = (wx0 + wx1) * 0.5f; val midZ = (wz0 + wz1) * 0.5f
                    val pA_X = midX - ex * porchHalf; val pA_Z = midZ - ez * porchHalf
                    val pB_X = midX + ex * porchHalf; val pB_Z = midZ + ez * porchHalf
                    val pDepth = 1.05f + hFrac(bh2, 44) * 0.35f
                    val postH = min(2.45f, max(1.7f, fh - 0.25f))
                    val postCol = if (hmCanopy == 3) trimCol else V3(0.42f, 0.26f, 0.14f)
                    val deckCol = V3(0.72f, 0.70f, 0.66f)
                    val postW = if (hmCanopy == 3) 0.11f else 0.07f
                    val postDX = nx * (pDepth - 0.16f); val postDZ = nz * (pDepth - 0.16f)
                    wallBox3D(pA_X, pA_Z, pB_X, pB_Z, ex, ez, nx, nz, 0f, pDepth, 0f, 0.16f, kConcrete, light * 0.90f, deckCol)
                    wallBox3D(pA_X + postDX - ex * postW, pA_Z + postDZ - ez * postW, pA_X + postDX + ex * postW, pA_Z + postDZ + ez * postW, ex, ez, nx, nz, 0f, 0.15f, 0.16f, postH, kConcrete, light * 0.90f, postCol)
                    wallBox3D(pB_X + postDX - ex * postW, pB_Z + postDZ - ez * postW, pB_X + postDX + ex * postW, pB_Z + postDZ + ez * postW, ex, ez, nx, nz, 0f, 0.15f, 0.16f, postH, kConcrete, light * 0.90f, postCol)
                    when (hmCanopy) {
                        1 -> {
                            wallBox3D(pA_X - ex * 0.18f, pA_Z - ez * 0.18f, pB_X + ex * 0.18f, pB_Z + ez * 0.18f, ex, ez, nx, nz, 0f, pDepth + 0.18f, postH, postH + 0.18f, kTrim, lightTop, trimCol)
                        }
                        2 -> {
                            slopedAwning3D(pA_X - ex * 0.16f, pA_Z - ez * 0.16f, pB_X + ex * 0.16f, pB_Z + ez * 0.16f, nx, nz, pDepth + 0.20f, postH + 0.30f, postH + 0.02f, light, roofCol)
                        }
                        else -> {
                            // Khmer portico: stepped canopy, gold edge trim and cap finial
                            wallBox3D(pA_X - ex * 0.22f, pA_Z - ez * 0.22f, pB_X + ex * 0.22f, pB_Z + ez * 0.22f, ex, ez, nx, nz, 0f, pDepth + 0.30f, postH, postH + 0.20f, kTrim, lightTop, trimCol)
                            wallBox3D(pA_X - ex * 0.10f, pA_Z - ez * 0.10f, pB_X + ex * 0.10f, pB_Z + ez * 0.10f, ex, ez, nx, nz, 0f, pDepth + 0.14f, postH + 0.20f, postH + 0.42f, kTrim, lightTop, trimCol)
                            wallBox3D(pA_X - ex * 0.22f, pA_Z - ez * 0.22f, pB_X + ex * 0.22f, pB_Z + ez * 0.22f, ex, ez, nx, nz, pDepth + 0.24f, pDepth + 0.34f, postH - 0.02f, postH + 0.03f, kTrim, lightTop, goldCol)
                            val fx0 = midX + nx * (pDepth + 0.14f); val fz0 = midZ + nz * (pDepth + 0.14f)
                            wallBox3D(fx0 - ex * 0.09f, fz0 - ez * 0.09f, fx0 + ex * 0.09f, fz0 + ez * 0.09f, ex, ez, nx, nz, 0f, 0.16f, postH + 0.42f, postH + 0.80f, kTrim, lightTop, goldCol)
                        }
                    }
                }
                // 3D model shape: vertical corner quoins on houses
                if (hasQuoins && hmWallForm != 2 && height >= 3.0f) {
                    val qTop = max(0.8f, height - 0.26f)
                    wallBox3D(wx0 - ex * 0.02f, wz0 - ez * 0.02f, wx0 + ex * 0.22f, wz0 + ez * 0.22f, ex, ez, nx, nz, 0f, 0.06f, 0.34f, qTop, kTrim, light * 0.94f, trimCol)
                    wallBox3D(wx1 - ex * 0.22f, wz1 - ez * 0.22f, wx1 + ex * 0.02f, wz1 + ez * 0.02f, ex, ez, nx, nz, 0f, 0.06f, 0.34f, qTop, kTrim, light * 0.94f, trimCol)
                }

                // 3D model wall shape features
                if (hmWallForm == 1) {
                    // Raised plinth + projecting cornice crown
                    wallBox3D(wx0, wz0, wx1, wz1, ex, ez, nx, nz, 0f, 0.08f, 0f, 0.44f, kConcrete, light * 0.88f, groundWallCol)
                    wallBox3D(wx0, wz0, wx1, wz1, ex, ez, nx, nz, 0f, 0.16f, height - 0.22f, height + 0.02f, kTrim, lightTop, trimCol)
                } else if (hmWallForm == 4) {
                    // Horizontal floor belt courses along every storey line
                    for (bf in 1 until floors) {
                        val by = bf * fh
                        wallBox3D(wx0, wz0, wx1, wz1, ex, ez, nx, nz, 0f, 0.16f, by - 0.09f, by + 0.09f, kTrim, light * 0.95f, trimCol)
                    }
                } else if (hmWallForm == 3 && k == frontEdgeK) {
                    // Projecting bay windows on the upper floors of the front wall
                    val bw = min(1.9f, max(1.1f, frontEdgeLen * 0.30f))
                    val bmX = (wx0 + wx1) * 0.5f; val bmZ = (wz0 + wz1) * 0.5f
                    val bx0 = bmX - ex * bw * 0.5f; val bz0 = bmZ - ez * bw * 0.5f
                    val bx1 = bmX + ex * bw * 0.5f; val bz1 = bmZ + ez * bw * 0.5f
                    for (bf in 1 until floors) {
                        val by0 = bf * fh + 0.55f
                        val by1 = (bf + 1) * fh - 0.35f
                        if (by1 - by0 > 0.6f) {
                            wallBox3D(bx0, bz0, bx1, bz1, ex, ez, nx, nz, 0f, 0.52f, by0, by1, kConcrete, light * 0.94f, trimCol)
                            faceC(bx0 + ex * 0.20f, bz0 + ez * 0.20f, bx1 - ex * 0.20f, bz1 - ez * 0.20f, by0 + 0.16f, by1 - 0.12f, nx, nz, 0.52f, kGlass, light * 0.98f, V3(0.62f, 0.78f, 0.90f))
                            wallBox3D(bx0, bz0, bx1, bz1, ex, ez, nx, nz, 0f, 0.60f, by0 - 0.07f, by0, kTrim, lightTop, trimCol)
                        }
                    }
                }

                val bayLen = len / segs
                val signCol = when (((bh2 ushr 8) % 6L).toInt()) {
                    0 -> V3(0.82f, 0.18f, 0.16f)
                    1 -> V3(0.14f, 0.36f, 0.72f)
                    2 -> V3(0.88f, 0.66f, 0.14f)
                    3 -> V3(0.14f, 0.48f, 0.30f)
                    4 -> V3(0.16f, 0.48f, 0.54f)
                    else -> V3(0.24f, 0.24f, 0.28f)
                }
                val ironRailCol = V3(0.22f, 0.24f, 0.28f)
                val acBodyCol = V3(0.90f, 0.91f, 0.92f)
                val acFanCol = V3(0.20f, 0.22f, 0.25f)

                val isEntEdgeNow = isEnterable && k == entEdge && len >= 4.0f
                val doorT0 = if (isEntEdgeNow) clampf((0.5f * len - doorHalfW) / len, 0.05f, 0.48f) else 1f
                val doorT1 = if (isEntEdgeNow) clampf((0.5f * len + doorHalfW) / len, 0.52f, 0.95f) else 0f
                for (sg in 0 until segs) {
                    val t0 = sg.toFloat() / segs
                    val t1 = (sg + 1).toFloat() / segs
                    val sx0 = wx0 + (wx1 - wx0) * t0; val sz0 = wz0 + (wz1 - wz0) * t0
                    val sx1 = wx0 + (wx1 - wx0) * t1; val sz1 = wz0 + (wz1 - wz0) * t1
                    val isCornerSolid = false
                    val flipBayU = mirrorAltBay && ((sg and 1) == 1)

                    // Vertical architectural mullions / pilasters between bays
                    if (bayLen >= 2.2f && sg > 0) {
                        val pilHalf = if (isHighRise) 0.11f else 0.13f
                        val pilOut = if (isHighRise) 0.11f else 0.08f
                        val px0 = sx0 - ex * pilHalf; val pz0 = sz0 - ez * pilHalf
                        val px1 = sx0 + ex * pilHalf; val pz1 = sz0 + ez * pilHalf
                        val pilCol = trimCol
                        wallBox3D(px0, pz0, px1, pz1, ex, ez, nx, nz, 0f, pilOut, 0f, height, kConcrete, light * 0.94f, pilCol)
                    }

                    // Villa raised stone plinth
                    if (isVilla) {
                        wallBox3D(sx0, sz0, sx1, sz1, ex, ez, nx, nz, 0f, 0.07f, 0f, 0.34f, kConcrete, light * 0.88f, groundWallCol)
                    }

                    for (f in 0 until floors) {
                        val y0 = f * fh
                        val y1 = y0 + fh
                        val isGround = (f == 0)
                        val overlapsDoor = isGround && isEntEdgeNow && t1 > doorT0 + 0.005f && t0 < doorT1 - 0.005f
                        if (overlapsDoor) {
                            // Draw solid left/right fragments of this bay outside the open doorway
                            if (doorT0 > t0 + 0.01f) {
                                val lx1 = wx0 + (wx1 - wx0) * doorT0
                                val lz1 = wz0 + (wz1 - wz0) * doorT0
                                face(sx0, sz0, lx1, lz1, y0, y1, nx, nz, 0f, kConcrete, light * 0.92f, useGroundCol = true)
                                val bandOut = if (isHighRise) 0.16f else trimOut
                                val wHi = y1 - max(0.24f, fh * headFrac)
                                face(sx0, sz0, lx1, lz1, wHi, y1, nx, nz, bandOut, kTrim, light * 0.90f)
                            }
                            if (t1 > doorT1 + 0.01f) {
                                val rx0 = wx0 + (wx1 - wx0) * doorT1
                                val rz0 = wz0 + (wz1 - wz0) * doorT1
                                face(rx0, rz0, sx1, sz1, y0, y1, nx, nz, 0f, kConcrete, light * 0.92f, useGroundCol = true)
                                val bandOut = if (isHighRise) 0.16f else trimOut
                                val wHi = y1 - max(0.24f, fh * headFrac)
                                face(rx0, rz0, sx1, sz1, wHi, y1, nx, nz, bandOut, kTrim, light * 0.90f)
                            }
                            continue
                        }
                        val hasBalcony = if (geoHouse) {
                            !isGround && hmBalcony != 0 && bayLen >= 2.4f &&
                                (f < floors - 1 || (bh and 1L) == 0L) &&
                                (((sg + f + (bh and 3L).toInt()) % 2) == 0 || segs <= 2)
                        } else {
                            !isGround && !isCornerSolid && isShophouse && bayLen >= 2.4f &&
                                (f < floors - 1 || (bh and 1L) == 0L) && (((sg + f + (bh and 3L).toInt()) % 2) == 0 || segs <= 2)
                        }
                        val winLo = y0 + when {
                            isGround && isShop -> 0.12f
                            hasBalcony -> 0.16f
                            isGround -> fh * sillFrac * 1.4f
                            else -> fh * sillFrac
                        }
                        val winHi = y1 - max(0.24f, fh * headFrac)
                        // Photo facade: one bay tile covers the whole storey (wall, windows, doors).
                        val faceTile = when {
                            isGround -> groundTile
                            topFloorBand && f == floors - 1 && !isTemple -> altUpperTile
                            (f and 1) == 1 && ((bh2 ushr 2) and 1L) != 0L && !isTemple -> altUpperTile
                            else -> tile
                        }
                        face(sx0, sz0, sx1, sz1, y0, y1, nx, nz, 0f, faceTile, light, useGroundCol = isGround, flipU = flipBayU)
                        if (winHi - winLo > 0.25f) {
                            // Realistic 3D window sill + upper lintel hood on houses & shophouses
                            if (!hasBalcony && !isCornerSolid && !isHighRise && !isTemple && bayLen >= 2.0f) {
                                val sillH = 0.09f
                                val wxL0 = sx0 + ex * 0.18f; val wzL0 = sz0 + ez * 0.18f
                                val wxL1 = sx1 - ex * 0.18f; val wzL1 = sz1 - ez * 0.18f
                                wallBox3D(wxL0, wzL0, wxL1, wzL1, ex, ez, nx, nz, 0f, 0.12f, winLo - sillH, winLo, kTrim, light * 0.95f, trimCol)
                                wallBox3D(wxL0, wzL0, wxL1, wzL1, ex, ez, nx, nz, 0f, 0.14f, winHi, winHi + 0.09f, kTrim, light * 0.92f, trimCol)
                            }
                            // Villa & residential house front entrance door, stone step, and tiled porch canopy
                            if (isGround && isVilla && sg == segs / 2 && bayLen >= 2.2f) {
                                val doorCol = V3(0.38f, 0.22f, 0.13f) // Khmer teak wood door
                                val stepCol = V3(0.74f, 0.72f, 0.68f)
                                val dMid = 0.5f
                                val dx0 = sx0 + ex * (bayLen * (dMid - 0.18f)); val dz0 = sz0 + ez * (bayLen * (dMid - 0.18f))
                                val dx1 = sx0 + ex * (bayLen * (dMid + 0.18f)); val dz1 = sz0 + ez * (bayLen * (dMid + 0.18f))
                                wallBox3D(dx0, dz0, dx1, dz1, ex, ez, nx, nz, 0f, 0.08f, 0.34f, min(winHi, 2.35f), kConcrete, light * 0.90f, doorCol)
                                wallBox3D(dx0 - ex * 0.18f, dz0 - ez * 0.18f, dx1 + ex * 0.18f, dz1 + ez * 0.18f, ex, ez, nx, nz, 0f, 0.58f, 0f, 0.34f, kConcrete, light * 0.88f, stepCol)
                                slopedAwning3D(dx0 - ex * 0.28f, dz0 - ez * 0.28f, dx1 + ex * 0.28f, dz1 + ez * 0.28f, nx, nz, 0.85f, 2.75f, 2.42f, light, roofCol)
                            }
                        }
                        val bandOut = if (isHighRise && f < 2) 0.16f else trimOut
                        ledge(sx0, sz0, sx1, sz1, y1, nx, nz, bandOut, kTrim, lightTop)
                        ledge(sx0, sz0, sx1, sz1, winHi, nx, nz, bandOut, kTrim, lightDown)
                        // 3D Balcony (យ៉ាប) with floor slab & parapet/railing
                        if (hasBalcony) {
                            val bDepth = 0.68f + hFrac(bh2, 14) * 0.24f
                            val bx0 = sx0 + ex * 0.16f; val bz0 = sz0 + ez * 0.16f
                            val bx1 = sx1 - ex * 0.16f; val bz1 = sz1 - ez * 0.16f
                            wallBox3D(bx0, bz0, bx1, bz1, ex, ez, nx, nz, 0f, bDepth, y0, y0 + 0.15f, kTrim, light * 0.95f, trimCol)
                            val railTop = y0 + 0.96f
                            val bStyle = if (geoHouse) hmBalcony else if ((bh and 2L) == 0L) 1 else 2
                            if (bStyle != 2) {
                                // Solid Khmer concrete balcony parapet + top coping
                                wallBox3D(bx0, bz0, bx1, bz1, ex, ez, nx, nz, bDepth - 0.10f, bDepth, y0 + 0.15f, railTop, kConcrete, light * 0.92f, wallCol)
                                wallBox3D(bx0, bz0, bx1, bz1, ex, ez, nx, nz, bDepth - 0.13f, bDepth + 0.03f, railTop, railTop + 0.07f, kTrim, lightTop, trimCol)
                                if (bStyle == 3) {
                                    // Planter box with greenery on the parapet
                                    val plX0 = bx0 + ex * 0.10f; val plZ0 = bz0 + ez * 0.10f
                                    val plX1 = bx1 - ex * 0.10f; val plZ1 = bz1 - ez * 0.10f
                                    wallBox3D(plX0, plZ0, plX1, plZ1, ex, ez, nx, nz, bDepth - 0.02f, bDepth + 0.16f, railTop + 0.07f, railTop + 0.26f, kConcrete, light * 0.94f, V3(0.40f, 0.30f, 0.22f))
                                    wallBox3D(plX0 + ex * 0.06f, plZ0 + ez * 0.06f, plX1 - ex * 0.06f, plZ1 - ez * 0.06f, ex, ez, nx, nz, bDepth, bDepth + 0.22f, railTop + 0.26f, railTop + 0.50f, kConcrete, light * 0.96f, V3(0.20f, 0.48f, 0.20f))
                                }
                            } else {
                                // Sleek dark metal handrail + mid bar
                                wallBox3D(bx0, bz0, bx1, bz1, ex, ez, nx, nz, bDepth - 0.07f, bDepth, railTop - 0.07f, railTop, kMetal, light * 0.88f, ironRailCol)
                                wallBox3D(bx0, bz0, bx1, bz1, ex, ez, nx, nz, bDepth - 0.06f, bDepth - 0.01f, y0 + 0.48f, y0 + 0.54f, kMetal, light * 0.85f, ironRailCol)
                            }
                        }

                        // 3D Exterior AC outdoor unit (ម៉ាស៊ីនត្រជាក់) on shophouse/apartment walls
                        if (!isGround && !isCornerSolid && !isHighRise && !isTemple && bayLen >= 2.2f &&
                            (((bh ushr ((f * 3 + sg) and 15)) and 3L) == 0L)
                        ) {
                            val acW = 0.68f
                            val acH = 0.48f
                            val acD = 0.28f
                            val acStart = bayLen * 0.14f
                            val ax0 = sx0 + ex * acStart; val az0 = sz0 + ez * acStart
                            val ax1 = sx0 + ex * (acStart + acW); val az1 = sz0 + ez * (acStart + acW)
                            val acY0 = y0 + 0.34f
                            wallBox3D(ax0, az0, ax1, az1, ex, ez, nx, nz, 0f, acD, acY0, acY0 + acH, kMetal, light * 0.96f, acBodyCol)
                            // Dark fan grille on front of AC unit
                            val gx0 = sx0 + ex * (acStart + 0.10f); val gz0 = sz0 + ez * (acStart + 0.10f)
                            val gx1 = sx0 + ex * (acStart + 0.42f); val gz1 = sz0 + ez * (acStart + 0.42f)
                            faceC(gx0, gz0, gx1, gz1, acY0 + 0.08f, acY0 + 0.40f, nx, nz, acD + 0.012f, kMetal, light * 0.85f, acFanCol)
                        }

                        // Ground-floor sloped awning (សំយាប) + shop signboard
                        if (isGround && showAwning && (pierMode == 0 || sg != 0 || ((bh ushr 9) and 1L) == 0L)) {
                            slopedAwning3D(sx0, sz0, sx1, sz1, nx, nz, awningOut, awningY1 + 0.26f, awningY0, light, awningCol)
                            if (b.kind == BuildingKind.SHOP || b.kind == BuildingKind.MARKET || (isShop && segs >= 2)) {
                                val sbX0 = sx0 + ex * 0.12f; val sbZ0 = sz0 + ez * 0.12f
                                val sbX1 = sx1 - ex * 0.12f; val sbZ1 = sz1 - ez * 0.12f
                                wallBox3D(sbX0, sbZ0, sbX1, sbZ1, ex, ez, nx, nz, 0f, 0.16f, awningY1 + 0.32f, min(y1 - 0.08f, awningY1 + 0.86f), kTrim, light * 0.96f, signCol)
                            }
                        }
                    }
                }
                if (isEntEdgeNow) {
                    val dx0 = wx0 + (wx1 - wx0) * doorT0; val dz0 = wz0 + (wz1 - wz0) * doorT0
                    val dx1 = wx0 + (wx1 - wx0) * doorT1; val dz1 = wz0 + (wz1 - wz0) * doorT1
                    val bandOut = if (isHighRise) 0.16f else trimOut
                    val winHiD = fh - max(0.24f, fh * headFrac)
                    // Transom glass & header lintel above open doorway
                    if (winHiD > doorH + 0.06f) {
                        face(dx0, dz0, dx1, dz1, doorH, winHiD, nx, nz, -0.06f, kGlass, light * 0.96f, useGroundCol = true)
                    }
                    face(dx0, dz0, dx1, dz1, max(doorH, winHiD), fh, nx, nz, bandOut, kTrim, light * 0.90f)
                    ledge(dx0, dz0, dx1, dz1, fh, nx, nz, bandOut, kTrim, lightTop)
                    // 3D doorway jamb pillars extending through wall thickness
                    val jw = 0.16f
                    wallBox3D(dx0, dz0, dx0 + ex * jw, dz0 + ez * jw, ex, ez, nx, nz, -wallThick, 0.12f, 0f, doorH, kTrim, light * 0.95f, trimCol)
                    wallBox3D(dx1 - ex * jw, dz1 - ez * jw, dx1, dz1, ex, ez, nx, nz, -wallThick, 0.12f, 0f, doorH, kTrim, light * 0.95f, trimCol)
                    // Doorway header beam
                    wallBox3D(dx0 - ex * 0.08f, dz0 - ez * 0.08f, dx1 + ex * 0.08f, dz1 + ez * 0.08f, ex, ez, nx, nz, -wallThick, 0.16f, doorH, doorH + 0.16f, kTrim, light * 0.96f, trimCol)
                    // Modern entrance portico canopy + warm lobby light strip underneath
                    val canX0 = dx0 - ex * 0.35f; val canZ0 = dz0 - ez * 0.35f
                    val canX1 = dx1 + ex * 0.35f; val canZ1 = dz1 + ez * 0.35f
                    wallBox3D(canX0, canZ0, canX1, canZ1, ex, ez, nx, nz, 0.02f, 1.35f, doorH + 0.10f, doorH + 0.26f, kTrim, lightTop, trimCol)
                    faceC(canX0 + ex * 0.20f, canZ0 + ez * 0.20f, canX1 - ex * 0.20f, canZ1 - ez * 0.20f, doorH + 0.09f, doorH + 0.095f, nx, nz, 0.72f, kGold, 1.0f, V3(1.0f, 0.96f, 0.84f))
                    // Open glass double-door leaves swung inward (65 deg)
                    val leafLen = min(0.88f, (doorT1 - doorT0) * len * 0.38f)
                    val lxInX = dx0 + ex * jw + (ex * 0.38f - nx * 0.92f) * leafLen
                    val lxInZ = dz0 + ez * jw + (ez * 0.38f - nz * 0.92f) * leafLen
                    faceC(dx0 + ex * jw, dz0 + ez * jw, lxInX, lxInZ, 0.04f, doorH - 0.05f, nx, nz, 0f, kGlass, 0.95f, V3(0.75f, 0.88f, 0.96f))
                    faceC(lxInX, lxInZ, dx0 + ex * jw, dz0 + ez * jw, 0.04f, doorH - 0.05f, -nx, -nz, 0f, kGlass, 0.90f, V3(0.75f, 0.88f, 0.96f))
                    val rxInX = dx1 - ex * jw + (-ex * 0.38f - nx * 0.92f) * leafLen
                    val rxInZ = dz1 - ez * jw + (-ez * 0.38f - nz * 0.92f) * leafLen
                    faceC(rxInX, rxInZ, dx1 - ex * jw, dz1 - ez * jw, 0.04f, doorH - 0.05f, nx, nz, 0f, kGlass, 0.95f, V3(0.75f, 0.88f, 0.96f))
                    faceC(dx1 - ex * jw, dz1 - ez * jw, rxInX, rxInZ, 0.04f, doorH - 0.05f, -nx, -nz, 0f, kGlass, 0.90f, V3(0.75f, 0.88f, 0.96f))
                }
                if (!hasPitchedRoof) {
                    val ph = min(1.05f, max(0.32f, fh * (0.16f + hFrac(bh, 40) * 0.16f)))
                    val parapetTile = if (((bh2 ushr 10) and 1L) == 0L) kTrim else kConcrete
                    val capTile = if (hasGoldEave) kGold else kTrim
                    face(wx0, wz0, wx1, wz1, height, height + ph, nx, nz, 0f, parapetTile, light * 0.96f)
                    ledge(wx0, wz0, wx1, wz1, height + ph, nx, nz, 0.20f, capTile, lightTop)
                    ledge(wx0, wz0, wx1, wz1, height + ph, nx, nz, -0.20f, capTile, lightTop)
                }
            }

            val roofSpanX = max(1f, maxBx - minBx)
            val roofSpanZ = max(1f, maxBz - minBz)
            val roofAlongX = roofSpanX >= roofSpanZ
            val roofSpanAlong = if (roofAlongX) roofSpanX else roofSpanZ
            val roofSpanAcross = if (roofAlongX) roofSpanZ else roofSpanX
            val roofPitch = 0.18f + hFrac(bh, 48) * 0.18f
            val roofBaseRidgeH = if (b.roofHeight > 0.2f) clampf(b.roofHeight, 0.6f, 8.5f) else clampf(min(roofSpanX, roofSpanZ) * roofPitch, 1.15f, 3.85f)
            val roofEaveY = height - (0.06f + hFrac(bh, 52) * 0.08f)
            val roofEaveDist = 0.26f + hFrac(bh, 56) * 0.12f
            val roofTileId = effectivePitchedRoofTile
            val roofBaseCol = finalRoofCol
            var ridgeTopY = -1f
            var ridgeHalfOut = 0f
            var ridgeAlongXOut = roofAlongX

            fun emitRoofShell(
                scale: Float, yEave: Float, yRidge: Float, ridgeHalf: Float,
                tileId: Int, eaveOver: Float, goldEave: Boolean, col: V3
            ) {
                tileUV(tileId)
                val ru0 = uvTmp[0]; val rv0 = uvTmp[1]; val ru1 = uvTmp[2]; val rv1 = uvTmp[3]
                for (k in 0 until n) {
                    val k2 = (k + 1) % n
                    val wx0 = cxs + (px.data[k] - cxs) * scale
                    val wz0 = czs + (pz.data[k] - czs) * scale
                    val wx1 = cxs + (px.data[k2] - cxs) * scale
                    val wz1 = czs + (pz.data[k2] - czs) * scale
                    val edx = wx1 - wx0; val edz = wz1 - wz0
                    val elen = hypot(edx, edz)
                    if (elen < 0.2f) continue
                    var rnx = -edz / elen; var rnz = edx / elen
                    if (rnx * ((wx0 + wx1) * 0.5f - cxs) + rnz * ((wz0 + wz1) * 0.5f - czs) < 0f) { rnx = -rnx; rnz = -rnz }
                    val uex = edx / elen; val uez = edz / elen
                    val ex0 = wx0 + rnx * eaveOver - uex * eaveOver
                    val ez0 = wz0 + rnz * eaveOver - uez * eaveOver
                    val ex1 = wx1 + rnx * eaveOver + uex * eaveOver
                    val ez1 = wz1 + rnz * eaveOver + uez * eaveOver
                    val rLt = (0.76f + 0.24f * max(0.18f, rnx * SUN_DIR.x + rnz * SUN_DIR.z + 0.35f * SUN_DIR.y)) * shadeBase
                    if (goldEave) {
                        faceC(ex0, ez0, ex1, ez1, yEave - 0.14f, yEave, rnx, rnz, 0f, kGold, rLt * 0.92f, goldCol)
                    } else {
                        faceC(ex0, ez0, ex1, ez1, yEave - 0.14f, yEave, rnx, rnz, 0f, kTrim, rLt * 0.88f, trimCol)
                    }
                    val rr = rLt * col.x; val rg = rLt * col.y; val rb = rLt * col.z
                    val rx0: Float; val rz0: Float; val rx1: Float; val rz1: Float
                    if (roofAlongX) {
                        rx0 = clampf(wx0, cxs - ridgeHalf, cxs + ridgeHalf)
                        rx1 = clampf(wx1, cxs - ridgeHalf, cxs + ridgeHalf)
                        rz0 = czs; rz1 = czs
                    } else {
                        rx0 = cxs; rx1 = cxs
                        rz0 = clampf(wz0, czs - ridgeHalf, czs + ridgeHalf)
                        rz1 = clampf(wz1, czs - ridgeHalf, czs + ridgeHalf)
                    }
                    val rSegs = clampf(ceil(elen / 3.8f), 1f, 5f).toInt()
                    for (rs in 0 until rSegs) {
                        val f0 = rs.toFloat() / rSegs
                        val f1 = (rs + 1).toFloat() / rSegs
                        val qex0 = ex0 + (ex1 - ex0) * f0; val qez0 = ez0 + (ez1 - ez0) * f0
                        val qex1 = ex0 + (ex1 - ex0) * f1; val qez1 = ez0 + (ez1 - ez0) * f1
                        val qrx0 = rx0 + (rx1 - rx0) * f0; val qrz0 = rz0 + (rz1 - rz0) * f0
                        val qrx1 = rx0 + (rx1 - rx0) * f1; val qrz1 = rz0 + (rz1 - rz0) * f1
                        if (abs(qrx1 - qrx0) + abs(qrz1 - qrz0) > 0.08f) {
                            mesh.tri8(qex0, yEave, qez0, ru0, rv0, qex1, yEave, qez1, ru1, rv0, qrx1, yRidge, qrz1, ru1, rv1, rr, rg, rb)
                            mesh.tri8(qex0, yEave, qez0, ru0, rv0, qrx1, yRidge, qrz1, ru1, rv1, qrx0, yRidge, qrz0, ru0, rv1, rr, rg, rb)
                        } else {
                            val ruMid = (ru0 + ru1) * 0.5f
                            mesh.tri8(qex0, yEave, qez0, ru0, rv0, qex1, yEave, qez1, ru1, rv0, qrx0, yRidge, qrz0, ruMid, rv1, rr, rg, rb)
                        }
                    }
                }
            }

            fun emitRoofFrustum(
                scaleBottom: Float, yBottom: Float, scaleTop: Float, yTop: Float,
                tileId: Int, eaveOver: Float, goldEave: Boolean, col: V3
            ) {
                tileUV(tileId)
                val ru0 = uvTmp[0]; val rv0 = uvTmp[1]; val ru1 = uvTmp[2]; val rv1 = uvTmp[3]
                for (k in 0 until n) {
                    val k2 = (k + 1) % n
                    val bx0 = cxs + (px.data[k] - cxs) * scaleBottom
                    val bz0 = czs + (pz.data[k] - czs) * scaleBottom
                    val bx1 = cxs + (px.data[k2] - cxs) * scaleBottom
                    val bz1 = czs + (pz.data[k2] - czs) * scaleBottom
                    val edx = bx1 - bx0; val edz = bz1 - bz0
                    val elen = hypot(edx, edz)
                    if (elen < 0.2f) continue
                    var rnx = -edz / elen; var rnz = edx / elen
                    if (rnx * ((bx0 + bx1) * 0.5f - cxs) + rnz * ((bz0 + bz1) * 0.5f - czs) < 0f) { rnx = -rnx; rnz = -rnz }
                    val uex = edx / elen; val uez = edz / elen
                    val ox0 = bx0 + rnx * eaveOver - uex * eaveOver
                    val oz0 = bz0 + rnz * eaveOver - uez * eaveOver
                    val ox1 = bx1 + rnx * eaveOver + uex * eaveOver
                    val oz1 = bz1 + rnz * eaveOver + uez * eaveOver
                    val tx0 = cxs + (px.data[k] - cxs) * scaleTop
                    val tz0 = czs + (pz.data[k] - czs) * scaleTop
                    val tx1 = cxs + (px.data[k2] - cxs) * scaleTop
                    val tz1 = czs + (pz.data[k2] - czs) * scaleTop
                    val rLt = (0.76f + 0.24f * max(0.18f, rnx * SUN_DIR.x + rnz * SUN_DIR.z + 0.35f * SUN_DIR.y)) * shadeBase
                    if (goldEave) {
                        faceC(ox0, oz0, ox1, oz1, yBottom - 0.12f, yBottom, rnx, rnz, 0f, kGold, rLt * 0.90f, goldCol)
                    } else {
                        faceC(ox0, oz0, ox1, oz1, yBottom - 0.12f, yBottom, rnx, rnz, 0f, kTrim, rLt * 0.86f, trimCol)
                    }
                    val rr = rLt * col.x; val rg = rLt * col.y; val rb = rLt * col.z
                    mesh.tri8(ox0, yBottom, oz0, ru0, rv0, ox1, yBottom, oz1, ru1, rv0, tx1, yTop, tz1, ru1, rv1, rr, rg, rb)
                    mesh.tri8(ox0, yBottom, oz0, ru0, rv0, tx1, yTop, tz1, ru1, rv1, tx0, yTop, tz0, ru0, rv1, rr, rg, rb)
                }
            }

            fun emitCrossWing(
                wcX: Float, wcZ: Float, halfX: Float, halfZ: Float, ridgeZ: Boolean,
                yEave: Float, yRidge: Float, tileId: Int, col: V3
            ) {
                tileUV(tileId)
                val u0 = uvTmp[0]; val v0 = uvTmp[1]; val u1 = uvTmp[2]; val v1 = uvTmp[3]
                val rLt = (0.84f + 0.16f * SUN_DIR.y) * shadeBase
                val rC = rLt * col.x; val gC = rLt * col.y; val bC = rLt * col.z
                if (ridgeZ) {
                    val zA = wcZ - halfZ; val zB = wcZ + halfZ
                    mesh.tri8(wcX, yRidge, zA, u0, v1, wcX, yRidge, zB, u0, v1, wcX + halfX, yEave, zB, u1, v0, rC * 0.92f, gC * 0.92f, bC * 0.92f)
                    mesh.tri8(wcX, yRidge, zA, u0, v1, wcX + halfX, yEave, zB, u1, v0, wcX + halfX, yEave, zA, u1, v0, rC * 0.92f, gC * 0.92f, bC * 0.92f)
                    mesh.tri8(wcX, yRidge, zB, u0, v1, wcX, yRidge, zA, u0, v1, wcX - halfX, yEave, zA, u1, v0, rC, gC, bC)
                    mesh.tri8(wcX, yRidge, zB, u0, v1, wcX - halfX, yEave, zA, u1, v0, wcX - halfX, yEave, zB, u1, v0, rC, gC, bC)
                } else {
                    val xA = wcX - halfX; val xB = wcX + halfX
                    mesh.tri8(xB, yRidge, wcZ, u0, v1, xA, yRidge, wcZ, u0, v1, xA, yEave, wcZ + halfZ, u1, v0, rC * 0.92f, gC * 0.92f, bC * 0.92f)
                    mesh.tri8(xB, yRidge, wcZ, u0, v1, xA, yEave, wcZ + halfZ, u1, v0, xB, yEave, wcZ + halfZ, u1, v0, rC * 0.92f, gC * 0.92f, bC * 0.92f)
                    mesh.tri8(xA, yRidge, wcZ, u0, v1, xB, yRidge, wcZ, u0, v1, xB, yEave, wcZ - halfZ, u1, v0, rC, gC, bC)
                    mesh.tri8(xA, yRidge, wcZ, u0, v1, xB, yEave, wcZ - halfZ, u1, v0, xA, yEave, wcZ - halfZ, u1, v0, rC, gC, bC)
                }
            }

            fun emitShedRoof(col: V3, tileId: Int) {
                triangulate(px, pz, idxScratch, tris)
                tileUV(tileId)
                val ru0 = uvTmp[0]; val rv0 = uvTmp[1]; val ru1 = uvTmp[2]; val rv1 = uvTmp[3]
                val rise = clampf(min(roofSpanX, roofSpanZ) * 0.24f, 0.9f, 2.4f)
                val yLow = height - 0.02f
                fun shedY(vx: Float, vz: Float): Float {
                    val t = if (roofAlongX) clampf((vx - minBx) / roofSpanX, 0f, 1f) else clampf((vz - minBz) / roofSpanZ, 0f, 1f)
                    return yLow + t * rise
                }
                var t = 0
                while (t + 2 < tris.size) {
                    for (c in 0 until 3) {
                        val i = tris.data[t + c]
                        val vx = px.data[i]; val vz = pz.data[i]
                        val yy = shedY(vx, vz)
                        val ux = clampf((vx - minBx) / roofSpanX, 0f, 1f)
                        val vzN = clampf((vz - minBz) / roofSpanZ, 0f, 1f)
                        mesh.push8(vx, yy, vz, ru0 + ux * (ru1 - ru0), rv0 + vzN * (rv1 - rv0), lightTop * col.x, lightTop * col.y, lightTop * col.z)
                    }
                    t += 3
                }
                for (k in 0 until n) {
                    val k2 = (k + 1) % n
                    val wx0 = px.data[k]; val wz0 = pz.data[k]
                    val wx1 = px.data[k2]; val wz1 = pz.data[k2]
                    val edx = wx1 - wx0; val edz = wz1 - wz0
                    val elen = hypot(edx, edz)
                    if (elen < 0.3f) continue
                    var nx = -edz / elen; var nz = edx / elen
                    if (nx * ((wx0 + wx1) * 0.5f - cxs) + nz * ((wz0 + wz1) * 0.5f - czs) < 0f) { nx = -nx; nz = -nz }
                    val y0 = shedY(wx0, wz0); val y1 = shedY(wx1, wz1)
                    val rr = lightTop * col.x * 0.85f; val rg = lightTop * col.y * 0.85f; val rb = lightTop * col.z * 0.85f
                    val fu0 = ru0; val fv0 = rv0
                    mesh.tri8(wx0 + nx * 0.04f, height - 0.04f, wz0 + nz * 0.04f, fu0, fv0, wx1 + nx * 0.04f, height - 0.04f, wz1 + nz * 0.04f, fu0, fv0, wx1 + nx * 0.04f, y1, wz1 + nz * 0.04f, fu0, fv0, rr, rg, rb)
                    mesh.tri8(wx0 + nx * 0.04f, height - 0.04f, wz0 + nz * 0.04f, fu0, fv0, wx1 + nx * 0.04f, y1, wz1 + nz * 0.04f, fu0, fv0, wx0 + nx * 0.04f, y0, wz0 + nz * 0.04f, fu0, fv0, rr, rg, rb)
                }
                ridgeTopY = height + rise
                ridgeAlongXOut = roofAlongX
            }

            fun emitDome(cx: Float, cz: Float, rad: Float, baseY: Float, domeH: Float, sides: Int, tileId: Int, col: V3) {
                tileUV(tileId)
                val u0 = uvTmp[0]; val v0 = uvTmp[1]; val u1 = uvTmp[2]; val v1 = uvTmp[3]
                val levels = 4
                val drumH = domeH * 0.28f
                val rr = lightTop * col.x; val rg = lightTop * col.y; val rb = lightTop * col.z
                for (side in 0 until sides) {
                    val a0 = 6.2831853f * side / sides; val a1 = 6.2831853f * (side + 1) / sides
                    val x0 = cx + cos(a0) * rad; val z0 = cz + sin(a0) * rad
                    val x1 = cx + cos(a1) * rad; val z1 = cz + sin(a1) * rad
                    mesh.tri8(x0, baseY, z0, u0, v0, x1, baseY, z1, u1, v0, x1, baseY + drumH, z1, u1, v1, rr, rg, rb)
                    mesh.tri8(x0, baseY, z0, u0, v0, x1, baseY + drumH, z1, u1, v1, x0, baseY + drumH, z0, u0, v1, rr, rg, rb)
                }
                var prevR = rad
                var prevY = baseY + drumH
                for (lv in 1..levels) {
                    val frac = lv.toFloat() / levels
                    val nr = rad * cos(frac * 1.30f)
                    val ny = baseY + drumH + (domeH - drumH) * (sin(frac * 1.25f) / sin(1.25f))
                    val lit = (0.70f + 0.30f * (1f - frac)) * shadeBase
                    val cr = lit * col.x; val cg = lit * col.y; val cb = lit * col.z
                    for (side in 0 until sides) {
                        val a0 = 6.2831853f * side / sides; val a1 = 6.2831853f * (side + 1) / sides
                        val x0 = cx + cos(a0) * prevR; val z0 = cz + sin(a0) * prevR
                        val x1 = cx + cos(a1) * prevR; val z1 = cz + sin(a1) * prevR
                        val x2 = cx + cos(a0) * nr; val z2 = cz + sin(a0) * nr
                        val x3 = cx + cos(a1) * nr; val z3 = cz + sin(a1) * nr
                        mesh.tri8(x0, prevY, z0, u0, v0, x1, prevY, z1, u1, v0, x3, ny, z3, u1, v1, cr, cg, cb)
                        mesh.tri8(x0, prevY, z0, u0, v0, x3, ny, z3, u1, v1, x2, ny, z2, u0, v1, cr, cg, cb)
                    }
                    prevR = nr; prevY = ny
                }
                val fr = 0.16f
                faceC(cx - fr, cz - fr, cx + fr, cz - fr, prevY, prevY + 0.65f, 0f, -1f, 0f, kGold, lightTop, goldCol)
                faceC(cx + fr, cz - fr, cx + fr, cz + fr, prevY, prevY + 0.65f, 1f, 0f, 0f, kGold, lightTop, goldCol)
                faceC(cx + fr, cz + fr, cx - fr, cz + fr, prevY, prevY + 0.65f, 0f, 1f, 0f, kGold, lightTop, goldCol)
                faceC(cx - fr, cz + fr, cx - fr, cz - fr, prevY, prevY + 0.65f, -1f, 0f, 0f, kGold, lightTop, goldCol)
                cap(cx - fr, cz - fr, cx + fr, cz + fr, prevY + 0.65f, kGold, lightTop, goldCol)
            }

            if (hasPitchedRoof) {
                val form = if (hmRoofForm >= 0) hmRoofForm else 0
                if (geoHouse && form == 4) {
                    // Mansard: steep lower skirt + upper hip cap
                    val lowerH = roofBaseRidgeH * 0.62f
                    val upperY = height + lowerH
                    emitRoofFrustum(1f, height, 0.70f, upperY, roofTileId, roofEaveDist, hasGoldEave, roofBaseCol)
                    val capHalf = max(0.15f, abs(roofSpanX - roofSpanZ) * 0.21f)
                    val capRidge = upperY + roofBaseRidgeH * 0.72f
                    emitRoofShell(0.70f, upperY, capRidge, capHalf, roofTileId, 0.08f, false, roofBaseCol)
                    ridgeTopY = capRidge
                    ridgeHalfOut = capHalf
                    ridgeAlongXOut = roofAlongX
                } else if (geoHouse && form == 6) {
                    // Stepped Khmer tiered roof
                    val rise = roofBaseRidgeH * 1.30f
                    val y0 = height
                    emitRoofFrustum(1f, y0, 0.82f, y0 + rise * 0.34f, roofTileId, roofEaveDist, true, roofBaseCol)
                    emitRoofFrustum(0.82f, y0 + rise * 0.34f, 0.60f, y0 + rise * 0.64f, roofTileId, 0.05f, true, roofBaseCol)
                    emitRoofShell(0.60f, y0 + rise * 0.64f, y0 + rise, 0f, roofTileId, 0.05f, true, roofBaseCol)
                    ridgeTopY = y0 + rise
                    ridgeHalfOut = 0f
                    ridgeAlongXOut = roofAlongX
                } else if (geoHouse && form == 7) {
                    // Mono-pitch shed roof
                    emitShedRoof(roofBaseCol, roofTileId)
                } else {
                    val ridgeH = if (geoHouse && form == 1) roofBaseRidgeH * 1.15f else roofBaseRidgeH
                    val ridgeHalf = when {
                        !geoHouse -> if (b.roofShape == "pyramidal" || b.roofShape == "dome") 0f else max(0f, abs(roofSpanX - roofSpanZ) * (0.28f + hFrac(bh2, 12) * 0.24f))
                        form == 1 -> 0f
                        form == 2 -> roofSpanAlong * 0.40f
                        form == 5 -> abs(roofSpanX - roofSpanZ) * 0.34f
                        else -> max(roofSpanAcross * 0.14f, abs(roofSpanX - roofSpanZ) * 0.46f) // hip
                    }
                    val yRidge = height + ridgeH
                    emitRoofShell(1f, roofEaveY, yRidge, ridgeHalf, roofTileId, roofEaveDist, hasGoldEave, roofBaseCol)
                    ridgeTopY = yRidge
                    ridgeHalfOut = ridgeHalf
                    ridgeAlongXOut = roofAlongX
                    if (geoHouse && form == 5) {
                        // Perpendicular cross-gable wing
                        if (roofAlongX) {
                            emitCrossWing(cxs + roofSpanX * 0.20f, czs, roofSpanZ * 0.34f, roofSpanAlong * 0.22f, true, height + ridgeH * 0.08f, height + ridgeH + 0.38f, roofTileId, roofBaseCol)
                        } else {
                            emitCrossWing(cxs, czs + roofSpanZ * 0.20f, roofSpanAlong * 0.22f, roofSpanX * 0.34f, false, height + ridgeH * 0.08f, height + ridgeH + 0.38f, roofTileId, roofBaseCol)
                        }
                    }
                }
                // Khmer roof finials (chofah) on the ridge of catalogue houses
                if (hasFinials && ridgeTopY > 0f) {
                    val finCol = V3(0.96f, 0.78f, 0.24f)
                    fun addRidgeFinial(fx: Float, fz: Float, h: Float, baseY: Float) {
                        val fh2 = 0.085f
                        faceC(fx - fh2, fz - fh2, fx + fh2, fz - fh2, baseY, baseY + h, 0f, -1f, 0f, kTrim, lightTop, finCol)
                        faceC(fx + fh2, fz - fh2, fx + fh2, fz + fh2, baseY, baseY + h, 1f, 0f, 0f, kTrim, lightTop, finCol)
                        faceC(fx + fh2, fz + fh2, fx - fh2, fz + fh2, baseY, baseY + h, 0f, 1f, 0f, kTrim, lightTop, finCol)
                        faceC(fx - fh2, fz + fh2, fx - fh2, fz - fh2, baseY, baseY + h, -1f, 0f, 0f, kTrim, lightTop, finCol)
                        cap(fx - fh2, fz - fh2, fx + fh2, fz + fh2, baseY + h, kTrim, lightTop, finCol)
                    }
                    if (ridgeAlongXOut) {
                        if (ridgeHalfOut > 0.30f) {
                            addRidgeFinial(cxs - ridgeHalfOut + 0.12f, czs, 0.62f, ridgeTopY)
                            addRidgeFinial(cxs + ridgeHalfOut - 0.12f, czs, 0.62f, ridgeTopY)
                        } else addRidgeFinial(cxs, czs, 0.95f, ridgeTopY)
                    } else {
                        if (ridgeHalfOut > 0.30f) {
                            addRidgeFinial(cxs, czs - ridgeHalfOut + 0.12f, 0.62f, ridgeTopY)
                            addRidgeFinial(cxs, czs + ridgeHalfOut - 0.12f, 0.62f, ridgeTopY)
                        } else addRidgeFinial(cxs, czs, 0.95f, ridgeTopY)
                    }
                }
            } else if (!isTemple) {
                triangulate(px, pz, idxScratch, tris)
                tileUV(kRoofFlat)
                val ru0 = uvTmp[0]; val rv0 = uvTmp[1]; val ru1 = uvTmp[2]; val rv1 = uvTmp[3]
                val spanX = max(4f, maxBx - minBx)
                val spanZ = max(4f, maxBz - minBz)
                val du = ru1 - ru0
                val dv = rv1 - rv0
                var t = 0
                while (t + 2 < tris.size) {
                    for (c in 0 until 3) {
                        val i = tris.data[t + c]
                        val vx = px.data[i]; val vz = pz.data[i]
                        val ux = clampf((vx - minBx) / spanX, 0f, 1f)
                        val vzN = clampf((vz - minBz) / spanZ, 0f, 1f)
                        mesh.push8(
                            vx, height, vz,
                            ru0 + ux * du, rv0 + vzN * dv,
                            lightTop * finalRoofCol.x, lightTop * finalRoofCol.y, lightTop * finalRoofCol.z
                        )
                    }
                    t += 3
                }
            }

            fun addBox3(ox: Float, oz: Float, bw: Float, bd: Float, y0: Float, y1: Float, t: Int, col: V3) {
                val x0 = ox - bw * 0.5f; val x1 = ox + bw * 0.5f
                val z0 = oz - bd * 0.5f; val z1 = oz + bd * 0.5f
                faceC(x0, z0, x1, z0, y0, y1, 0f, -1f, 0f, t, baseLight * 0.92f, col)
                faceC(x1, z0, x1, z1, y0, y1, 1f, 0f, 0f, t, baseLight * 0.76f, col)
                faceC(x1, z1, x0, z1, y0, y1, 0f, 1f, 0f, t, baseLight * 1.02f, col)
                faceC(x0, z1, x0, z0, y0, y1, -1f, 0f, 0f, t, baseLight * 0.82f, col)
                cap(x0, z0, x1, z1, y1, t, lightTop, col)
            }

            // 3D model wall shape: corner tower with pyramidal cap
            if (geoHouse && hmWallForm == 2 && footprintArea >= 55f) {
                val tvx = px.data[0]; val tvz = pz.data[0]
                val inX = cxs - tvx; val inZ = czs - tvz
                val inLen = hypot(inX, inZ).coerceAtLeast(1f)
                val tx = tvx + inX / inLen * 0.66f; val tz = tvz + inZ / inLen * 0.66f
                val tw = 1.24f
                val tH = height + 1.0f
                addBox3(tx, tz, tw, tw, 0f, tH, kConcrete, wallCol)
                addBox3(tx, tz, tw + 0.22f, tw + 0.22f, tH, tH + 0.20f, kTrim, trimCol)
                val capH = if (hmRoofForm == 8) 1.15f else 0.85f
                val apexY = tH + 0.20f + capH
                val hs = tw * 0.55f
                tileUV(if (hmRoofForm == 8) kRoofTile else effectivePitchedRoofTile)
                val tu0 = uvTmp[0]; val tv0 = uvTmp[1]; val tu1 = uvTmp[2]; val tv1 = uvTmp[3]
                val cr = lightTop * roofCol.x; val cg = lightTop * roofCol.y; val cb = lightTop * roofCol.z
                mesh.tri8(tx - hs, tH + 0.20f, tz - hs, tu0, tv0, tx + hs, tH + 0.20f, tz - hs, tu1, tv0, tx, apexY, tz, tu1, tv1, cr, cg, cb)
                mesh.tri8(tx + hs, tH + 0.20f, tz - hs, tu0, tv0, tx + hs, tH + 0.20f, tz + hs, tu1, tv0, tx, apexY, tz, tu1, tv1, cr, cg, cb)
                mesh.tri8(tx + hs, tH + 0.20f, tz + hs, tu0, tv0, tx - hs, tH + 0.20f, tz + hs, tu1, tv0, tx, apexY, tz, tu1, tv1, cr, cg, cb)
                mesh.tri8(tx - hs, tH + 0.20f, tz + hs, tu0, tv0, tx - hs, tH + 0.20f, tz - hs, tu1, tv0, tx, apexY, tz, tu1, tv1, cr, cg, cb)
            }

            fun addAntenna(ax: Float, az: Float, baseY: Float, mastH: Float, style: Int) {
                val mastCol = V3(0.84f, 0.86f, 0.90f)
                val darkMetal = V3(0.28f, 0.31f, 0.36f)
                val redBeacon = V3(0.95f, 0.18f, 0.14f)
                val dishCol = V3(0.92f, 0.93f, 0.95f)
                val r = if (style == 0) 0.11f else 0.06f
                // Central vertical mast
                addBox3(ax, az, r * 2f, r * 2f, baseY, baseY + mastH, kMetal, mastCol)
                if (style == 0) {
                    // Telecom / TV tower with crossbars & aviation beacon tip
                    val tiers = if (mastH > 6f) 3 else 2
                    for (tr in 0 until tiers) {
                        val ty = baseY + mastH * (0.42f + tr * 0.22f)
                        val span = (1.65f - tr * 0.38f) * (if (mastH > 6f) 1.25f else 0.85f)
                        addBox3(ax, az, span, 0.10f, ty, ty + 0.10f, kMetal, mastCol)
                        addBox3(ax, az, 0.10f, span, ty, ty + 0.10f, kMetal, mastCol)
                        // Small vertical dipole tips at crossbar ends
                        addBox3(ax - span * 0.45f, az, 0.06f, 0.06f, ty - 0.18f, ty + 0.34f, kMetal, darkMetal)
                        addBox3(ax + span * 0.45f, az, 0.06f, 0.06f, ty - 0.18f, ty + 0.34f, kMetal, darkMetal)
                    }
                    // Red aviation beacon light at top
                    addBox3(ax, az, 0.28f, 0.28f, baseY + mastH, baseY + mastH + 0.28f, kGold, redBeacon)
                } else if (style == 1) {
                    // Classic Phnom Penh rooftop TV Yagi antenna
                    val yTop = baseY + mastH * 0.88f
                    addBox3(ax, az, 1.35f, 0.06f, yTop, yTop + 0.06f, kMetal, mastCol)
                    for (dIdx in -1..1) {
                        val dx = dIdx * 0.42f
                        addBox3(ax + dx, az, 0.05f, 0.85f - abs(dIdx) * 0.16f, yTop - 0.02f, yTop + 0.08f, kMetal, darkMetal)
                    }
                } else {
                    // Satellite dish on base mount
                    val dy = baseY + mastH * 0.72f
                    addBox3(ax, az, 0.36f, 0.36f, baseY, baseY + 0.22f, kConcrete, darkMetal)
                    val dr = 0.58f
                    tileUV(kMetal)
                    val u0 = uvTmp[0]; val v0 = uvTmp[1]; val u1 = uvTmp[2]; val v1 = uvTmp[3]
                    val cr = lightTop * dishCol.x; val cg = lightTop * dishCol.y; val cb = lightTop * dishCol.z
                    mesh.tri8(ax - dr, dy, az - dr * 0.4f, u0, v0, ax + dr, dy, az - dr * 0.4f, u1, v0, ax + dr, dy + dr * 1.15f, az + dr * 0.6f, u1, v1, cr, cg, cb)
                    mesh.tri8(ax - dr, dy, az - dr * 0.4f, u0, v0, ax + dr, dy + dr * 1.15f, az + dr * 0.6f, u1, v1, ax - dr, dy + dr * 1.15f, az + dr * 0.6f, u0, v1, cr, cg, cb)
                }
            }

            // 1:1 Map-accurate Walkable Interior Room (floor, lit ceiling, interior walls, doorway reveals, counter)
            if (isEnterable) {
                ix.clear(); iz.clear()
                for (k in 0 until n) {
                    val prev = (k - 1 + n) % n
                    val next = (k + 1) % n
                    val xP = px.data[prev]; val zP = pz.data[prev]
                    val xK = px.data[k]; val zK = pz.data[k]
                    val xN = px.data[next]; val zN = pz.data[next]
                    var ex0 = xK - xP; var ez0 = zK - zP
                    val l0 = hypot(ex0, ez0).coerceAtLeast(0.01f)
                    ex0 /= l0; ez0 /= l0
                    var nx0 = -ez0; var nz0 = ex0
                    if (nx0 * ((xP + xK) * 0.5f - cxs) + nz0 * ((zP + zK) * 0.5f - czs) < 0f) { nx0 = -nx0; nz0 = -nz0 }

                    var ex1 = xN - xK; var ez1 = zN - zK
                    val l1 = hypot(ex1, ez1).coerceAtLeast(0.01f)
                    ex1 /= l1; ez1 /= l1
                    var nx1 = -ez1; var nz1 = ex1
                    if (nx1 * ((xK + xN) * 0.5f - cxs) + nz1 * ((zK + zN) * 0.5f - czs) < 0f) { nx1 = -nx1; nz1 = -nz1 }

                    var inx = -(nx0 + nx1); var inz = -(nz0 + nz1)
                    val inl = hypot(inx, inz)
                    if (inl > 0.05f) {
                        inx /= inl; inz /= inl
                    } else {
                        inx = -nx1; inz = -nz1
                    }
                    val dotN = max(0.45f, inx * (-nx1) + inz * (-nz1))
                    val offD = min(wallThick * 2.1f, wallThick / dotN)
                    ix.push(xK + inx * offD)
                    iz.push(zK + inz * offD)
                }

                val floorY = 0.04f
                val floorCol = V3(0.84f, 0.82f, 0.78f)
                val ceilCol = V3(0.96f, 0.96f, 0.95f)
                val intWallCol = V3(0.92f, 0.90f, 0.86f)
                val baseBoardCol = V3(0.32f, 0.30f, 0.28f)
                val spanXInt = max(3f, maxBx - minBx)
                val spanZInt = max(3f, maxBz - minBz)

                triangulate(ix, iz, idxScratch, tris)
                tileUV(kConcrete)
                val iu0 = uvTmp[0]; val iv0 = uvTmp[1]; val iu1 = uvTmp[2]; val iv1 = uvTmp[3]
                val idu = iu1 - iu0; val idv = iv1 - iv0
                var ti = 0
                while (ti + 2 < tris.size) {
                    val i0 = tris.data[ti]; val i1 = tris.data[ti + 1]; val i2 = tris.data[ti + 2]
                    // Floor (facing up) - zero-alloc direct push
                    val fx0 = ix.data[i0]; val fz0 = iz.data[i0]
                    val fx1 = ix.data[i1]; val fz1 = iz.data[i1]
                    val fx2 = ix.data[i2]; val fz2 = iz.data[i2]
                    val uA = iu0 + clampf((fx0 - minBx) / spanXInt, 0f, 1f) * idu
                    val vA = iv0 + clampf((fz0 - minBz) / spanZInt, 0f, 1f) * idv
                    val uB = iu0 + clampf((fx1 - minBx) / spanXInt, 0f, 1f) * idu
                    val vB = iv0 + clampf((fz1 - minBz) / spanZInt, 0f, 1f) * idv
                    val uC = iu0 + clampf((fx2 - minBx) / spanXInt, 0f, 1f) * idu
                    val vC = iv0 + clampf((fz2 - minBz) / spanZInt, 0f, 1f) * idv
                    mesh.tri8(
                        fx0, floorY, fz0, uA, vA,
                        fx1, floorY, fz1, uB, vB,
                        fx2, floorY, fz2, uC, vC,
                        0.92f * floorCol.x, 0.92f * floorCol.y, 0.92f * floorCol.z
                    )
                    // Ceiling (reversed winding facing down)
                    mesh.tri8(
                        fx0, ceilY, fz0, uA, vA,
                        fx2, ceilY, fz2, uC, vC,
                        fx1, ceilY, fz1, uB, vB,
                        0.95f * ceilCol.x, 0.95f * ceilCol.y, 0.95f * ceilCol.z
                    )
                    ti += 3
                }

                // Bright lobby ceiling light panel
                addBox3(cxs, czs, min(2.2f, spanXInt * 0.32f), min(1.6f, spanZInt * 0.32f), ceilY - 0.08f, ceilY, kGold, V3(1.0f, 0.97f, 0.88f))

                // Interior walls facing inward
                for (k in 0 until n) {
                    val k2 = (k + 1) % n
                    val ax0 = ix.data[k]; val az0 = iz.data[k]
                    val ax1 = ix.data[k2]; val az1 = iz.data[k2]
                    var ex = ax1 - ax0; var ez = az1 - az0
                    val elen = hypot(ex, ez)
                    if (elen < 0.2f) continue
                    ex /= elen; ez /= elen
                    var nx = -ez; var nz = ex
                    if (nx * ((ax0 + ax1) * 0.5f - cxs) + nz * ((az0 + az1) * 0.5f - czs) < 0f) { nx = -nx; nz = -nz }
                    val inx = -nx; val inz = -nz
                    val wLt = 0.84f
                    if (k == entEdge && elen >= 3.2f) {
                        val outerLen = hypot(px.data[k2] - px.data[k], pz.data[k2] - pz.data[k]).coerceAtLeast(4.0f)
                        val dT0 = clampf((0.5f * outerLen - doorHalfW) / outerLen, 0.05f, 0.48f)
                        val dT1 = clampf((0.5f * outerLen + doorHalfW) / outerLen, 0.52f, 0.95f)
                        val ixD0 = ax0 + (ax1 - ax0) * dT0; val izD0 = az0 + (az1 - az0) * dT0
                        val ixD1 = ax0 + (ax1 - ax0) * dT1; val izD1 = az0 + (az1 - az0) * dT1
                        // Left & right interior walls around doorway
                        faceC(ixD0, izD0, ax0, az0, floorY, floorY + 0.16f, inx, inz, 0f, kTrim, wLt, baseBoardCol)
                        faceC(ixD0, izD0, ax0, az0, floorY + 0.16f, ceilY, inx, inz, 0f, kConcrete, wLt, intWallCol)
                        faceC(ax1, az1, ixD1, izD1, floorY, floorY + 0.16f, inx, inz, 0f, kTrim, wLt, baseBoardCol)
                        faceC(ax1, az1, ixD1, izD1, floorY + 0.16f, ceilY, inx, inz, 0f, kConcrete, wLt, intWallCol)
                        // Interior header above doorway
                        if (ceilY > doorH) {
                            faceC(ixD1, izD1, ixD0, izD0, doorH, ceilY, inx, inz, 0f, kConcrete, wLt, intWallCol)
                        }
                        // Doorway reveal faces connecting outer edge to inner edge
                        val oxD0 = px.data[k] + (px.data[k2] - px.data[k]) * dT0; val ozD0 = pz.data[k] + (pz.data[k2] - pz.data[k]) * dT0
                        val oxD1 = px.data[k] + (px.data[k2] - px.data[k]) * dT1; val ozD1 = pz.data[k] + (pz.data[k2] - pz.data[k]) * dT1
                        faceC(oxD0, ozD0, ixD0, izD0, 0f, doorH, ex, ez, 0f, kTrim, 0.88f, trimCol)
                        faceC(ixD1, izD1, oxD1, ozD1, 0f, doorH, -ex, -ez, 0f, kTrim, 0.88f, trimCol)
                    } else {
                        faceC(ax1, az1, ax0, az0, floorY, floorY + 0.16f, inx, inz, 0f, kTrim, wLt, baseBoardCol)
                        faceC(ax1, az1, ax0, az0, floorY + 0.16f, ceilY, inx, inz, 0f, kConcrete, wLt, intWallCol)
                    }
                }

                // Interior reception counter / table on larger buildings
                if (entTmp.minSpan >= 6.0f && footprintArea >= 60f) {
                    val deskX = cxs - entTmp.nx * 1.15f
                    val deskZ = czs - entTmp.nz * 1.15f
                    addBox3(deskX, deskZ, 1.85f, 0.85f, floorY, floorY + 0.92f, kConcrete, V3(0.45f, 0.28f, 0.16f))
                    addBox3(deskX, deskZ, 1.95f, 0.95f, floorY + 0.92f, floorY + 1.02f, kTrim, V3(0.94f, 0.94f, 0.92f))
                }
            }

            // 3D model roof shape: dome roof on flat-roof catalogue houses
            if (geoHouse && houseModel.roofForm == 8) {
                val dSpanX = max(2.5f, maxBx - minBx)
                val dSpanZ = max(2.5f, maxBz - minBz)
                val domeRad = clampf(min(dSpanX, dSpanZ) * 0.32f, 1.1f, 2.8f)
                emitDome(cxs, czs, domeRad, height + 0.25f, clampf(domeRad * 1.45f, 1.6f, 4.2f), 10, kRoofTile, roofCol)
            }

            // Flat parapet houses with finial ornament get a gold roof spire
            if (geoHouse && houseModel.roofForm == 3 && hasFinials) {
                addBox3(cxs, czs, 0.24f, 0.24f, height + 0.30f, height + 1.35f, kTrim, goldCol)
            }

            // Add rooftop crown, structures & antennas so buildings are never plain flat boxes
            if (!isTemple && !hasPitchedRoof && height > 4.5f) {
                val spanX = max(2.5f, maxBx - minBx)
                val spanZ = max(2.5f, maxBz - minBz)
                val safeR = min(spanX, spanZ) * 0.26f
                val propOffX = (hFrac(bh2, 18) - 0.5f) * min(2.6f, safeR)
                val propOffZ = (hFrac(bh2, 26) - 0.5f) * min(2.6f, safeR)
                var roofTopY = height

                // 1. Stepped architectural setback crown on taller buildings (breaks up boxy silhouette)
                if (isHighRise || isCommercialMid || (height > 11.5f && footprintArea > 90f && (bh and 1L) == 0L)) {
                    val crownH = if (isHighRise) 2.2f + hFrac(bh, 14) * 2.0f else 1.15f + hFrac(bh, 14) * 0.9f
                    val inset = 0.78f
                    for (k in 0 until n) {
                        val k2 = (k + 1) % n
                        val ax0 = cxs + (px.data[k] - cxs) * inset
                        val az0 = czs + (pz.data[k] - czs) * inset
                        val ax1 = cxs + (px.data[k2] - cxs) * inset
                        val az1 = czs + (pz.data[k2] - czs) * inset
                        var ex = ax1 - ax0; var ez = az1 - az0
                        val elen = hypot(ex, ez)
                        if (elen < 0.25f) continue
                        ex /= elen; ez /= elen
                        var nx = -ez; var nz = ex
                        if (nx * (ax0 - cxs) + nz * (az0 - czs) < 0f) { nx = -nx; nz = -nz }
                        val ndl = max(0f, nx * SUN_DIR.x + nz * SUN_DIR.z)
                        val lt = (0.64f + 0.36f * ndl) * shadeBase
                        val crownTile = if (isHighRise) kGlass else kTrim
                        face(ax0, az0, ax1, az1, height, height + crownH, nx, nz, 0f, crownTile, lt)
                        ledge(ax0, az0, ax1, az1, height + crownH, nx, nz, 0.22f, kTrim, lightTop)
                    }
                    // Cap the setback crown
                    triangulate(px, pz, idxScratch, tris)
                    tileUV(kRoofFlat)
                    val ru0 = uvTmp[0]; val rv0 = uvTmp[1]; val ru1 = uvTmp[2]; val rv1 = uvTmp[3]
                    var t = 0
                    while (t + 2 < tris.size) {
                        for (c in 0 until 3) {
                            val i = tris.data[t + c]
                            val vx = cxs + (px.data[i] - cxs) * inset
                            val vz = czs + (pz.data[i] - czs) * inset
                            mesh.push8(vx, height + crownH, vz, (ru0 + ru1) * 0.5f, (rv0 + rv1) * 0.5f, lightTop * roofCol.x, lightTop * roofCol.y, lightTop * roofCol.z)
                        }
                        t += 3
                    }
                    roofTopY = height + crownH
                }

                // 2. Staircase / elevator penthouse or rooftop pergola
                val structKind = ((bh2 ushr 12) % 4L).toInt()
                val ox = cxs + propOffX; val oz = czs + propOffZ
                if (isHighRise || structKind == 0 || (height > 10f && footprintArea > 75f)) {
                    val bw = if (isHighRise) clampf(spanX * 0.38f, 2.8f, 6.2f) else clampf(spanX * 0.32f, 1.8f, 3.4f)
                    val bd = if (isHighRise) clampf(spanZ * 0.38f, 2.4f, 5.4f) else clampf(spanZ * 0.32f, 1.6f, 3.0f)
                    val bhBox = if (isHighRise) 2.2f + hFrac(bh, 36) * 1.8f else 1.55f + hFrac(bh, 36) * 0.75f
                    val phCol = if (isHighRise) tintJitter(V3(0.76f, 0.78f, 0.82f), bh2, 0.05f, 0.10f) else wallCol
                    addBox3(ox, oz, bw, bd, roofTopY, roofTopY + bhBox, kConcrete, phCol)
                    // Overhanging penthouse cap
                    addBox3(ox, oz, bw + 0.36f, bd + 0.36f, roofTopY + bhBox, roofTopY + bhBox + 0.18f, kTrim, trimCol)
                    // Telecom / TV antenna mounted on penthouse
                } else if (structKind == 1 && footprintArea > 55f) {
                    // Rooftop shade pergola (4 posts + canopy) + TV antenna
                    val pw = clampf(spanX * 0.42f, 2.0f, 3.8f)
                    val pd = clampf(spanZ * 0.42f, 1.8f, 3.4f)
                    val ph = 2.05f
                    val postCol = trimCol
                    val canCol = roofCol
                    for (sx in -1..1 step 2) {
                        for (sz in -1..1 step 2) {
                            addBox3(ox + sx * (pw * 0.44f), oz + sz * (pd * 0.44f), 0.16f, 0.16f, roofTopY, roofTopY + ph, kConcrete, postCol)
                        }
                    }
                    addBox3(ox, oz, pw + 0.25f, pd + 0.25f, roofTopY + ph, roofTopY + ph + 0.18f, kRoofZinc, canCol)
                }

                // 3. Secondary rooftop details: elevated water tank on steel frame + AC chillers / solar
                val secX = cxs - propOffX * 0.85f + (if (abs(propOffX) < 0.4f) min(1.5f, safeR) else 0f)
                val secZ = czs - propOffZ * 0.85f
                if ((bh2 and 1L) == 0L || structKind == 2) {
                    // Iconic Phnom Penh stainless/blue water tank on 4-leg steel stand
                    val r = 0.56f + hFrac(bh, 4) * 0.24f
                    val standH = 0.75f
                    val th = 1.25f + hFrac(bh, 12) * 0.45f
                    val standCol = V3(0.32f, 0.35f, 0.40f)
                    val tankCol = if ((bh2 and 2L) == 0L) V3(0.86f, 0.89f, 0.92f) else V3(0.18f, 0.46f, 0.78f)
                    for (lx in -1..1 step 2) {
                        for (lz in -1..1 step 2) {
                            addBox3(secX + lx * r * 0.6f, secZ + lz * r * 0.6f, 0.10f, 0.10f, roofTopY, roofTopY + standH, kMetal, standCol)
                        }
                    }
                    addBox3(secX, secZ, r * 1.6f, r * 1.6f, roofTopY + standH, roofTopY + standH + 0.08f, kMetal, standCol)
                    val sidesCnt = 8
                    val ty0 = roofTopY + standH + 0.08f
                    for (i in 0 until sidesCnt) {
                        val a0 = 6.2831853f * i / sidesCnt
                        val a1 = 6.2831853f * (i + 1) / sidesCnt
                        val am = (a0 + a1) * 0.5f
                        faceC(secX + cos(a0) * r, secZ + sin(a0) * r, secX + cos(a1) * r, secZ + sin(a1) * r, ty0, ty0 + th, cos(am), sin(am), 0f, kMetal, lightTop * 0.95f, tankCol)
                    }
                    tileUV(kMetal)
                    val au = (uvTmp[0] + uvTmp[2]) * 0.5f; val av = (uvTmp[1] + uvTmp[3]) * 0.5f
                    for (i in 0 until sidesCnt) {
                        val a0 = 6.2831853f * i / sidesCnt
                        val a1 = 6.2831853f * (i + 1) / sidesCnt
                        mesh.tri8(
                            secX, ty0 + th, secZ, au, av,
                            secX + cos(a0) * r, ty0 + th, secZ + sin(a0) * r, au, av,
                            secX + cos(a1) * r, ty0 + th, secZ + sin(a1) * r, au, av,
                            lightTop * tankCol.x, lightTop * tankCol.y, lightTop * tankCol.z
                        )
                    }
                } else if (footprintArea > 65f) {
                    // Twin rooftop HVAC units
                    val acCol = V3(0.84f, 0.86f, 0.88f)
                    addBox3(secX - 0.58f, secZ, 0.82f, 0.64f, roofTopY, roofTopY + 0.72f, kMetal, acCol)
                    addBox3(secX + 0.58f, secZ, 0.82f, 0.64f, roofTopY, roofTopY + 0.72f, kMetal, acCol)
                }

                // 4. Angled solar panels on larger roofs
                if (footprintArea > 110f && ((bh2 ushr 5) and 1L) == 0L) {
                    val solCol = V3(0.14f, 0.26f, 0.46f)
                    val sx = cxs + (if (propOffX > 0f) -1.2f else 1.2f)
                    val sz = czs + (if (propOffZ > 0f) -1.0f else 1.0f)
                    val x0 = sx - 1.1f; val x1 = sx + 1.1f
                    val z0 = sz - 0.7f; val z1 = sz + 0.7f
                    tileUV(kGlass)
                    val u0 = uvTmp[0]; val v0 = uvTmp[1]; val u1 = uvTmp[2]; val v1 = uvTmp[3]
                    val r = lightTop * solCol.x; val g = lightTop * solCol.y; val bl = lightTop * solCol.z
                    mesh.tri8(x0, roofTopY + 0.15f, z0, u0, v0, x1, roofTopY + 0.15f, z0, u1, v0, x1, roofTopY + 0.62f, z1, u1, v1, r, g, bl)
                    mesh.tri8(x0, roofTopY + 0.15f, z0, u0, v0, x1, roofTopY + 0.62f, z1, u1, v1, x0, roofTopY + 0.62f, z1, u0, v1, r, g, bl)
                }
            } else if (hasPitchedRoof && !isTemple && footprintArea > 50f) {
                // Add rooftop ridge ornament / TV antenna on pitched-roof villas & houses
                val spanX = max(1f, maxBx - minBx)
                val spanZ = max(1f, maxBz - minBz)
                if (!geoHouse) {
                    val pitchFactor = 0.18f + hFrac(bh, 48) * 0.18f
                    val ridgeH = clampf(min(spanX, spanZ) * pitchFactor, 1.15f, 3.85f)
                    val ridgeY = height + ridgeH
                    addBox3(cxs, czs, if (spanX >= spanZ) min(spanX * 0.55f, 4.2f) else 0.28f, if (spanX >= spanZ) 0.28f else min(spanZ * 0.55f, 4.2f), ridgeY - 0.04f, ridgeY + 0.20f, kTrim, trimCol)
                } else if (ridgeTopY > 0f && !hasFinials) {
                    val rHalf = max(ridgeHalfOut, 0.2f)
                    val capLen = min(2.0f * rHalf, 4.4f)
                    if (ridgeAlongXOut) {
                        addBox3(cxs, czs, capLen, 0.24f, ridgeTopY - 0.04f, ridgeTopY + 0.16f, kTrim, trimCol)
                    } else {
                        addBox3(cxs, czs, 0.24f, capLen, ridgeTopY - 0.04f, ridgeTopY + 0.16f, kTrim, trimCol)
                    }
                }
            }

            if (isTemple) {
                var yy = height
                var kx = 1f
                for (tier in 0 until 3) {
                    val th = 1.9f
                    val over = 0.85f - tier * 0.15f
                    for (k in 0 until n) {
                        val k2 = (k + 1) % n
                        val ax0 = cxs + (px.data[k] - cxs) * kx
                        val az0 = czs + (pz.data[k] - czs) * kx
                        val ax1 = cxs + (px.data[k2] - cxs) * kx
                        val az1 = czs + (pz.data[k2] - czs) * kx
                        var ex = ax1 - ax0; var ez = az1 - az0
                        val len = hypot(ex, ez)
                        if (len < 0.3f) continue
                        ex /= len; ez /= len
                        var nx = -ez; var nz = ex
                        if (nx * (ax0 - cxs) + nz * (az0 - czs) < 0f) {
                            nx = -nx; nz = -nz
                        }
                        val ndl = max(0f, nx * SUN_DIR.x + nz * SUN_DIR.z)
                        val lt = (0.62f + 0.38f * ndl) * shadeBase
                        face(ax0, az0, ax1, az1, yy, yy + th, nx, nz, over, kGold, lt)
                        ledge(ax0, az0, ax1, az1, yy + th, nx, nz, over, kGold, lightTop)
                    }
                    yy += th
                    kx *= 0.80f
                }
                val sr = 0.9f
                for (i in 0 until 4) {
                    val a0 = 1.5707963f * i; val a1 = 1.5707963f * (i + 1)
                    val am = (a0 + a1) * 0.5f
                    face(cxs + cos(a0) * sr, czs + sin(a0) * sr, cxs + cos(a1) * sr, czs + sin(a1) * sr, yy, yy + 4.5f, cos(am), sin(am), 0f, kGold, lightTop)
                }
            }
            val bBaseY = map.terrainY(cxs, czs)
            if (bBaseY != 0f) {
                var vi = bMeshStart
                val arr = mesh.data
                while (vi + 1 < mesh.size) {
                    arr[vi + 1] += bBaseY
                    vi += 8
                }
            }
            count++
        }
        return count
    }
}
