package com.phnompenh.drive.engine

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Minimal GLB (binary glTF 2.0) reader for static meshes.
 *
 * Supported: JSON + BIN chunks, accessors (strided, normalized ints), node hierarchy
 * (matrix or TRS), TRIANGLES / TRIANGLE_STRIP / TRIANGLE_FAN primitives, POSITION,
 * NORMAL, TEXCOORD_0, COLOR_0, pbrMetallicRoughness factors, base-color texture
 * (embedded image), emissive factor, alpha mode.
 *
 * Not supported (reported in [GlbModel.warnings]): Draco / meshopt compression,
 * sparse accessors, external or data-URI buffers, skinning and animation (the mesh is
 * used in its bind pose).
 */

internal object MiniJson {
    fun parse(text: String): Any? {
        val p = Parser(text)
        val v = p.value()
        p.ws()
        if (p.pos != text.length) throw IllegalArgumentException("Trailing JSON data at ${p.pos}")
        return v
    }

    private class Parser(val s: String) {
        var pos = 0

        fun ws() {
            while (pos < s.length && s[pos].isWhitespace()) pos++
        }

        fun cur(): Char {
            if (pos >= s.length) throw IllegalArgumentException("Unexpected end of JSON")
            return s[pos]
        }

        fun value(): Any? {
            ws()
            val c = cur()
            return when {
                c == '{' -> obj()
                c == '[' -> arr()
                c == '"' -> str()
                c == 't' -> lit("true", true)
                c == 'f' -> lit("false", false)
                c == 'n' -> lit("null", null)
                c == '-' || c.isDigit() -> num()
                else -> throw IllegalArgumentException("Bad JSON character '$c' at $pos")
            }
        }

        fun lit(word: String, v: Any?): Any? {
            if (!s.startsWith(word, pos)) throw IllegalArgumentException("Bad JSON literal at $pos")
            pos += word.length
            return v
        }

        fun num(): Double {
            val start = pos
            while (pos < s.length && "+-0123456789.eE".indexOf(s[pos]) >= 0) pos++
            return s.substring(start, pos).toDouble()
        }

        fun str(): String {
            if (cur() != '"') throw IllegalArgumentException("Expected string at $pos")
            pos++
            val sb = StringBuilder()
            while (true) {
                val c = cur()
                pos++
                if (c == '"') return sb.toString()
                if (c != '\\') {
                    sb.append(c)
                    continue
                }
                val e = cur()
                pos++
                when (e) {
                    '"' -> sb.append('"')
                    '\\' -> sb.append('\\')
                    '/' -> sb.append('/')
                    'b' -> sb.append('\b')
                    'f' -> sb.append('\u000C')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    'u' -> {
                        if (pos + 4 > s.length) throw IllegalArgumentException("Bad \\u escape at $pos")
                        sb.append(s.substring(pos, pos + 4).toInt(16).toChar())
                        pos += 4
                    }
                    else -> throw IllegalArgumentException("Bad escape '\\$e' at $pos")
                }
            }
        }

        fun arr(): List<Any?> {
            val out = ArrayList<Any?>()
            pos++ // [
            ws()
            if (cur() == ']') {
                pos++
                return out
            }
            while (true) {
                out.add(value())
                ws()
                val c = cur()
                pos++
                if (c == ']') return out
                if (c != ',') throw IllegalArgumentException("Expected ',' or ']' at ${pos - 1}")
            }
        }

        fun obj(): Map<String, Any?> {
            val out = LinkedHashMap<String, Any?>()
            pos++ // {
            ws()
            if (cur() == '}') {
                pos++
                return out
            }
            while (true) {
                ws()
                val k = str()
                ws()
                if (cur() != ':') throw IllegalArgumentException("Expected ':' at $pos")
                pos++
                out[k] = value()
                ws()
                val c = cur()
                pos++
                if (c == '}') return out
                if (c != ',') throw IllegalArgumentException("Expected ',' or '}' at ${pos - 1}")
            }
        }
    }
}

@Suppress("UNCHECKED_CAST")
internal fun Any?.asObj(): Map<String, Any?>? = this as? Map<String, Any?>

@Suppress("UNCHECKED_CAST")
internal fun Any?.asArr(): List<Any?>? = this as? List<Any?>

internal fun Map<String, Any?>.intOr(key: String, def: Int): Int = (this[key] as? Double)?.toInt() ?: def
internal fun Map<String, Any?>.floatOr(key: String, def: Float): Float = (this[key] as? Double)?.toFloat() ?: def
internal fun Map<String, Any?>.strOr(key: String, def: String): String = (this[key] as? String) ?: def

class GlbMaterial(
    @JvmField val baseColor: FloatArray,   // linear RGBA
    @JvmField val metallic: Float,
    @JvmField val roughness: Float,
    @JvmField val emissive: FloatArray,    // linear RGB
    @JvmField val imageIndex: Int,         // index into GlbModel.images, -1 = untextured
    @JvmField val alphaMode: String,       // OPAQUE, MASK or BLEND
    @JvmField val alphaCutoff: Float,
    @JvmField val normalImageIndex: Int = -1,
    @JvmField val metallicRoughnessImageIndex: Int = -1,
    @JvmField val occlusionImageIndex: Int = -1,
    @JvmField val emissiveImageIndex: Int = -1,
    @JvmField val normalScale: Float = 1f,
    @JvmField val occlusionStrength: Float = 1f
)

class GlbPart(
    @JvmField val positions: FloatArray,   // xyz per vertex, node transform already applied
    @JvmField val normals: FloatArray,     // xyz per vertex
    @JvmField val uvs: FloatArray,         // uv per vertex (zeros when the file has none)
    @JvmField val colors: FloatArray?,     // rgba per vertex or null
    @JvmField val indices: IntArray,       // triangle list
    @JvmField val material: GlbMaterial
) {
    val vertexCount: Int get() = positions.size / 3
}

class GlbModel(
    @JvmField val parts: List<GlbPart>,
    @JvmField val images: List<ByteArray?>,
    @JvmField val warnings: List<String>
) {
    @JvmField val boundsMin = floatArrayOf(0f, 0f, 0f)
    @JvmField val boundsMax = floatArrayOf(0f, 0f, 0f)

    init {
        var first = true
        for (p in parts) {
            val a = p.positions
            var i = 0
            while (i + 2 < a.size) {
                for (k in 0 until 3) {
                    val v = a[i + k]
                    if (first) {
                        boundsMin[k] = v
                        boundsMax[k] = v
                    } else {
                        if (v < boundsMin[k]) boundsMin[k] = v
                        if (v > boundsMax[k]) boundsMax[k] = v
                    }
                }
                first = false
                i += 3
            }
        }
    }

    fun isEmpty(): Boolean = parts.isEmpty()
}

object GlbParser {
    private const val MAGIC = 0x46546C67
    private const val CHUNK_JSON = 0x4E4F534A
    private const val CHUNK_BIN = 0x004E4942

    private class Mat(val m: FloatArray) {
        fun mul(b: Mat): Mat {
            val r = FloatArray(16)
            for (c in 0 until 4) {
                for (row in 0 until 4) {
                    var s = 0f
                    for (k in 0 until 4) s += m[k * 4 + row] * b.m[c * 4 + k]
                    r[c * 4 + row] = s
                }
            }
            return Mat(r)
        }

        fun det3(): Float =
            m[0] * (m[5] * m[10] - m[9] * m[6]) -
                m[4] * (m[1] * m[10] - m[9] * m[2]) +
                m[8] * (m[1] * m[6] - m[5] * m[2])
    }

    private fun identity(): Mat {
        val a = FloatArray(16)
        a[0] = 1f; a[5] = 1f; a[10] = 1f; a[15] = 1f
        return Mat(a)
    }

    private fun localMatrix(node: Map<String, Any?>): Mat {
        val mat = node["matrix"].asArr()
        if (mat != null && mat.size == 16) {
            val a = FloatArray(16)
            for (i in 0 until 16) a[i] = ((mat[i] as? Double) ?: 0.0).toFloat()
            return Mat(a)
        }
        var tx = 0f; var ty = 0f; var tz = 0f
        val tArr = node["translation"].asArr()
        if (tArr != null && tArr.size == 3) {
            tx = ((tArr[0] as? Double) ?: 0.0).toFloat()
            ty = ((tArr[1] as? Double) ?: 0.0).toFloat()
            tz = ((tArr[2] as? Double) ?: 0.0).toFloat()
        }
        var qx = 0f; var qy = 0f; var qz = 0f; var qw = 1f
        val rArr = node["rotation"].asArr()
        if (rArr != null && rArr.size == 4) {
            qx = ((rArr[0] as? Double) ?: 0.0).toFloat()
            qy = ((rArr[1] as? Double) ?: 0.0).toFloat()
            qz = ((rArr[2] as? Double) ?: 0.0).toFloat()
            qw = ((rArr[3] as? Double) ?: 1.0).toFloat()
        }
        var sx = 1f; var sy = 1f; var sz = 1f
        val sArr = node["scale"].asArr()
        if (sArr != null && sArr.size == 3) {
            sx = ((sArr[0] as? Double) ?: 1.0).toFloat()
            sy = ((sArr[1] as? Double) ?: 1.0).toFloat()
            sz = ((sArr[2] as? Double) ?: 1.0).toFloat()
        }
        val ql = sqrt(qx * qx + qy * qy + qz * qz + qw * qw)
        if (ql > 1e-8f) {
            qx /= ql; qy /= ql; qz /= ql; qw /= ql
        } else {
            qx = 0f; qy = 0f; qz = 0f; qw = 1f
        }
        val r00 = 1f - 2f * (qy * qy + qz * qz)
        val r01 = 2f * (qx * qy - qz * qw)
        val r02 = 2f * (qx * qz + qy * qw)
        val r10 = 2f * (qx * qy + qz * qw)
        val r11 = 1f - 2f * (qx * qx + qz * qz)
        val r12 = 2f * (qy * qz - qx * qw)
        val r20 = 2f * (qx * qz - qy * qw)
        val r21 = 2f * (qy * qz + qx * qw)
        val r22 = 1f - 2f * (qx * qx + qy * qy)
        val a = FloatArray(16)
        a[0] = r00 * sx; a[1] = r10 * sx; a[2] = r20 * sx
        a[4] = r01 * sy; a[5] = r11 * sy; a[6] = r21 * sy
        a[8] = r02 * sz; a[9] = r12 * sz; a[10] = r22 * sz
        a[12] = tx; a[13] = ty; a[14] = tz; a[15] = 1f
        return Mat(a)
    }

    private class AccessorData(val values: FloatArray, val count: Int, val comps: Int)

    private class Ctx(
        val json: Map<String, Any?>,
        val bin: ByteBuffer?,
        val warnings: MutableList<String>
    ) {
        val accessors = json["accessors"].asArr() ?: emptyList()
        val views = json["bufferViews"].asArr() ?: emptyList()
        val materials = json["materials"].asArr() ?: emptyList()
        val meshes = json["meshes"].asArr() ?: emptyList()
        val nodes = json["nodes"].asArr() ?: emptyList()
        val textures = json["textures"].asArr() ?: emptyList()
        val matCache = HashMap<Int, GlbMaterial>()
        val parts = ArrayList<GlbPart>()
    }

    private fun typeComps(type: String): Int = when (type) {
        "SCALAR" -> 1
        "VEC2" -> 2
        "VEC3" -> 3
        "VEC4" -> 4
        else -> 0
    }

    private fun compSize(ctype: Int): Int = when (ctype) {
        5120, 5121 -> 1
        5122, 5123 -> 2
        5125, 5126 -> 4
        else -> 0
    }

    private fun readComponent(bb: ByteBuffer, pos: Int, ctype: Int, normalized: Boolean): Float = when (ctype) {
        5126 -> bb.getFloat(pos)
        5121 -> {
            val v = bb.get(pos).toInt() and 0xFF
            if (normalized) v / 255f else v.toFloat()
        }
        5120 -> {
            val v = bb.get(pos).toInt()
            if (normalized) max(v / 127f, -1f) else v.toFloat()
        }
        5123 -> {
            val v = bb.getShort(pos).toInt() and 0xFFFF
            if (normalized) v / 65535f else v.toFloat()
        }
        5122 -> {
            val v = bb.getShort(pos).toInt()
            if (normalized) max(v / 32767f, -1f) else v.toFloat()
        }
        5125 -> (bb.getInt(pos).toLong() and 0xFFFFFFFFL).toFloat()
        else -> 0f
    }

    private fun readAccessor(ctx: Ctx, index: Int): AccessorData? {
        val acc = ctx.accessors.getOrNull(index).asObj() ?: return null
        val count = acc.intOr("count", 0)
        val comps = typeComps(acc.strOr("type", ""))
        val ctype = acc.intOr("componentType", 0)
        val csize = compSize(ctype)
        if (count <= 0 || comps == 0 || csize == 0) {
            ctx.warnings.add("accessor $index: unsupported type/componentType")
            return null
        }
        if (acc["sparse"] != null) ctx.warnings.add("accessor $index: sparse data ignored")
        val out = FloatArray(count * comps)
        val viewIdx = acc.intOr("bufferView", -1)
        if (viewIdx < 0) return AccessorData(out, count, comps)
        val view = ctx.views.getOrNull(viewIdx).asObj()
        val bb = ctx.bin
        if (view == null || bb == null) {
            ctx.warnings.add("accessor $index: missing bufferView or BIN chunk")
            return null
        }
        if (view.intOr("buffer", 0) != 0) {
            ctx.warnings.add("accessor $index: only buffer 0 (GLB BIN chunk) is supported")
            return null
        }
        val normalized = acc["normalized"] == true
        val base = view.intOr("byteOffset", 0) + acc.intOr("byteOffset", 0)
        val stride = max(view.intOr("byteStride", 0), comps * csize)
        val last = base.toLong() + (count - 1).toLong() * stride + (comps * csize).toLong()
        if (base < 0 || last > bb.limit()) {
            ctx.warnings.add("accessor $index: data range exceeds BIN chunk")
            return null
        }
        for (i in 0 until count) {
            val p = base + i * stride
            for (c in 0 until comps) {
                out[i * comps + c] = readComponent(bb, p + c * csize, ctype, normalized)
            }
        }
        return AccessorData(out, count, comps)
    }

    private fun material(ctx: Ctx, index: Int): GlbMaterial {
        if (index < 0) return defaultMaterial()
        ctx.matCache[index]?.let { return it }
        val m = ctx.materials.getOrNull(index).asObj()
        val result = if (m == null) {
            defaultMaterial()
        } else {
            val pbr = m["pbrMetallicRoughness"].asObj()
            val bc = floatArrayOf(1f, 1f, 1f, 1f)
            val bcArr = pbr?.get("baseColorFactor").asArr()
            if (bcArr != null && bcArr.size == 4) {
                for (i in 0 until 4) bc[i] = ((bcArr[i] as? Double) ?: 1.0).toFloat()
            }
            val metallic = pbr?.floatOr("metallicFactor", 1f) ?: 1f
            val rough = pbr?.floatOr("roughnessFactor", 1f) ?: 1f
            fun texSource(info: Map<String, Any?>?): Int {
                if (info == null) return -1
                val tex = ctx.textures.getOrNull(info.intOr("index", -1)).asObj() ?: return -1
                return tex.intOr("source", -1)
            }
            val imageIndex = texSource(pbr?.get("baseColorTexture").asObj())
            val mrImageIndex = texSource(pbr?.get("metallicRoughnessTexture").asObj())
            val normInfo = m["normalTexture"].asObj()
            val normalImageIndex = texSource(normInfo)
            val normalScale = normInfo?.floatOr("scale", 1f) ?: 1f
            val occInfo = m["occlusionTexture"].asObj()
            val occlusionImageIndex = texSource(occInfo)
            val occlusionStrength = occInfo?.floatOr("strength", 1f) ?: 1f
            val emissiveImageIndex = texSource(m["emissiveTexture"].asObj())
            val em = floatArrayOf(0f, 0f, 0f)
            val emArr = m["emissiveFactor"].asArr()
            if (emArr != null && emArr.size == 3) {
                for (i in 0 until 3) em[i] = ((emArr[i] as? Double) ?: 0.0).toFloat()
            }
            if (m["extensions"].asObj()?.containsKey("KHR_materials_pbrSpecularGlossiness") == true) {
                ctx.warnings.add("material $index uses specular-glossiness; base color may be wrong")
            }
            GlbMaterial(
                bc, metallic, rough, em, imageIndex,
                m.strOr("alphaMode", "OPAQUE"), m.floatOr("alphaCutoff", 0.5f),
                normalImageIndex, mrImageIndex, occlusionImageIndex, emissiveImageIndex,
                normalScale, occlusionStrength
            )
        }
        ctx.matCache[index] = result
        return result
    }

    private fun defaultMaterial() = GlbMaterial(
        floatArrayOf(1f, 1f, 1f, 1f), 0f, 0.8f, floatArrayOf(0f, 0f, 0f), -1, "OPAQUE", 0.5f
    )

    private fun addPrimitive(ctx: Ctx, prim: Map<String, Any?>, world: Mat) {
        val attrs = prim["attributes"].asObj() ?: return
        if (prim["extensions"].asObj()?.containsKey("KHR_draco_mesh_compression") == true) {
            ctx.warnings.add("primitive uses Draco compression (unsupported), skipped")
            return
        }
        val mode = prim.intOr("mode", 4)
        if (mode != 4 && mode != 5 && mode != 6) return
        val pos = readAccessor(ctx, attrs.intOr("POSITION", -1)) ?: return
        if (pos.comps != 3) return
        val vCount = pos.count

        var idx: IntArray
        val idxAccessor = prim.intOr("indices", -1)
        if (idxAccessor >= 0) {
            val ia = readAccessor(ctx, idxAccessor) ?: return
            idx = IntArray(ia.count) { ia.values[it].toInt() }
        } else {
            idx = IntArray(vCount) { it }
        }
        if (mode == 5 && idx.size >= 3) {
            val tri = ArrayList<Int>()
            for (i in 0 until idx.size - 2) {
                if (i % 2 == 0) {
                    tri.add(idx[i]); tri.add(idx[i + 1]); tri.add(idx[i + 2])
                } else {
                    tri.add(idx[i + 1]); tri.add(idx[i]); tri.add(idx[i + 2])
                }
            }
            idx = tri.toIntArray()
        } else if (mode == 6 && idx.size >= 3) {
            val tri = ArrayList<Int>()
            for (i in 1 until idx.size - 1) {
                tri.add(idx[0]); tri.add(idx[i]); tri.add(idx[i + 1])
            }
            idx = tri.toIntArray()
        }

        // Drop invalid triangles
        val clean = ArrayList<Int>(idx.size)
        var t = 0
        while (t + 2 < idx.size) {
            val a = idx[t]; val b = idx[t + 1]; val c = idx[t + 2]
            if (a in 0 until vCount && b in 0 until vCount && c in 0 until vCount) {
                clean.add(a); clean.add(b); clean.add(c)
            }
            t += 3
        }
        if (clean.isEmpty()) return
        val flip = world.det3() < 0f
        val indices = IntArray(clean.size)
        var k = 0
        while (k + 2 < clean.size) {
            indices[k] = clean[k]
            indices[k + 1] = if (flip) clean[k + 2] else clean[k + 1]
            indices[k + 2] = if (flip) clean[k + 1] else clean[k + 2]
            k += 3
        }

        // Positions to world space
        val m = world.m
        val wp = FloatArray(vCount * 3)
        for (i in 0 until vCount) {
            val x = pos.values[i * 3]; val y = pos.values[i * 3 + 1]; val z = pos.values[i * 3 + 2]
            wp[i * 3] = m[0] * x + m[4] * y + m[8] * z + m[12]
            wp[i * 3 + 1] = m[1] * x + m[5] * y + m[9] * z + m[13]
            wp[i * 3 + 2] = m[2] * x + m[6] * y + m[10] * z + m[14]
        }

        // Normals: cofactor matrix of the upper 3x3 (inverse-transpose up to a scalar)
        val wn = FloatArray(vCount * 3)
        val na = attrs.intOr("NORMAL", -1).let { if (it >= 0) readAccessor(ctx, it) else null }
        if (na != null && na.comps == 3 && na.count == vCount) {
            val c00 = m[5] * m[10] - m[9] * m[6]
            val c01 = m[9] * m[2] - m[1] * m[10]
            val c02 = m[1] * m[6] - m[5] * m[2]
            val c10 = m[8] * m[6] - m[4] * m[10]
            val c11 = m[0] * m[10] - m[8] * m[2]
            val c12 = m[4] * m[2] - m[0] * m[6]
            val c20 = m[4] * m[9] - m[8] * m[5]
            val c21 = m[8] * m[1] - m[0] * m[9]
            val c22 = m[0] * m[5] - m[4] * m[1]
            val sgn = if (flip) -1f else 1f
            for (i in 0 until vCount) {
                val x = na.values[i * 3]; val y = na.values[i * 3 + 1]; val z = na.values[i * 3 + 2]
                var nx = (c00 * x + c01 * y + c02 * z) * sgn
                var ny = (c10 * x + c11 * y + c12 * z) * sgn
                var nz = (c20 * x + c21 * y + c22 * z) * sgn
                val l = sqrt(nx * nx + ny * ny + nz * nz)
                if (l > 1e-8f) {
                    nx /= l; ny /= l; nz /= l
                } else {
                    nx = 0f; ny = 1f; nz = 0f
                }
                wn[i * 3] = nx; wn[i * 3 + 1] = ny; wn[i * 3 + 2] = nz
            }
        } else {
            computeSmoothNormals(wp, indices, wn)
        }

        val uvs = FloatArray(vCount * 2)
        val ua = attrs.intOr("TEXCOORD_0", -1).let { if (it >= 0) readAccessor(ctx, it) else null }
        if (ua != null && ua.comps == 2 && ua.count == vCount) {
            System.arraycopy(ua.values, 0, uvs, 0, uvs.size)
        }

        var colors: FloatArray? = null
        val ca = attrs.intOr("COLOR_0", -1).let { if (it >= 0) readAccessor(ctx, it) else null }
        if (ca != null && (ca.comps == 3 || ca.comps == 4) && ca.count == vCount) {
            val col = FloatArray(vCount * 4)
            for (i in 0 until vCount) {
                col[i * 4] = ca.values[i * ca.comps]
                col[i * 4 + 1] = ca.values[i * ca.comps + 1]
                col[i * 4 + 2] = ca.values[i * ca.comps + 2]
                col[i * 4 + 3] = if (ca.comps == 4) ca.values[i * ca.comps + 3] else 1f
            }
            colors = col
        }

        ctx.parts.add(GlbPart(wp, wn, uvs, colors, indices, material(ctx, prim.intOr("material", -1))))
    }

    private fun computeSmoothNormals(pos: FloatArray, idx: IntArray, out: FloatArray) {
        var t = 0
        while (t + 2 < idx.size) {
            val a = idx[t] * 3; val b = idx[t + 1] * 3; val c = idx[t + 2] * 3
            val ux = pos[b] - pos[a]; val uy = pos[b + 1] - pos[a + 1]; val uz = pos[b + 2] - pos[a + 2]
            val vx = pos[c] - pos[a]; val vy = pos[c + 1] - pos[a + 1]; val vz = pos[c + 2] - pos[a + 2]
            val nx = uy * vz - uz * vy
            val ny = uz * vx - ux * vz
            val nz = ux * vy - uy * vx
            for (p in intArrayOf(a, b, c)) {
                out[p] += nx; out[p + 1] += ny; out[p + 2] += nz
            }
            t += 3
        }
        var i = 0
        while (i + 2 < out.size) {
            val l = sqrt(out[i] * out[i] + out[i + 1] * out[i + 1] + out[i + 2] * out[i + 2])
            if (l > 1e-12f) {
                out[i] /= l; out[i + 1] /= l; out[i + 2] /= l
            } else {
                out[i] = 0f; out[i + 1] = 1f; out[i + 2] = 0f
            }
            i += 3
        }
    }

    private fun visit(ctx: Ctx, nodeIndex: Int, parent: Mat, depth: Int, onPath: HashSet<Int>) {
        if (depth > 64 || !onPath.add(nodeIndex)) return
        val node = ctx.nodes.getOrNull(nodeIndex).asObj()
        if (node != null) {
            val world = parent.mul(localMatrix(node))
            val meshIdx = node.intOr("mesh", -1)
            if (meshIdx >= 0) {
                val mesh = ctx.meshes.getOrNull(meshIdx).asObj()
                val prims = mesh?.get("primitives").asArr()
                if (prims != null) {
                    for (p in prims) {
                        val po = p.asObj() ?: continue
                        addPrimitive(ctx, po, world)
                    }
                }
            }
            node["children"].asArr()?.forEach { ch ->
                val ci = (ch as? Double)?.toInt()
                if (ci != null) visit(ctx, ci, world, depth + 1, onPath)
            }
        }
        onPath.remove(nodeIndex)
    }

    /** Parses a GLB file. Throws IllegalArgumentException for files that are not valid GLB 2.0. */
    fun parse(bytes: ByteArray): GlbModel {
        if (bytes.size < 20) throw IllegalArgumentException("GLB too small: ${bytes.size} bytes")
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (bb.getInt(0) != MAGIC) throw IllegalArgumentException("Missing glTF magic")
        val version = bb.getInt(4)
        if (version != 2) throw IllegalArgumentException("Unsupported glTF version $version")
        val total = min(bb.getInt(8).toLong() and 0xFFFFFFFFL, bytes.size.toLong()).toInt()

        var jsonText: String? = null
        var binStart = -1
        var binLen = 0
        var off = 12
        while (off + 8 <= total) {
            val len = bb.getInt(off)
            val type = bb.getInt(off + 4)
            val start = off + 8
            if (len < 0 || start.toLong() + len > total) throw IllegalArgumentException("Corrupt GLB chunk at $off")
            if (type == CHUNK_JSON && jsonText == null) {
                jsonText = String(bytes, start, len, Charsets.UTF_8)
            } else if (type == CHUNK_BIN && binStart < 0) {
                binStart = start
                binLen = len
            }
            off = start + ((len + 3) and 3.inv())
        }
        val text = jsonText ?: throw IllegalArgumentException("GLB has no JSON chunk")
        val json = MiniJson.parse(text).asObj() ?: throw IllegalArgumentException("GLB JSON root is not an object")

        val warnings = ArrayList<String>()
        json["extensionsRequired"].asArr()?.forEach {
            val name = it as? String ?: return@forEach
            if (name == "KHR_draco_mesh_compression" || name == "EXT_meshopt_compression") {
                warnings.add("requires $name (unsupported)")
            }
        }
        val binBuf: ByteBuffer? = if (binStart >= 0) {
            ByteBuffer.wrap(bytes, binStart, binLen).slice().order(ByteOrder.LITTLE_ENDIAN)
        } else null

        val ctx = Ctx(json, binBuf, warnings)
        val roots = ArrayList<Int>()
        val scenes = json["scenes"].asArr()
        val sceneIdx = json.intOr("scene", 0)
        val sceneNodes = scenes?.getOrNull(sceneIdx).asObj()?.get("nodes").asArr()
        if (sceneNodes != null) {
            for (n in sceneNodes) (n as? Double)?.let { roots.add(it.toInt()) }
        } else {
            val isChild = HashSet<Int>()
            for (n in ctx.nodes) {
                n.asObj()?.get("children").asArr()?.forEach { c -> (c as? Double)?.let { isChild.add(it.toInt()) } }
            }
            for (i in ctx.nodes.indices) if (i !in isChild) roots.add(i)
        }
        val ident = identity()
        val onPath = HashSet<Int>()
        for (r in roots) visit(ctx, r, ident, 0, onPath)

        if (json["skins"].asArr()?.isNotEmpty() == true) warnings.add("has skins: rendered in bind pose (no skinning)")
        if (json["animations"].asArr()?.isNotEmpty() == true) warnings.add("has animations: not played")

        // Embedded images
        val images = ArrayList<ByteArray?>()
        val imgList = json["images"].asArr() ?: emptyList()
        for (i in imgList.indices) {
            val im = imgList[i].asObj()
            val view = im?.intOr("bufferView", -1)?.let { if (it >= 0) ctx.views.getOrNull(it).asObj() else null }
            if (view != null && binBuf != null && view.intOr("buffer", 0) == 0) {
                val o = view.intOr("byteOffset", 0)
                val l = view.intOr("byteLength", 0)
                if (o >= 0 && l > 0 && o.toLong() + l <= binBuf.limit()) {
                    val arr = ByteArray(l)
                    for (j in 0 until l) arr[j] = binBuf.get(o + j)
                    images.add(arr)
                    continue
                }
            }
            if (im?.containsKey("uri") == true) warnings.add("image $i uses a URI (unsupported)")
            images.add(null)
        }

        return GlbModel(ctx.parts, images, warnings)
    }

    /** Max absolute coordinate, used by tests to sanity-check parsed geometry. */
    internal fun maxAbs(model: GlbModel): Float {
        var r = 0f
        for (p in model.parts) for (v in p.positions) r = max(r, abs(v))
        return r
    }
}
