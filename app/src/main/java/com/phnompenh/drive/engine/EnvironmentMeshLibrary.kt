package com.phnompenh.drive.engine

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

object PropKind {
    const val TREE = 0
    const val STREET_LAMP = 1
    const val TRAFFIC_LIGHT = 2
    const val ROAD_SIGN = 3
    const val UTILITY_POLE = 4
    const val BARRIER = 5
    const val DRAIN_COVER = 6
    const val BENCH = 7
    const val SHOP_SIGN = 8
    const val PALM_TREE = 9
    const val GRASS_TUFT = 10
    const val SHRUB = 11
    const val KHMER_STALL = 12
    const val FENCE = 13
    const val CYCLO = 14
    const val SUGAR_PALM = 15
    const val FRANGIPANI = 16
    const val FLAMBOYANT = 17
    const val BANANA = 18
    const val BAMBOO = 19
    const val COUNT = 20
}

class PropInstance(
    val kind: Int,
    val pos: V3,
    val yaw: Float,
    val scale: Float
)

class EnvironmentMeshLibrary {
    private val props = Array(PropKind.COUNT) { LODGroup() }
    val airplane = LODGroup("Airplane")

    fun getProp(kind: Int): LODGroup = props[kind]

    private fun buildTreeLODs(grp: LODGroup) {
        grp.name = "StreetTree3D"
        grp.lodDistances[0] = 40f; grp.lodDistances[1] = 100f; grp.lodDistances[2] = 220f
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            val tSeg = when (l) { 0 -> 8; 1 -> 6; else -> 4 }
            val cSl = when (l) { 0 -> 10; 1 -> 7; else -> 5 }
            val cSt = when (l) { 0 -> 7; 1 -> 5; else -> 4 }

            mb.setMaterial(Materials.bark())
            mb.addCylinder(V3(), 0.24f, 0.13f, 2.8f, tSeg)
            if (l <= MeshLODLevel.LOD1) {
                for (b in 0 until 4) {
                    val a = b * 1.5707963f + 0.4f
                    val bRot = M4.translate(0f, 2.3f, 0f) * (M4.rotY(a) * M4.rotZ(0.62f))
                    mb.addCylinder(V3(), 0.09f, 0.04f, 1.35f, 5, true, true, bRot)
                }
            }
            mb.setMaterial(Materials.foliage(V3(0.16f, 0.42f, 0.14f)))
            mb.addEllipsoid(V3(0f, 3.9f, 0f), V3(1.65f, 1.25f, 1.65f), cSl, cSt)
            if (l <= MeshLODLevel.LOD2) {
                mb.setMaterial(Materials.foliage(V3(0.20f, 0.48f, 0.16f)))
                mb.addEllipsoid(V3(-0.85f, 3.3f, 0.55f), V3(1.05f, 0.85f, 1.05f), cSl, cSt)
                mb.addEllipsoid(V3(0.85f, 3.4f, -0.50f), V3(1.10f, 0.88f, 1.10f), cSl, cSt)
            }
            if (l == MeshLODLevel.LOD0) {
                mb.setMaterial(Materials.foliage(V3(0.24f, 0.52f, 0.18f)))
                mb.addEllipsoid(V3(0.15f, 4.7f, 0.20f), V3(1f, 0.78f, 1f), cSl, cSt)
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 2.2f, 0f), V3(0.35f, 2.2f, 0.35f))
    }

    private fun buildPalmTreeLODs(grp: LODGroup) {
        grp.name = "PalmTree3D"
        grp.lodDistances[0] = 55f; grp.lodDistances[1] = 125f; grp.lodDistances[2] = 260f
        val palmBark = PbrMat(V3(0.42f, 0.34f, 0.25f), 0.88f, 0f, 0.88f, 0f)
        val frondDark = Materials.foliage(V3(0.14f, 0.38f, 0.13f))
        val frondBright = Materials.foliage(V3(0.22f, 0.48f, 0.16f))
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            val seg = if (l <= 1) 7 else 5
            mb.setMaterial(palmBark)
            val trunkSegs = if (l <= 1) 4 else 2
            var bx = 0f; var by = 0f
            for (s in 0 until trunkSegs) {
                val t0 = s.toFloat() / trunkSegs
                val t1 = (s + 1).toFloat() / trunkSegs
                val h = 6.2f / trunkSegs
                val lean = (t0 + 0.3f) * 0.10f
                val xf = M4.translate(bx, by, 0f) * M4.rotZ(-lean)
                mb.addCylinder(V3(), lerpf(0.24f, 0.13f, t0), lerpf(0.24f, 0.13f, t1), h + 0.08f, seg, true, true, xf)
                bx += kotlin.math.sin(lean) * h
                by += kotlin.math.cos(lean) * h
            }
            val topPos = V3(bx, by, 0f)
            val frondCount = when (l) { 0 -> 9; 1 -> 7; 2 -> 5; else -> 4 }
            for (f in 0 until frondCount) {
                val yaw = (f.toFloat() / frondCount) * TWO_PI_F + (if (f % 2 == 0) 0f else 0.15f)
                val pitchOut = if (f % 3 == 0) 0.55f else if (f % 3 == 1) 0.82f else 1.08f
                val fLen = 2.35f + (f % 2) * 0.35f
                mb.setMaterial(if (f % 2 == 0) frondDark else frondBright)
                val baseXform = M4.translate(topPos) * (M4.rotY(yaw) * M4.rotX(pitchOut))
                mb.addBeveledBox(V3(0f, 0.04f, fLen * 0.36f), V3(0.44f, 0.05f, fLen * 0.72f), 0.015f, baseXform)
                if (l <= MeshLODLevel.LOD2) {
                    val tipXform = baseXform * (M4.translate(0f, 0.02f, fLen * 0.70f) * M4.rotX(0.38f))
                    mb.addBeveledBox(V3(0f, 0f, fLen * 0.24f), V3(0.28f, 0.04f, fLen * 0.48f), 0.012f, tipXform)
                }
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 3f, 0f), V3(0.32f, 3f, 0.32f))
    }

    /** Borassus flabellifer (ត្នោត) - Cambodia's national sugar palm: bare ringed trunk with a round fan-leaf crown. */
    private fun buildSugarPalmLODs(grp: LODGroup) {
        grp.name = "SugarPalm3D"
        grp.lodDistances[0] = 75f; grp.lodDistances[1] = 165f; grp.lodDistances[2] = 340f
        val trunkDark = PbrMat(V3(0.24f, 0.20f, 0.16f), 0.92f, 0f, 0.86f, 0f)
        val trunkRing = PbrMat(V3(0.32f, 0.27f, 0.21f), 0.92f, 0f, 0.86f, 0f)
        val frondDark = Materials.foliage(V3(0.12f, 0.29f, 0.11f))
        val frondLight = Materials.foliage(V3(0.22f, 0.41f, 0.15f))
        val frondDry = Materials.foliage(V3(0.44f, 0.34f, 0.16f))
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            val seg = if (l <= 1) 6 else 4
            val h = 9.6f
            mb.setMaterial(trunkDark)
            mb.addCylinder(V3(), 0.34f, 0.25f, h, seg)
            if (l <= MeshLODLevel.LOD1) {
                mb.setMaterial(trunkRing)
                for (r in 0 until 8) {
                    val rr = 0.325f - r * 0.0085f
                    mb.addCylinder(V3(), rr, rr - 0.02f, 0.16f, seg, false, false, M4.translate(0f, 1.1f + r * 1.04f, 0f))
                }
            }
            val fans = when (l) { 0 -> 20; 1 -> 14; 2 -> 9; else -> 6 }
            for (f in 0 until fans) {
                val yaw = (f.toFloat() / fans) * TWO_PI_F + (f % 3) * 0.33f
                val tilt = -0.12f + (f % 5) * 0.52f
                val len = 2.45f + (f % 3) * 0.28f
                val mat = when { f % 7 == 6 -> frondDry; f % 2 == 0 -> frondDark; else -> frondLight }
                mb.setMaterial(mat)
                val xf = M4.translate(0f, h - 0.15f, 0f) * (M4.rotY(yaw) * M4.rotX(tilt))
                mb.addBeveledBox(V3(0f, 0.06f, len * 0.50f), V3(1.35f, 0.05f, len * 0.96f), 0.02f, xf)
                if (l <= MeshLODLevel.LOD1) {
                    mb.addBeveledBox(V3(-0.86f, 0.03f, len * 0.36f), V3(0.62f, 0.04f, len * 0.64f), 0.015f, xf * M4.rotY(0.55f))
                    mb.addBeveledBox(V3(0.86f, 0.03f, len * 0.36f), V3(0.62f, 0.04f, len * 0.64f), 0.015f, xf * M4.rotY(-0.55f))
                }
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 4.8f, 0f), V3(0.40f, 4.8f, 0.40f))
    }

    /** Frangipani / plumeria (ដើមចំប៉ី): gnarled low tree with white-pink-gold blossoms, common in pagoda grounds. */
    private fun buildFrangipaniLODs(grp: LODGroup) {
        grp.name = "Frangipani3D"
        grp.lodDistances[0] = 48f; grp.lodDistances[1] = 115f; grp.lodDistances[2] = 240f
        val bark = PbrMat(V3(0.46f, 0.42f, 0.36f), 0.86f, 0f, 0.9f, 0f)
        val leafA = Materials.foliage(V3(0.15f, 0.39f, 0.13f))
        val leafB = Materials.foliage(V3(0.22f, 0.48f, 0.16f))
        val flowerWhite = Materials.foliage(V3(0.98f, 0.96f, 0.90f))
        val flowerPink = Materials.foliage(V3(0.98f, 0.60f, 0.64f))
        val flowerGold = Materials.foliage(V3(0.99f, 0.86f, 0.30f))
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            mb.setMaterial(bark)
            mb.addCylinder(V3(), 0.26f, 0.20f, 1.9f, if (l <= 1) 7 else 5)
            if (l <= MeshLODLevel.LOD1) {
                for (b in 0 until 4) {
                    val a = b * 1.5707963f + 0.5f
                    val rot = M4.translate(0f, 1.7f, 0f) * (M4.rotY(a) * M4.rotZ(-0.75f))
                    mb.addCylinder(V3(), 0.12f, 0.06f, 1.5f, 5, true, true, rot)
                }
            }
            val sl = when (l) { 0 -> 8; 1 -> 6; else -> 4 }
            val st = when (l) { 0 -> 6; 1 -> 4; else -> 3 }
            mb.setMaterial(leafA)
            mb.addEllipsoid(V3(0f, 3.45f, 0f), V3(2.35f, 0.85f, 2.35f), sl, st)
            mb.setMaterial(leafB)
            for (k in 0 until 3) {
                val a = k * 2.0944f + 0.4f
                mb.addEllipsoid(V3(cos(a) * 1.25f, 3.15f, sin(a) * 1.25f), V3(1.25f, 0.72f, 1.25f), sl, st)
            }
            if (l <= MeshLODLevel.LOD1) {
                val fl = if (l == 0) 14 else 7
                for (f in 0 until fl) {
                    val a = f * 2.39996f
                    val r = 0.35f + (f % 5) * 0.46f
                    val dy = 0.85f * sqrt(max(0f, 1f - (r / 2.35f) * (r / 2.35f))) + 0.10f
                    mb.setMaterial(when (f % 3) { 0 -> flowerWhite; 1 -> flowerPink; else -> flowerGold })
                    mb.addEllipsoid(V3(cos(a) * r, 3.45f + dy, sin(a) * r), V3(0.30f, 0.17f, 0.30f), 4, 3)
                }
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 1.8f, 0f), V3(0.30f, 1.8f, 0.30f))
    }

    /** Delonix regia (ដើមអង្គរក្រោម / flame tree): umbrella canopy covered in red-orange flowers along boulevards. */
    private fun buildFlamboyantLODs(grp: LODGroup) {
        grp.name = "FlamboyantTree3D"
        grp.lodDistances[0] = 72f; grp.lodDistances[1] = 165f; grp.lodDistances[2] = 350f
        val bark = PbrMat(V3(0.34f, 0.28f, 0.22f), 0.9f, 0f, 0.88f, 0f)
        val leafA = Materials.foliage(V3(0.13f, 0.35f, 0.12f))
        val leafB = Materials.foliage(V3(0.20f, 0.44f, 0.15f))
        val flowerA = Materials.foliage(V3(0.90f, 0.20f, 0.10f))
        val flowerB = Materials.foliage(V3(0.98f, 0.40f, 0.12f))
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            val seg = if (l <= 1) 7 else 5
            mb.setMaterial(bark)
            mb.addCylinder(V3(), 0.42f, 0.28f, 3.2f, seg)
            if (l <= MeshLODLevel.LOD1) {
                for (b in 0 until 4) {
                    val a = b * 1.5707963f + 0.35f
                    val rot = M4.translate(0f, 3.0f, 0f) * (M4.rotY(a) * M4.rotZ(-0.95f))
                    mb.addCylinder(V3(), 0.20f, 0.09f, 2.6f, 5, true, true, rot)
                }
            }
            val sl = when (l) { 0 -> 9; 1 -> 6; else -> 4 }
            val st = when (l) { 0 -> 6; 1 -> 4; else -> 3 }
            mb.setMaterial(leafA)
            mb.addEllipsoid(V3(0f, 5.1f, 0f), V3(4.3f, 1.35f, 4.3f), sl, st)
            mb.setMaterial(leafB)
            for (k in 0 until 4) {
                val a = k * 1.5707963f + 0.6f
                mb.addEllipsoid(V3(cos(a) * 2.3f, 4.7f, sin(a) * 2.3f), V3(2.2f, 1.1f, 2.2f), sl, st)
            }
            if (l <= MeshLODLevel.LOD1) {
                val fl = if (l == 0) 22 else 10
                for (f in 0 until fl) {
                    val a = f * 2.39996f
                    val r = 0.5f + (f % 6) * 0.62f
                    val dy = 1.35f * sqrt(max(0f, 1f - (r / 4.3f) * (r / 4.3f))) + 0.12f
                    mb.setMaterial(if (f % 2 == 0) flowerA else flowerB)
                    mb.addEllipsoid(V3(cos(a) * r, 5.1f + dy, sin(a) * r), V3(0.78f, 0.34f, 0.78f), 5, 3)
                }
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 3f, 0f), V3(0.5f, 3f, 0.5f))
    }

    /** Banana clump (ដើមចេក): broad paddle leaves grown beside almost every Khmer house and in back yards. */
    private fun buildBananaLODs(grp: LODGroup) {
        grp.name = "BananaClump3D"
        grp.lodDistances[0] = 40f; grp.lodDistances[1] = 95f; grp.lodDistances[2] = 190f
        val stem = PbrMat(V3(0.36f, 0.42f, 0.20f), 0.82f, 0f, 0.9f, 0f)
        val leafA = Materials.foliage(V3(0.22f, 0.52f, 0.14f))
        val leafB = Materials.foliage(V3(0.30f, 0.60f, 0.17f))
        val leafDry = Materials.foliage(V3(0.52f, 0.44f, 0.16f))
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            val stems = if (l <= 1) 3 else 2
            for (s in 0 until stems) {
                val sx = (s - (stems - 1) * 0.5f) * 0.75f
                val sz = if (s % 2 == 0) 0.30f else -0.35f
                val h = 1.5f + (s % 2) * 0.45f
                mb.setMaterial(stem)
                mb.addCylinder(V3(sx, 0f, sz), 0.13f, 0.10f, h, 5)
                val leaves = when (l) { 0 -> 7; 1 -> 5; 2 -> 4; else -> 3 }
                for (f in 0 until leaves) {
                    val yaw = f * (TWO_PI_F / leaves) + s * 0.7f
                    val tilt = 0.30f + (f % 3) * 0.42f
                    val len = 1.9f + (f % 2) * 0.25f
                    mb.setMaterial(if (f % 5 == 4) leafDry else if (f % 2 == 0) leafA else leafB)
                    val xf = M4.translate(sx, h - 0.1f, sz) * (M4.rotY(yaw) * M4.rotX(tilt))
                    mb.addBeveledBox(V3(0f, 0.02f, len * 0.5f), V3(0.62f, 0.035f, len), 0.015f, xf)
                    if (l <= MeshLODLevel.LOD1) mb.addBeveledBox(V3(0f, 0.02f, len * 0.85f), V3(0.42f, 0.03f, len * 0.45f), 0.012f, xf * M4.rotX(0.35f))
                }
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 1f, 0f), V3(0.6f, 1f, 0.6f))
    }

    /** Bamboo grove (ឫស្សី): tall clumping culms with feathery leaf sprays, on the city fringe. */
    private fun buildBambooLODs(grp: LODGroup) {
        grp.name = "BambooClump3D"
        grp.lodDistances[0] = 58f; grp.lodDistances[1] = 135f; grp.lodDistances[2] = 270f
        val culm = PbrMat(V3(0.42f, 0.50f, 0.20f), 0.62f, 0f, 0.9f, 0f)
        val leafA = Materials.foliage(V3(0.20f, 0.46f, 0.13f))
        val leafB = Materials.foliage(V3(0.28f, 0.56f, 0.17f))
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            val n = when (l) { 0 -> 12; 1 -> 8; 2 -> 5; else -> 3 }
            val lf = when (l) { 0 -> 5; 1 -> 4; 2 -> 2; else -> 1 }
            for (c in 0 until n) {
                val a = c * 2.39996f
                val r = 0.15f + (c % 4) * 0.26f
                val bx = cos(a) * r; val bz = sin(a) * r
                val h = 6.2f + (c % 3) * 1.15f
                val lean = 0.06f + (c % 4) * 0.045f
                val xf = M4.translate(bx, 0f, bz) * (M4.rotY(a) * M4.rotZ(lean))
                mb.setMaterial(culm)
                mb.addCylinder(V3(), 0.075f, 0.045f, h, 5, false, false, xf)
                for (k in 0 until lf) {
                    val t = 0.58f + k * (0.40f / max(1, lf))
                    mb.setMaterial(if ((c + k) % 2 == 0) leafA else leafB)
                    val lxf = xf * (M4.translate(0f, h * t, 0f) * (M4.rotY(a + k * 1.7f) * M4.rotX(0.75f)))
                    mb.addBeveledBox(V3(0f, 0.03f, 0.62f), V3(0.34f, 0.04f, 1.15f), 0.015f, lxf)
                }
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 3f, 0f), V3(0.8f, 3f, 0.8f))
    }

    private fun buildShrubLODs(grp: LODGroup) {
        grp.name = "ParkShrub3D"
        grp.lodDistances[0] = 35f; grp.lodDistances[1] = 75f; grp.lodDistances[2] = 120f
        val bushDark = Materials.foliage(V3(0.11f, 0.36f, 0.11f))
        val bushMid = Materials.foliage(V3(0.18f, 0.48f, 0.14f))
        val bushBright = Materials.foliage(V3(0.24f, 0.56f, 0.18f))
        val flowerPink = Materials.foliage(V3(0.88f, 0.24f, 0.36f))
        val flowerGold = Materials.foliage(V3(0.96f, 0.78f, 0.18f))
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            val sl = when (l) { 0 -> 8; 1 -> 6; else -> 4 }
            val st = when (l) { 0 -> 5; 1 -> 4; else -> 3 }
            mb.setMaterial(bushDark)
            mb.addEllipsoid(V3(0f, 0.42f, 0f), V3(0.85f, 0.52f, 0.85f), sl, st)
            if (l <= MeshLODLevel.LOD2) {
                mb.setMaterial(bushMid)
                mb.addEllipsoid(V3(-0.38f, 0.36f, 0.28f), V3(0.55f, 0.40f, 0.55f), sl, st)
                mb.addEllipsoid(V3(0.40f, 0.38f, -0.25f), V3(0.52f, 0.42f, 0.52f), sl, st)
            }
            if (l <= MeshLODLevel.LOD1) {
                mb.setMaterial(bushBright)
                mb.addEllipsoid(V3(0.10f, 0.72f, 0.08f), V3(0.48f, 0.34f, 0.48f), sl, st)
                // Tropical park blossoms
                mb.setMaterial(flowerPink)
                mb.addEllipsoid(V3(-0.35f, 0.65f, 0.42f), V3(0.12f, 0.10f, 0.12f), 4, 3)
                mb.addEllipsoid(V3(0.42f, 0.58f, 0.24f), V3(0.11f, 0.10f, 0.11f), 4, 3)
                mb.setMaterial(flowerGold)
                mb.addEllipsoid(V3(0.05f, 0.82f, -0.30f), V3(0.12f, 0.10f, 0.12f), 4, 3)
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 0.4f, 0f), V3(0.6f, 0.4f, 0.6f))
    }

    private fun buildGrassTuftLODs(grp: LODGroup) {
        grp.name = "GrassTuft3D"
        grp.lodDistances[0] = 28f; grp.lodDistances[1] = 60f; grp.lodDistances[2] = 95f
        val gDark = Materials.foliage(V3(0.11f, 0.23f, 0.08f))
        val gMid = Materials.foliage(V3(0.17f, 0.33f, 0.10f))
        val gTip = Materials.foliage(V3(0.27f, 0.40f, 0.14f))
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            val blades = when (l) { 0 -> 14; 1 -> 8; 2 -> 4; else -> 3 }
            for (i in 0 until blades) {
                val ang = i * (TWO_PI_F / blades) + (i % 3) * 0.21f
                val rad = if (i % 3 == 0) 0.05f else if (i % 3 == 1) 0.16f else 0.28f
                val lean = 0.24f + (i % 4) * 0.13f
                val bh = 0.32f + (i % 3) * 0.14f
                val bw = 0.055f
                val mat = when (i % 3) { 0 -> gDark; 1 -> gMid; else -> gTip }
                mb.setMaterial(mat)
                val ox = kotlin.math.cos(ang) * rad
                val oz = kotlin.math.sin(ang) * rad
                val xf = M4.translate(ox, 0f, oz) * (M4.rotY(-ang + 1.5707963f) * M4.rotX(lean))
                mb.addBox(V3(0f, bh * 0.5f, 0f), V3(bw, bh, 0.025f), xf)
            }
            grp.lods[l].computeBounds()
        }
    }

    private fun buildStreetLampLODs(grp: LODGroup) {
        grp.name = "StreetLamp"
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            val seg = if (l == 0) 8 else 5
            mb.setMaterial(Materials.steel())
            mb.addCylinder(V3(), 0.14f, 0.08f, 6.2f, seg)
            if (l <= MeshLODLevel.LOD2) {
                val arm = M4.translate(0f, 6.1f, 0f) * M4.rotZ(-1.25f)
                mb.addCylinder(V3(), 0.06f, 0.05f, 1.45f, seg, true, true, arm)
                // Steel flag arm mid-pole (authentic textured Cambodian flag rendered in PhnomPenhRenderer)
                mb.setMaterial(Materials.steel())
                mb.addBox(V3(0.46f, 4.08f, 0f), V3(0.88f, 0.035f, 0.035f))
            }
            mb.setMaterial(Materials.headlight())
            mb.addBox(V3(1.35f, 6.45f, 0f), V3(0.46f, 0.12f, 0.24f))
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 3f, 0f), V3(0.2f, 3f, 0.2f))
    }

    private fun buildTrafficLightLODs(grp: LODGroup) {
        grp.name = "TrafficLight"
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            val seg = if (l == 0) 8 else 5
            mb.setMaterial(Materials.darkTrim())
            mb.addCylinder(V3(), 0.15f, 0.11f, 5.4f, seg)
            mb.addBox(V3(1.8f, 5.2f, 0f), V3(3.6f, 0.16f, 0.16f))
            mb.addBox(V3(2.8f, 4.75f, 0f), V3(0.32f, 0.92f, 0.28f))
            if (l <= MeshLODLevel.LOD1) {
                mb.setMaterial(Materials.brakeLight())
                mb.addBox(V3(2.8f, 5.02f, 0.15f), V3(0.18f, 0.18f, 0.03f))
                mb.setMaterial(Materials.neonSign(V3(1f, 0.72f, 0.10f)))
                mb.addBox(V3(2.8f, 4.75f, 0.15f), V3(0.18f, 0.18f, 0.03f))
                mb.setMaterial(Materials.neonSign(V3(0.14f, 0.92f, 0.32f)))
                mb.addBox(V3(2.8f, 4.48f, 0.15f), V3(0.18f, 0.18f, 0.03f))
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 2.7f, 0f), V3(0.2f, 2.7f, 0.2f))
    }

    private fun buildRoadSignLODs(grp: LODGroup) {
        grp.name = "RoadSign"
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            mb.setMaterial(Materials.steel())
            mb.addCylinder(V3(), 0.045f, 0.045f, 2.6f, 6)
            mb.setMaterial(Materials.carPaint(V3(0.86f, 0.14f, 0.12f)))
            mb.addBox(V3(0f, 2.45f, 0.04f), V3(0.68f, 0.68f, 0.04f))
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 1.3f, 0f), V3(0.15f, 1.3f, 0.15f))
    }

    private fun buildUtilityPoleLODs(grp: LODGroup) {
        grp.name = "UtilityPole"
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            mb.setMaterial(Materials.concrete(V3(0.64f, 0.63f, 0.60f)))
            mb.addCylinder(V3(), 0.18f, 0.12f, 8.2f, if (l <= 1) 8 else 5)
            mb.setMaterial(Materials.steel())
            mb.addBox(V3(0f, 7.6f, 0f), V3(1.8f, 0.10f, 0.10f))
            mb.addBox(V3(0f, 6.8f, 0f), V3(1.4f, 0.09f, 0.09f))
            if (l <= MeshLODLevel.LOD1) {
                mb.setMaterial(Materials.concrete(V3(0.84f, 0.86f, 0.88f)))
                for (ix in floatArrayOf(-0.68f, 0f, 0.68f)) {
                    mb.addCylinder(V3(ix, 7.65f, 0f), 0.045f, 0.035f, 0.14f, 6)
                }
                for (ix in floatArrayOf(-0.46f, 0.46f)) {
                    mb.addCylinder(V3(ix, 6.85f, 0f), 0.042f, 0.032f, 0.13f, 6)
                }
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 4f, 0f), V3(0.22f, 4f, 0.22f))
    }

    private fun buildBarrierLODs(grp: LODGroup) {
        grp.name = "RoadBarrier"
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            mb.setMaterial(Materials.concrete(V3(0.78f, 0.76f, 0.72f)))
            mb.addBox(V3(0f, 0.18f, 0f), V3(0.56f, 0.36f, 2.4f))
            mb.addBox(V3(0f, 0.56f, 0f), V3(0.30f, 0.44f, 2.4f))
            if (l <= MeshLODLevel.LOD1) {
                mb.setMaterial(Materials.neonSign(V3(0.95f, 0.68f, 0.10f)))
                mb.addBox(V3(0f, 0.79f, 0f), V3(0.32f, 0.08f, 0.80f))
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 0.45f, 0f), V3(0.30f, 0.45f, 1.2f))
    }

    private fun buildFenceLODs(grp: LODGroup) {
        grp.name = "CompoundFence"
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            // Concrete base plinth & end pillar
            mb.setMaterial(Materials.concrete(V3(0.84f, 0.81f, 0.75f)))
            mb.addBox(V3(0f, 0.22f, 0f), V3(0.22f, 0.44f, 2.6f))
            mb.addBox(V3(0f, 0.80f, -1.25f), V3(0.30f, 1.60f, 0.30f))
            // Iron rails & vertical pickets
            mb.setMaterial(Materials.darkTrim())
            mb.addBox(V3(0f, 1.44f, 0f), V3(0.08f, 0.06f, 2.55f))
            mb.addBox(V3(0f, 0.56f, 0f), V3(0.08f, 0.06f, 2.55f))
            if (l <= MeshLODLevel.LOD1) {
                val step = if (l == MeshLODLevel.LOD0) 0.24f else 0.48f
                var z = -1.05f
                while (z <= 1.06f) {
                    mb.addBox(V3(0f, 0.98f, z), V3(0.05f, 0.96f, 0.05f))
                    z += step
                }
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 0.80f, 0f), V3(0.20f, 0.80f, 1.3f))
    }

    private fun buildDrainCoverLODs(grp: LODGroup) {
        grp.name = "DrainCover"
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            mb.setMaterial(Materials.darkTrim())
            mb.addBox(V3(0f, 0.02f, 0f), V3(0.65f, 0.04f, 0.85f))
            if (l == MeshLODLevel.LOD0) {
                mb.setMaterial(Materials.steel())
                for (i in -2..2) mb.addBox(V3(0f, 0.045f, i * 0.15f), V3(0.56f, 0.02f, 0.05f))
            }
            grp.lods[l].computeBounds()
        }
    }

    private fun buildBenchLODs(grp: LODGroup) {
        grp.name = "StreetBench"
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            mb.setMaterial(Materials.steel())
            mb.addBox(V3(-0.75f, 0.22f, 0f), V3(0.08f, 0.44f, 0.48f))
            mb.addBox(V3(0.75f, 0.22f, 0f), V3(0.08f, 0.44f, 0.48f))
            mb.setMaterial(Materials.wood(V3(0.46f, 0.28f, 0.14f)))
            mb.addBox(V3(0f, 0.46f, 0.04f), V3(1.70f, 0.06f, 0.46f))
            mb.addBox(V3(0f, 0.78f, -0.18f), V3(1.70f, 0.40f, 0.06f))
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 0.45f, 0f), V3(0.85f, 0.45f, 0.30f))
    }

    private fun buildShopSignLODs(grp: LODGroup) {
        grp.name = "ShopSign"
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            mb.setMaterial(Materials.steel())
            mb.addBox(V3(0f, 3.2f, -0.35f), V3(0.08f, 0.08f, 0.70f))
            mb.setMaterial(Materials.neonSign(V3(0.98f, 0.36f, 0.18f)))
            mb.addBeveledBox(V3(0f, 3.2f, 0.40f), V3(0.18f, 0.85f, 1.35f), 0.03f)
            grp.lods[l].computeBounds()
        }
    }

    private fun buildKhmerStallLODs(grp: LODGroup) {
        grp.name = "khmer_stall"
        grp.lodDistances[0] = 40f; grp.lodDistances[1] = 85f; grp.lodDistances[2] = 150f
        val blueTarp = Materials.carPaint(V3(0.10f, 0.38f, 0.78f))
        val whiteTarp = Materials.concrete(V3(0.95f, 0.96f, 0.98f))
        val redPlastic = Materials.carPaint(V3(0.84f, 0.14f, 0.14f))
        val bluePlastic = Materials.carPaint(V3(0.12f, 0.42f, 0.82f))
        val woodCart = Materials.wood(V3(0.48f, 0.30f, 0.16f))
        val steelFrame = Materials.steel()
        val glassCase = Materials.glass()
        val warmBulb = Materials.neonSign(V3(1.0f, 0.86f, 0.48f))
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            if (l == MeshLODLevel.LOD3) {
                mb.setMaterial(blueTarp)
                mb.addBox(V3(0f, 2.25f, 0f), V3(2.4f, 0.12f, 1.8f))
                mb.setMaterial(woodCart)
                mb.addBox(V3(0f, 0.55f, 0f), V3(1.5f, 0.95f, 0.85f))
                grp.lods[l].computeBounds()
                continue
            }
            // 4 steel canopy posts
            mb.setMaterial(steelFrame)
            for (px in floatArrayOf(-1.05f, 1.05f)) {
                for (pz in floatArrayOf(-0.78f, 0.78f)) {
                    mb.addBox(V3(px, 1.15f, pz), V3(0.05f, 2.30f, 0.05f))
                }
            }
            // Iconic Khmer blue-and-white striped tarp canopy (តង់ខ្មែរ)
            val canopyRot = M4.translate(V3(0f, 2.34f, 0f)) * M4.rotX(0.12f)
            val strips = 6
            val stripW = 2.40f / strips
            for (s in 0 until strips) {
                mb.setMaterial(if (s % 2 == 0) blueTarp else whiteTarp)
                val sx = -1.20f + stripW * (s + 0.5f)
                mb.addBox(V3(sx, 0f, 0f), V3(stripW + 0.01f, 0.05f, 1.95f), canopyRot)
            }
            // Cart base + counter + wheels
            mb.setMaterial(woodCart)
            mb.addBox(V3(0f, 0.56f, -0.10f), V3(1.45f, 0.82f, 0.72f))
            mb.setMaterial(steelFrame)
            mb.addBox(V3(0f, 1.00f, -0.10f), V3(1.52f, 0.06f, 0.78f))
            mb.addCylinder(V3(-0.66f, 0.14f, -0.10f), 0.14f, 0.14f, 0.06f, 8, true, true, M4.rotZ(PI_F * 0.5f))
            mb.addCylinder(V3(0.66f, 0.14f, -0.10f), 0.14f, 0.14f, 0.06f, 8, true, true, M4.rotZ(PI_F * 0.5f))
            // Glass food display cabinet (ទូកញ្ចក់) + warm street bulb
            mb.setMaterial(glassCase)
            mb.addBox(V3(-0.26f, 1.32f, -0.10f), V3(0.76f, 0.58f, 0.56f))
            mb.setMaterial(warmBulb)
            mb.addBox(V3(0f, 2.18f, 0.18f), V3(0.12f, 0.10f, 0.12f))
            if (l <= MeshLODLevel.LOD1) {
                // Red ice cooler box (ធុងទឹកកក) + plastic street stools (កៅអីជ័រ)
                mb.setMaterial(redPlastic)
                mb.addBox(V3(0.95f, 0.24f, -0.25f), V3(0.46f, 0.44f, 0.36f))
                mb.setMaterial(whiteTarp)
                mb.addBox(V3(0.95f, 0.47f, -0.25f), V3(0.48f, 0.04f, 0.38f))
                mb.setMaterial(redPlastic)
                mb.addBox(V3(-0.48f, 0.22f, 0.62f), V3(0.30f, 0.42f, 0.30f))
                mb.setMaterial(bluePlastic)
                mb.addBox(V3(0.22f, 0.22f, 0.65f), V3(0.30f, 0.42f, 0.30f))
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 1.15f, 0f), V3(1.2f, 1.15f, 0.95f))
    }

    /** Khmer cyclo (រទេះចាក់ / pedicab): passenger seat in front under a folding hood, driver pedals behind. */
    private fun buildCycloLODs(grp: LODGroup) {
        grp.name = "khmer_cyclo"
        grp.lodDistances[0] = 35f; grp.lodDistances[1] = 75f; grp.lodDistances[2] = 130f
        val bodyBlue = Materials.carPaint(V3(0.08f, 0.26f, 0.58f))
        val bodyRed = Materials.carPaint(V3(0.72f, 0.10f, 0.12f))
        val hoodCream = Materials.fabric(V3(0.86f, 0.80f, 0.62f))
        val cowhide = Materials.interiorSeat()
        val rubber = Materials.concrete(V3(0.06f, 0.06f, 0.07f))
        val trimGold = Materials.gold()
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            if (l == MeshLODLevel.LOD3) {
                mb.setMaterial(bodyBlue)
                mb.addBox(V3(0f, 0.72f, 0.30f), V3(0.82f, 0.80f, 0.76f))
                mb.setMaterial(hoodCream)
                mb.addBox(V3(0f, 1.30f, 0.36f), V3(0.92f, 0.06f, 0.86f))
                mb.setMaterial(rubber)
                mb.addBox(V3(-0.42f, 0.32f, 0.62f), V3(0.08f, 0.64f, 0.64f))
                mb.addBox(V3(0.42f, 0.32f, 0.62f), V3(0.08f, 0.64f, 0.64f))
                mb.addBox(V3(0f, 0.36f, -0.62f), V3(0.08f, 0.72f, 0.72f))
                grp.lods[l].computeBounds()
                continue
            }
            val wheelSegs = if (l == MeshLODLevel.LOD0) 12 else 8
            fun wheel(x: Float, y: Float, z: Float, r: Float, w: Float) {
                val xf = M4.translate(x, y, z) * M4.rotZ(PI_F * 0.5f)
                mb.setMaterial(rubber)
                mb.addCylinder(V3(0f, -w * 0.5f, 0f), r, r, w, wheelSegs, true, true, xf)
                if (l <= MeshLODLevel.LOD1) {
                    mb.setMaterial(Materials.chrome())
                    mb.addCylinder(V3(0f, -w * 0.60f, 0f), r * 0.32f, r * 0.32f, w * 1.20f, wheelSegs, true, true, xf)
                }
            }
            // Two large front wheels beside the passenger cab, one rear wheel under the driver saddle
            wheel(-0.44f, 0.32f, 0.62f, 0.32f, 0.045f)
            wheel(0.44f, 0.32f, 0.62f, 0.32f, 0.045f)
            wheel(0f, 0.36f, -0.62f, 0.36f, 0.07f)

            // Steel chassis rails and front axle
            mb.setMaterial(Materials.steel())
            mb.addBox(V3(-0.34f, 0.34f, 0.05f), V3(0.05f, 0.05f, 1.30f))
            mb.addBox(V3(0.34f, 0.34f, 0.05f), V3(0.05f, 0.05f, 1.30f))
            mb.addBox(V3(0f, 0.32f, 0.62f), V3(0.88f, 0.045f, 0.05f))
            mb.addBox(V3(0f, 0.40f, -0.10f), V3(0.14f, 0.12f, 0.90f))

            // Lacquered passenger cab (front) with low side panels
            mb.setMaterial(bodyBlue)
            mb.addBeveledBox(V3(0f, 0.43f, 0.38f), V3(0.86f, 0.07f, 0.74f), 0.02f)
            mb.addBeveledBox(V3(-0.45f, 0.60f, 0.38f), V3(0.05f, 0.42f, 0.72f), 0.02f)
            mb.addBeveledBox(V3(0.45f, 0.60f, 0.38f), V3(0.05f, 0.42f, 0.72f), 0.02f)
            mb.addBeveledBox(V3(0f, 0.55f, 0.76f), V3(0.88f, 0.36f, 0.05f), 0.02f)
            // Khmer-style gold trim along the cab sides
            mb.setMaterial(trimGold)
            mb.addBox(V3(-0.48f, 0.82f, 0.38f), V3(0.03f, 0.035f, 0.74f))
            mb.addBox(V3(0.48f, 0.82f, 0.38f), V3(0.03f, 0.035f, 0.74f))
            mb.addBox(V3(0f, 0.74f, 0.79f), V3(0.70f, 0.05f, 0.025f))
            mb.addBox(V3(0f, 0.58f, 0.79f), V3(0.56f, 0.035f, 0.02f))

            // Passenger bench cushion and backrest
            mb.setMaterial(cowhide)
            mb.addBeveledBox(V3(0f, 0.58f, 0.44f), V3(0.76f, 0.13f, 0.46f), 0.03f)
            val backRot = M4.translate(0f, 0.88f, 0.10f) * M4.rotX(-0.14f)
            mb.addBeveledBox(V3(), V3(0.76f, 0.50f, 0.11f), 0.03f, backRot)

            // Folding canvas hood above the passenger with scalloped valance
            mb.setMaterial(hoodCream)
            val hoodZ = 0.40f
            val hoodLen = 0.86f
            val archSegs = if (l == MeshLODLevel.LOD0) 4 else 2
            for (a in 0 until archSegs) {
                val t = -1f + 2f * (a + 0.5f) / archSegs
                val x = t * 0.46f
                val y = 1.44f + 0.10f * (1f - t * t)
                val xf = M4.translate(x, y, hoodZ) * M4.rotZ(-t * 0.38f)
                mb.addBeveledBox(V3(), V3(0.96f / archSegs + 0.02f, 0.045f, hoodLen), 0.015f, xf)
            }
            if (l <= MeshLODLevel.LOD1) {
                mb.addBox(V3(-0.47f, 1.34f, hoodZ), V3(0.03f, 0.13f, hoodLen))
                mb.addBox(V3(0.47f, 1.34f, hoodZ), V3(0.03f, 0.13f, hoodLen))
                mb.addBox(V3(0f, 1.33f, hoodZ + hoodLen * 0.5f), V3(0.92f, 0.12f, 0.03f))
                mb.setMaterial(trimGold)
                mb.addBox(V3(0f, 1.27f, hoodZ + hoodLen * 0.5f + 0.012f), V3(0.90f, 0.03f, 0.02f))
            }
            // Chrome hood support rods
            mb.setMaterial(Materials.chrome())
            for (sx in floatArrayOf(-0.42f, 0.42f)) {
                mb.addCylinder(V3(sx, 0.80f, 0.10f), 0.018f, 0.018f, 0.60f, if (l == MeshLODLevel.LOD0) 7 else 5)
                mb.addCylinder(V3(sx, 0.80f, 0.72f), 0.018f, 0.018f, 0.56f, if (l == MeshLODLevel.LOD0) 7 else 5)
            }

            // Driver saddle, seat post and handlebar behind the cab
            mb.setMaterial(bodyRed)
            mb.addBeveledBox(V3(0f, 0.70f, -0.52f), V3(0.34f, 0.08f, 0.40f), 0.02f)
            mb.setMaterial(cowhide)
            mb.addBeveledBox(V3(0f, 1.00f, -0.52f), V3(0.30f, 0.10f, 0.36f), 0.03f)
            mb.setMaterial(Materials.chrome())
            mb.addCylinder(V3(0f, 0.72f, -0.20f), 0.028f, 0.028f, 0.44f, if (l == MeshLODLevel.LOD0) 8 else 5)
            mb.addBox(V3(0f, 1.15f, -0.20f), V3(0.58f, 0.04f, 0.04f))
            if (l <= MeshLODLevel.LOD1) {
                mb.setMaterial(Materials.darkTrim())
                mb.addBox(V3(-0.30f, 1.15f, -0.20f), V3(0.09f, 0.05f, 0.05f))
                mb.addBox(V3(0.30f, 1.15f, -0.20f), V3(0.09f, 0.05f, 0.05f))
                // Rear mudguard, carrier rack and red tail light
                mb.setMaterial(bodyRed)
                val fenderRot = M4.translate(0f, 0.74f, -0.62f) * M4.rotX(0.18f)
                mb.addBeveledBox(V3(), V3(0.16f, 0.05f, 0.52f), 0.02f, fenderRot)
                mb.setMaterial(Materials.steel())
                mb.addBox(V3(0f, 0.86f, -0.92f), V3(0.40f, 0.04f, 0.26f))
                mb.setMaterial(Materials.brakeLight())
                mb.addBox(V3(0f, 0.80f, -1.02f), V3(0.12f, 0.07f, 0.03f))
            }
            grp.lods[l].computeBounds()
        }
        grp.collision = CollisionBox(V3(0f, 0.80f, 0f), V3(0.52f, 0.80f, 1.10f))
    }

    private fun buildAirplaneLODs(grp: LODGroup) {
        grp.name = "Airplane"
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            val mb = MeshBuilder(grp.lods[l])
            val seg = when (l) { 0 -> 16; 1 -> 12; else -> 8 }
            mb.setMaterial(Materials.carPaint(V3(0.94f, 0.95f, 0.97f)))
            val rotFus = M4.translate(0f, 0f, -6.5f) * M4.rotX(1.5707963f)
            mb.addCylinder(V3(), 1.45f, 1.45f, 13.5f, seg, true, true, rotFus)
            val rotNose = M4.translate(0f, 0f, 7f) * M4.rotX(1.5707963f)
            mb.addCylinder(V3(), 1.45f, 0.28f, 3.6f, seg, true, true, rotNose)
            val rotTail = M4.translate(0f, 0.20f, -10.8f) * M4.rotX(1.5707963f)
            mb.addCylinder(V3(), 0.35f, 1.45f, 4.4f, seg, true, true, rotTail)

            if (l <= MeshLODLevel.LOD1) {
                mb.setMaterial(Materials.carPaint(V3(0.08f, 0.24f, 0.56f)))
                mb.addBox(V3(0f, -1.05f, 0.2f), V3(2.20f, 0.85f, 13f))
                mb.setMaterial(Materials.carPaint(V3(0.80f, 0.14f, 0.16f)))
                mb.addBox(V3(0f, 0.05f, 0.2f), V3(2.94f, 0.22f, 13.2f))
            }
            mb.setMaterial(Materials.glass())
            mb.addBeveledBox(V3(0f, 0.72f, 8.1f), V3(1.55f, 0.58f, 1.45f), 0.08f)
            if (l <= MeshLODLevel.LOD2) {
                mb.setMaterial(Materials.neonSign(V3(0.92f, 0.96f, 1.0f)))
                mb.addBox(V3(0f, 0.38f, 0.1f), V3(2.96f, 0.20f, 11.4f))
            }

            mb.setMaterial(Materials.carPaint(V3(0.86f, 0.88f, 0.91f)))
            for (sx in floatArrayOf(-1f, 1f)) {
                val wingX = M4.translate(sx * 7.2f, -0.35f, -0.6f) * (M4.rotY(sx * -0.34f) * M4.rotZ(sx * 0.07f))
                mb.addBeveledBox(V3(), V3(13.8f, 0.28f, 3.2f), 0.04f, wingX)
                if (l <= MeshLODLevel.LOD1) {
                    val wletX = M4.translate(sx * 13.8f, 0.65f, -2.9f) * M4.rotZ(sx * -0.25f)
                    mb.setMaterial(Materials.carPaint(V3(0.08f, 0.24f, 0.56f)))
                    mb.addBeveledBox(V3(), V3(0.22f, 1.45f, 1.35f), 0.03f, wletX)
                    mb.setMaterial(Materials.alloyRim())
                    val engX = M4.translate(sx * 4.6f, -1.25f, 0.45f) * M4.rotX(1.5707963f)
                    mb.addCylinder(V3(), 0.68f, 0.62f, 2.5f, seg, true, true, engX)
                    mb.setMaterial(Materials.darkTrim())
                    mb.addCylinder(V3(0f, 0f, 0.12f), 0.54f, 0.54f, 2.55f, seg, true, true, engX)
                    mb.setMaterial(Materials.neonSign(V3(0.96f, 0.66f, 0.26f)))
                    mb.addCylinder(V3(0f, 0f, -0.18f), 0.36f, 0.28f, 0.30f, seg, true, true, engX)
                    mb.setMaterial(if (sx < 0f) Materials.brakeLight() else Materials.neonSign(V3(0.14f, 0.96f, 0.28f)))
                    mb.addBox(V3(sx * 13.7f, 0.15f, -2.8f), V3(0.35f, 0.28f, 0.35f))
                    mb.setMaterial(Materials.carPaint(V3(0.86f, 0.88f, 0.91f)))
                }
            }
            for (sx in floatArrayOf(-1f, 1f)) {
                val htailX = M4.translate(sx * 2.6f, 0.35f, -9.8f) * M4.rotY(sx * -0.35f)
                mb.addBeveledBox(V3(), V3(4.6f, 0.20f, 1.75f), 0.03f, htailX)
            }
            mb.setMaterial(Materials.carPaint(V3(0.08f, 0.24f, 0.56f)))
            val vtailX = M4.translate(0f, 2.65f, -9.5f) * M4.rotX(-0.32f)
            mb.addBeveledBox(V3(), V3(0.28f, 3.9f, 2.5f), 0.04f, vtailX)
            mb.setMaterial(Materials.gold())
            mb.addBox(V3(0f, 2.65f, -9.5f), V3(0.32f, 0.85f, 1.15f), vtailX)
            grp.lods[l].computeBounds()
        }
    }

    fun buildAll() {
        buildTreeLODs(props[PropKind.TREE])
        buildStreetLampLODs(props[PropKind.STREET_LAMP])
        buildTrafficLightLODs(props[PropKind.TRAFFIC_LIGHT])
        buildRoadSignLODs(props[PropKind.ROAD_SIGN])
        buildUtilityPoleLODs(props[PropKind.UTILITY_POLE])
        buildBarrierLODs(props[PropKind.BARRIER])
        buildDrainCoverLODs(props[PropKind.DRAIN_COVER])
        buildBenchLODs(props[PropKind.BENCH])
        buildShopSignLODs(props[PropKind.SHOP_SIGN])
        buildPalmTreeLODs(props[PropKind.PALM_TREE])
        buildGrassTuftLODs(props[PropKind.GRASS_TUFT])
        buildShrubLODs(props[PropKind.SHRUB])
        buildKhmerStallLODs(props[PropKind.KHMER_STALL])
        buildCycloLODs(props[PropKind.CYCLO])
        buildFenceLODs(props[PropKind.FENCE])
        buildSugarPalmLODs(props[PropKind.SUGAR_PALM])
        buildFrangipaniLODs(props[PropKind.FRANGIPANI])
        buildFlamboyantLODs(props[PropKind.FLAMBOYANT])
        buildBananaLODs(props[PropKind.BANANA])
        buildBambooLODs(props[PropKind.BAMBOO])
        buildAirplaneLODs(airplane)
    }

    internal fun isInsideBuilding(map: MapData, x: Float, z: Float, radius: Float, tmp: FloatArray): Boolean {
        var hit = false
        map.grid.query(x, z, radius) { bi ->
            if (!hit && pushCircleOutOfPolygon(map, map.buildings[bi], x, z, radius, tmp)) {
                hit = true
            }
        }
        return hit
    }

    private fun insideAnyBuilding(map: MapData, x: Float, z: Float, radius: Float, tmp: FloatArray): Boolean =
        isInsideBuilding(map, x, z, radius, tmp)

    private companion object {
        // Whole-city power lines used to be ~7.7M vertices (24 per wire box) in ONE MeshData, which
        // doubled its backing array to 480 MB and crashed with OutOfMemory. Keep it bounded.
        const val POWER_LINE_MAX_VERTS = 700_000
        const val POWER_LINE_MAX_RADIUS = 1600f
    }

    /** Thin closed triangular-prism cable: 12 vertices instead of the 24 of a box. */
    private fun addCableSegment(b: MeshBuilder, p0: V3, p1: V3, length: Float) {
        val d = p1 - p0
        val dl = sqrt(dot(d, d))
        if (dl < 1e-4f) return
        val dir = d * (1f / dl)
        var side = cross(V3(0f, 1f, 0f), dir)
        val sl = sqrt(dot(side, side))
        side = if (sl < 1e-4f) V3(1f, 0f, 0f) else side * (1f / sl)
        val up = cross(dir, side)
        val ext = (length - dl) * 0.5f
        val a = p0 - dir * ext
        val e = p1 + dir * ext
        val r = 0.016f
        val c0 = up * r
        val c1 = side * (r * 0.866f) - up * (r * 0.5f)
        val c2 = side * (-r * 0.866f) - up * (r * 0.5f)
        b.addQuad(a + c0, e + c0, e + c1, a + c1, normalize(c0 + c1))
        b.addQuad(a + c1, e + c1, e + c2, a + c2, normalize(c1 + c2))
        b.addQuad(a + c2, e + c2, e + c0, a + c0, normalize(c2 + c0))
    }

    fun buildPowerLinesFromProps(
        props: List<PropInstance>,
        outPowerLines: MeshData,
        map: MapData
    ) {
        outPowerLines.clear()
        val poles = ArrayList<PropInstance>()
        for (p in props) {
            if (p.kind == PropKind.UTILITY_POLE &&
                kotlin.math.abs(p.pos.x) < POWER_LINE_MAX_RADIUS &&
                kotlin.math.abs(p.pos.z) < POWER_LINE_MAX_RADIUS
            ) {
                poles.add(p)
            }
        }
        if (poles.size < 2) return
        val plBuilder = MeshBuilder(outPowerLines)
        plBuilder.setMaterial(Materials.darkTrim())
        val tmp = FloatArray(2)
        val cellSize = 42f
        val buckets = HashMap<Long, ArrayList<Int>>(poles.size)
        for (i in poles.indices) {
            val gx = kotlin.math.floor(poles[i].pos.x / cellSize).toInt()
            val gz = kotlin.math.floor(poles[i].pos.z / cellSize).toInt()
            val key = (gx.toLong() shl 32) or (gz.toLong() and 0xFFFFFFFFL)
            buckets.getOrPut(key) { ArrayList(4) }.add(i)
        }
        val connected = HashSet<Long>(poles.size * 2)
        for (i in poles.indices) {
            if (outPowerLines.vertCount >= POWER_LINE_MAX_VERTS) break
            val a = poles[i]
            val gx = kotlin.math.floor(a.pos.x / cellSize).toInt()
            val gz = kotlin.math.floor(a.pos.z / cellSize).toInt()
            var best1 = -1; var bestD1 = 40f * 40f
            var best2 = -1; var bestD2 = 40f * 40f
            for (dz in -1..1) {
                for (dx in -1..1) {
                    val list = buckets[((gx + dx).toLong() shl 32) or ((gz + dz).toLong() and 0xFFFFFFFFL)] ?: continue
                    for (j in list) {
                        if (j == i) continue
                        val b = poles[j]
                        val ddx = b.pos.x - a.pos.x
                        val ddz = b.pos.z - a.pos.z
                        val d2 = ddx * ddx + ddz * ddz
                        if (d2 < 8f * 8f || d2 > 40f * 40f) continue
                        val midX = (a.pos.x + b.pos.x) * 0.5f
                        val midZ = (a.pos.z + b.pos.z) * 0.5f
                        if (insideAnyBuilding(map, midX, midZ, 0.5f, tmp) || map.isOnRoad(midX, midZ, 0.35f)) continue
                        if (d2 < bestD1) {
                            bestD2 = bestD1; best2 = best1
                            bestD1 = d2; best1 = j
                        } else if (d2 < bestD2) {
                            // Prefer opposite direction for second neighbor (collinear along street)
                            val a1 = poles[best1]
                            val dot = (a1.pos.x - a.pos.x) * ddx + (a1.pos.z - a.pos.z) * ddz
                            if (dot < 0f) {
                                bestD2 = d2; best2 = j
                            }
                        }
                    }
                }
            }
            for (j in intArrayOf(best1, best2)) {
                if (j < 0) continue
                val lo = min(i, j); val hi = max(i, j)
                val edgeKey = (lo.toLong() shl 32) or (hi.toLong() and 0xFFFFFFFFL)
                if (!connected.add(edgeKey)) continue
                val b = poles[j]
                val ddx = b.pos.x - a.pos.x
                val ddz = b.pos.z - a.pos.z
                val dist = sqrt(ddx * ddx + ddz * ddz)
                val sagDepth = clampf(dist * 0.018f, 0.22f, 0.55f)
                val paX = cos(a.yaw); val paZ = -sin(a.yaw)
                val pbX = cos(b.yaw); val pbZ = -sin(b.yaw)
                val alignSign = if (paX * pbX + paZ * pbZ >= 0f) 1f else -1f
                val ayBase = map.terrainY(a.pos.x, a.pos.z)
                val byBase = map.terrainY(b.pos.x, b.pos.z)
                val segs = 3
                for ((wireY, wOff) in arrayOf(
                    7.68f to -0.68f, 7.68f to 0f, 7.68f to 0.68f,
                    6.88f to -0.46f, 6.88f to 0.46f
                )) {
                    val x0 = a.pos.x + paX * wOff
                    val z0 = a.pos.z + paZ * wOff
                    val x1 = b.pos.x + pbX * (wOff * alignSign)
                    val z1 = b.pos.z + pbZ * (wOff * alignSign)
                    for (sg in 0 until segs) {
                        val u0 = sg.toFloat() / segs
                        val u1 = (sg + 1).toFloat() / segs
                        val sag0 = 4f * u0 * (1f - u0) * sagDepth
                        val sag1 = 4f * u1 * (1f - u1) * sagDepth
                        val p0 = V3(lerpf(x0, x1, u0), lerpf(ayBase, byBase, u0) + wireY - sag0, lerpf(z0, z1, u0))
                        val p1 = V3(lerpf(x0, x1, u1), lerpf(ayBase, byBase, u1) + wireY - sag1, lerpf(z0, z1, u1))
                        val sd = p1 - p0
                        val sLen = sqrt(dot(sd, sd))
                        addCableSegment(plBuilder, p0, p1, sLen + 0.02f)
                    }
                }
            }
        }
        outPowerLines.computeBounds()
    }

    fun populateFromMap(
        map: MapData,
        outProps: MutableList<PropInstance>,
        outPowerLines: MeshData,
        outBridges: MeshData
    ) {
        outProps.clear()
        outPowerLines.clear()
        outBridges.clear()
        val plBuilder = MeshBuilder(outPowerLines)
        val brBuilder = MeshBuilder(outBridges)
        val tmp = FloatArray(2)

        var rng = 0x51A7F00DL
        fun rnd(): Float {
            rng = (rng * 1664525L + 1013904223L) and 0xFFFFFFFFL
            return (rng and 0xFFFFL).toFloat() / 65535f
        }

        for (ri in map.roads.indices) {
            val r = map.roads[ri]
            if (r.ptCount < 2 || (r.flags and 1) != 0) continue
            val isMajor = r.cls <= RoadClass.SECONDARY
            val roadHalfW = map.roadWidth(r.cls) * 0.5f
            var prevPoleTop: V3? = null

            for (pi in 0 until r.ptCount - 1) {
                val i0 = r.firstPt + pi
                val i1 = i0 + 1
                val ax = map.roadPtsX[i0]; val az = map.roadPtsZ[i0]
                val bx = map.roadPtsX[i1]; val bz = map.roadPtsZ[i1]
                val dx = bx - ax; val dz = bz - az
                val segLen = sqrt(dx * dx + dz * dz)
                if (segLen < 4f) continue

                val yaw = atan2(dx, dz)
                val nx = -dz / segLen
                val nz = dx / segLen

                if (r.cls <= RoadClass.RESIDENTIAL) {
                    val step = if (isMajor) 28f else 42f
                    val n = (segLen / step).toInt()
                    for (k in 0 until n) {
                        val t = (k + 0.5f) / max(1, n)
                        val px = lerpf(ax, bx, t)
                        val pz = lerpf(az, bz, t)
                        val side = if (((k + ri) and 1) != 0) 1f else -1f
                        val curbOff = roadHalfW + 1.55f
                        val cx = px + nx * curbOff * side
                        val cz = pz + nz * curbOff * side
                        val treeOff = roadHalfW + 3.45f
                        val tx = px + nx * treeOff * side
                        val tz = pz + nz * treeOff * side

                        if (!insideAnyBuilding(map, cx, cz, 1.6f, tmp) && !map.isOnRoad(cx, cz, 1.35f) && !map.inWater(cx, cz)) {
                            if (isMajor && ((k + ri) % 2 == 0)) {
                                outProps.add(PropInstance(PropKind.STREET_LAMP, V3(cx, 0f, cz), yaw + (if (side < 0f) PI_F else 0f), 1f))
                            }
                            if ((k + ri) % 4 == 0) {
                                val dp = V3(px + nx * (roadHalfW - 0.45f) * side, 0f, pz + nz * (roadHalfW - 0.45f) * side)
                                outProps.add(PropInstance(PropKind.DRAIN_COVER, dp, yaw, 1f))
                            }
                        }
                        if (!insideAnyBuilding(map, tx, tz, 2.4f, tmp) && !map.isOnRoad(tx, tz, 2.65f) && !map.inWater(tx, tz)) {
                            if (isMajor && ((k + ri) % 3 == 1)) {
                                outProps.add(PropInstance(PropKind.PALM_TREE, V3(tx, 0f, tz), rnd() * 6.28f, 0.88f + rnd() * 0.30f))
                            } else if (!(isMajor && ((k + ri) % 2 == 0)) && rnd() < 0.85f) {
                                val kind = if (rnd() < 0.25f) PropKind.PALM_TREE else PropKind.TREE
                                outProps.add(PropInstance(kind, V3(tx, 0f, tz), rnd() * 6.28f, 0.85f + rnd() * 0.35f))
                            }
                        }
                        if (kotlin.math.abs(px) < 1800f && kotlin.math.abs(pz) < 1800f && ((k + ri) % 4 == 2) && !(isMajor && ((k + ri) % 2 == 0))) {
                            val sx = px + nx * (roadHalfW + 1.55f) * side
                            val sz = pz + nz * (roadHalfW + 1.55f) * side
                            if (!insideAnyBuilding(map, sx, sz, 1.25f, tmp) && !map.isOnRoad(sx, sz, 0.85f) && !map.inWater(sx, sz)) {
                                outProps.add(PropInstance(PropKind.KHMER_STALL, V3(sx, 0.14f, sz), yaw + (if (side < 0f) PI_F * 0.5f else -PI_F * 0.5f), 0.96f + rnd() * 0.14f))
                            }
                        }
                        if (kotlin.math.abs(px) < 1800f && kotlin.math.abs(pz) < 1800f && !isMajor && ((k + ri) % 7 == 3)) {
                            val fx = px + nx * (roadHalfW + 1.05f) * side
                            val fz = pz + nz * (roadHalfW + 1.05f) * side
                            if (!insideAnyBuilding(map, fx, fz, 0.55f, tmp) && !map.isOnRoad(fx, fz, 0.40f) && !map.inWater(fx, fz)) {
                                outProps.add(PropInstance(PropKind.FENCE, V3(fx, 0f, fz), yaw, 1f))
                            }
                        }
                        if (isMajor && ((k + ri) % 6 == 1)) {
                            val bx = px + nx * (roadHalfW + 1.45f) * side
                            val bz = pz + nz * (roadHalfW + 1.45f) * side
                            if (!insideAnyBuilding(map, bx, bz, 0.95f, tmp) && !map.isOnRoad(bx, bz, 0.65f) && !map.inWater(bx, bz)) {
                                outProps.add(PropInstance(PropKind.BENCH, V3(bx, 0f, bz), yaw + (if (side < 0f) PI_F * 0.5f else -PI_F * 0.5f), 1f))
                            }
                        }
                    }
                }
                if (isMajor && pi == 0 && segLen > 8f) {
                    val stepBack = min(6.5f, segLen * 0.22f)
                    val tx = ax + (dx / segLen) * stepBack + nx * (roadHalfW + 1.55f)
                    val tz = az + (dz / segLen) * stepBack + nz * (roadHalfW + 1.55f)
                    if (!insideAnyBuilding(map, tx, tz, 1.8f, tmp) && !map.isOnRoad(tx, tz, 1.45f) && !map.inWater(tx, tz)) {
                        outProps.add(PropInstance(PropKind.TRAFFIC_LIGHT, V3(tx, 0f, tz), yaw, 1f))
                    }
                }
                if (r.cls == RoadClass.TRUNK && pi % 5 == 0) {
                    val bx0 = ax + nx * (roadHalfW + 0.65f)
                    val bz0 = az + nz * (roadHalfW + 0.65f)
                    if (!map.isOnRoad(bx0, bz0, 0.35f)) {
                        outProps.add(PropInstance(PropKind.BARRIER, V3(bx0, 0f, bz0), yaw, 1f))
                    }
                }
                if (r.cls <= RoadClass.TERTIARY && pi % 6 == 1) {
                    val sx0 = ax - nx * (roadHalfW + 1.45f)
                    val sz0 = az - nz * (roadHalfW + 1.45f)
                    if (!insideAnyBuilding(map, sx0, sz0, 1.5f, tmp) && !map.isOnRoad(sx0, sz0, 1.25f) && !map.inWater(sx0, sz0)) {
                        outProps.add(PropInstance(PropKind.ROAD_SIGN, V3(sx0, 0f, sz0), yaw, 1f))
                    }
                }
            }


            // Continuous utility poles & connected multi-wire power lines along the entire road
            if (r.cls >= RoadClass.PRIMARY && r.cls <= RoadClass.RESIDENTIAL) {
                val poleSpacing = 20f
                var distAccum = 10f
                var lastPolePos: V3? = null
                for (pi in 0 until r.ptCount - 1) {
                    val i0 = r.firstPt + pi
                    val i1 = i0 + 1
                    val ax = map.roadPtsX[i0]; val az = map.roadPtsZ[i0]
                    val bx = map.roadPtsX[i1]; val bz = map.roadPtsZ[i1]
                    val dx = bx - ax; val dz = bz - az
                    val segLen = sqrt(dx * dx + dz * dz)
                    if (segLen < 1f) continue
                    val yaw = atan2(dx, dz)
                    val nx = -dz / segLen
                    val nz = dx / segLen
                    var s = distAccum
                    while (s <= segLen) {
                        val t = s / segLen
                        val px = lerpf(ax, bx, t)
                        val pz = lerpf(az, bz, t)
                        val poleX = px + nx * (roadHalfW + 2.05f)
                        val poleZ = pz + nz * (roadHalfW + 2.05f)
                        if (!insideAnyBuilding(map, poleX, poleZ, 1.3f, tmp) &&
                            !map.isOnRoad(poleX, poleZ, 1.85f) &&
                            !map.inWater(poleX, poleZ) &&
                            hypot(poleX, poleZ) > 36f
                        ) {
                            val polePos = V3(poleX, 0f, poleZ)
                            outProps.add(PropInstance(PropKind.UTILITY_POLE, polePos, yaw, 1f))
                            val prev = lastPolePos
                            if (prev != null) {
                                val d = polePos - prev
                                val dist = sqrt(dot(d, d))
                                val midX = (prev.x + polePos.x) * 0.5f
                                val midZ = (prev.z + polePos.z) * 0.5f
                                if (dist > 4f && dist < 34f &&
                                    outPowerLines.vertCount < POWER_LINE_MAX_VERTS &&
                                    hypot(midX, midZ) < POWER_LINE_MAX_RADIUS &&
                                    !map.isOnRoad(midX, midZ, 0.45f) && !insideAnyBuilding(map, midX, midZ, 0.5f, tmp)) {
                                    plBuilder.setMaterial(Materials.darkTrim())
                                    val cableYaw = atan2(d.x, d.z)
                                    val perpX = cos(cableYaw)
                                    val perpZ = -sin(cableYaw)
                                    val sagDepth = clampf(dist * 0.020f, 0.28f, 0.65f)
                                    val segs = 2
                                    for ((wireY, wOff) in arrayOf(
                                        7.68f to -0.68f, 7.68f to 0f, 7.68f to 0.68f,
                                        6.88f to -0.46f, 6.88f to 0.46f
                                    )) {
                                        val ox = perpX * wOff
                                        val oz = perpZ * wOff
                                        for (sg in 0 until segs) {
                                            val u0 = sg.toFloat() / segs
                                            val u1 = (sg + 1).toFloat() / segs
                                            val sag0 = 4f * u0 * (1f - u0) * sagDepth
                                            val sag1 = 4f * u1 * (1f - u1) * sagDepth
                                            val p0 = V3(prev.x + d.x * u0 + ox, wireY - sag0, prev.z + d.z * u0 + oz)
                                            val p1 = V3(prev.x + d.x * u1 + ox, wireY - sag1, prev.z + d.z * u1 + oz)
                                            val sd = p1 - p0
                                            val sLen = sqrt(dot(sd, sd))
                                            val sMid = (p0 + p1) * 0.5f
                                            val pitch = -atan2(sd.y, max(0.01f, hypot(sd.x, sd.z)))
                                            addCableSegment(plBuilder, p0, p1, sLen + 0.04f)
                                        }
                                    }
                                }
                            }
                            lastPolePos = polePos
                        } else {
                            lastPolePos = null
                        }
                        s += poleSpacing
                    }
                    distAccum = s - segLen
                }
            }

        }

        for (bi in map.bridgeSegs.indices) {
            val seg = map.bridgeSegs[bi]
            val dx = seg.bx - seg.ax
            val dz = seg.bz - seg.az
            val segLen = hypot(dx, dz)
            if (segLen < 0.3f) continue
            val yaw = atan2(dx, dz)
            val midY = (seg.ya + seg.yb) * 0.5f
            val dy = seg.yb - seg.ya
            val len3d = hypot(segLen, dy)
            val pitch = -atan2(dy, segLen)
            val rot = M4.translate((seg.ax + seg.bx) * 0.5f, midY, (seg.az + seg.bz) * 0.5f) * (M4.rotY(yaw) * M4.rotX(pitch))
            if (seg.elevated) {
                brBuilder.setMaterial(Materials.concrete(V3(0.52f, 0.53f, 0.54f)))
                brBuilder.addBox(V3(0f, -0.275f, 0f), V3(seg.halfW * 2.10f, 0.55f, len3d + 0.4f), rot)
                // Asphalt road deck, lane lines and concrete parapet on top of the bridge box girder
                val roadW = min(seg.halfW * 2f - 0.42f, seg.halfW * 1.86f)
                brBuilder.setMaterial(Materials.asphalt())
                brBuilder.addBox(V3(0f, 0.012f, 0f), V3(roadW, 0.024f, len3d + 0.25f), rot)
                val paintWhite = PbrMat(V3(0.93f, 0.93f, 0.90f), 0.72f, 0f, 0.94f, 0f)
                val paintYellow = PbrMat(V3(0.92f, 0.74f, 0.16f), 0.72f, 0f, 0.94f, 0f)
                brBuilder.setMaterial(paintWhite)
                val edgeX = roadW * 0.5f - 0.30f
                brBuilder.addBox(V3(-edgeX, 0.030f, 0f), V3(0.12f, 0.008f, len3d), rot)
                brBuilder.addBox(V3(edgeX, 0.030f, 0f), V3(0.12f, 0.008f, len3d), rot)
                if (roadW >= 7.0f) {
                    val laneX = roadW * 0.25f
                    var dz = -len3d * 0.5f + 1.0f
                    while (dz + 3.4f < len3d * 0.5f) {
                        brBuilder.addBox(V3(-laneX, 0.030f, dz + 1.7f), V3(0.12f, 0.008f, 3.4f), rot)
                        brBuilder.addBox(V3(laneX, 0.030f, dz + 1.7f), V3(0.12f, 0.008f, 3.4f), rot)
                        dz += 9.0f
                    }
                }
                brBuilder.setMaterial(paintYellow)
                brBuilder.addBox(V3(-0.20f, 0.030f, 0f), V3(0.10f, 0.008f, len3d), rot)
                brBuilder.addBox(V3(0.20f, 0.030f, 0f), V3(0.10f, 0.008f, len3d), rot)
                // Low concrete parapet under the steel rail
                brBuilder.setMaterial(Materials.concrete(V3(0.60f, 0.60f, 0.58f)))
                brBuilder.addBox(V3(-seg.halfW, 0.20f, 0f), V3(0.24f, 0.40f, len3d), rot)
                brBuilder.addBox(V3(seg.halfW, 0.20f, 0f), V3(0.24f, 0.40f, len3d), rot)
                if (seg.ya > 1.2f && (bi % 2 == 0)) {
                    brBuilder.setMaterial(Materials.concrete(V3(0.58f, 0.58f, 0.56f)))
                    brBuilder.addCylinder(V3(seg.ax, 0f, seg.az), 0.75f, 0.65f, seg.ya - 0.1f, 8)
                }
            }
            brBuilder.setMaterial(Materials.steel())
            brBuilder.addBox(V3(-seg.halfW, 0.48f, 0f), V3(0.18f, 0.80f, len3d), rot)
            brBuilder.addBox(V3(seg.halfW, 0.48f, 0f), V3(0.18f, 0.80f, len3d), rot)
        }

        // Landscaped royal palms, leafy trees, and park benches circling Independence Monument plaza (r = 30m..40m)
        for (i in 0 until 12) {
            val ang = i * (TWO_PI_F / 12f) + 0.22f
            val rr = 34.5f
            val pxp = kotlin.math.cos(ang) * rr
            val pzp = kotlin.math.sin(ang) * rr
            if (!map.isOnRoad(pxp, pzp, 2.2f)) {
                val pKind = if (i % 2 == 0) PropKind.PALM_TREE else PropKind.TREE
                outProps.add(PropInstance(pKind, V3(pxp, 0f, pzp), ang + 1.1f, if (pKind == PropKind.PALM_TREE) 1.05f else 0.95f))
                val sr = 32.0f
                val sxp = kotlin.math.cos(ang) * sr
                val szp = kotlin.math.sin(ang) * sr
                if (!map.isOnRoad(sxp, szp, 1.2f)) {
                    outProps.add(PropInstance(PropKind.SHRUB, V3(sxp, 0f, szp), ang, 1.25f))
                }
            }
            if (i % 3 == 0) {
                val br = 28.5f
                val bxp = kotlin.math.cos(ang) * br
                val bzp = kotlin.math.sin(ang) * br
                if (!map.isOnRoad(bxp, bzp, 1.5f)) {
                    outProps.add(PropInstance(PropKind.BENCH, V3(bxp, 0f, bzp), ang + PI_F * 0.5f, 1f))
                }
            }
        }

        // Roadside grass tufts along boulevards and residential streets
        for (ri in map.roads.indices) {
            val r = map.roads[ri]
            if (r.ptCount < 2 || r.cls > RoadClass.RESIDENTIAL) continue
            val roadHalfW = map.roadWidth(r.cls) * 0.5f
            for (pi in 0 until r.ptCount - 1) {
                val i0 = r.firstPt + pi
                val i1 = i0 + 1
                val ax = map.roadPtsX[i0]; val az = map.roadPtsZ[i0]
                val bx = map.roadPtsX[i1]; val bz = map.roadPtsZ[i1]
                val dx = bx - ax; val dz = bz - az
                val segLen = sqrt(dx * dx + dz * dz)
                if (segLen < 8f) continue
                val nx = -dz / segLen
                val nz = dx / segLen
                val grassStep = if (r.cls <= RoadClass.SECONDARY) 3.4f else 6.5f
                val gn = (segLen / grassStep).toInt()
                for (k in 0 until gn) {
                    if (rnd() > 0.88f) continue
                    val t = (k + rnd()) / max(1, gn)
                    val px = lerpf(ax, bx, t)
                    val pz = lerpf(az, bz, t)
                    val side = if (((k + ri) and 1) != 0) 1f else -1f
                    val off = roadHalfW + 2.85f + rnd() * 2.6f
                    val gx = px + nx * off * side
                    val gz = pz + nz * off * side
                    if (hypot(gx, gz) > 30f && !insideAnyBuilding(map, gx, gz, 1.4f, tmp) && !map.isOnRoad(gx, gz, 2.55f) && !map.inWater(gx, gz)) {
                        outProps.add(PropInstance(PropKind.GRASS_TUFT, V3(gx, 0f, gz), rnd() * 6.28f, 0.60f + rnd() * 1.55f))
                        if (r.cls <= RoadClass.PRIMARY && (k % 4 == 0) && !insideAnyBuilding(map, gx, gz, 1.3f, tmp) && !map.isOnRoad(gx, gz, 2.0f)) {
                            outProps.add(PropInstance(PropKind.SHRUB, V3(gx, 0f, gz), rnd() * 6.28f, 0.95f + rnd() * 0.45f))
                        }
                    }
                }
            }
        }

        // Lush park grass, palms, shade trees, benches, and park lamps in Phnom Penh's major parks
        val parkCenters = arrayOf(
            doubleArrayOf(11.55638, 104.92821, 38.0, 80.0, 6.0),  // Independence Monument roundabout lawn
            doubleArrayOf(11.55656, 104.93086, 42.0, 95.0, 14.0), // Neak Banh Tuek Park
            doubleArrayOf(11.55860, 104.93290, 68.0, 160.0, 26.0),// Wat Botum Park
            doubleArrayOf(11.56480, 104.93280, 54.0, 110.0, 18.0),// Royal Palace / Sisowath Quay Riverfront Park
            doubleArrayOf(11.57610, 104.92310, 48.0, 95.0, 18.0), // Wat Phnom Park
            doubleArrayOf(11.55580, 104.93580, 64.0, 140.0, 22.0),// Samdech Hun Sen Park (NagaWorld)
            doubleArrayOf(11.57180, 104.91460, 36.0, 65.0, 12.0), // Two Deer Park (Kdan Pi)
            doubleArrayOf(11.55860, 104.91220, 58.0, 75.0, 12.0)  // Olympic Stadium Lawns
        )
        val parkXZ = FloatArray(2)
        for (pk in parkCenters) {
            map.worldFromLatLon(pk[0], pk[1], parkXZ)
            val rad = pk[2].toFloat()
            val grassCount = pk[3].toInt() * 3
            val treeCount = pk[4].toInt()
            for (i in 0 until grassCount) {
                val ang = rnd() * TWO_PI_F
                val minR = if (pk[2] <= 40.0) 30.5f else 14f
                val dist = minR + sqrt(rnd()) * max(2f, rad - minR)
                val gx = parkXZ[0] + kotlin.math.cos(ang) * dist
                val gz = parkXZ[1] + kotlin.math.sin(ang) * dist
                if (!insideAnyBuilding(map, gx, gz, 1.0f, tmp) && !map.isOnRoad(gx, gz, 0.65f) && !map.inWater(gx, gz)) {
                    outProps.add(PropInstance(PropKind.GRASS_TUFT, V3(gx, 0f, gz), rnd() * 6.28f, 0.60f + rnd() * 1.60f))
                    if ((i and 1) == 0) {
                        val ox = gx + (rnd() - 0.5f) * 2.2f
                        val oz = gz + (rnd() - 0.5f) * 2.2f
                        if (!map.isOnRoad(ox, oz, 0.65f) && !map.inWater(ox, oz)) {
                            outProps.add(PropInstance(PropKind.GRASS_TUFT, V3(ox, 0f, oz), rnd() * 6.28f, 0.50f + rnd() * 1.25f))
                        }
                    }
                }
            }
            for (i in 0 until treeCount) {
                val ang = i * (TWO_PI_F / max(1, treeCount)) + rnd() * 0.35f
                val dist = 16f + rnd() * (rad - 18f)
                val tx = parkXZ[0] + kotlin.math.cos(ang) * dist
                val tz = parkXZ[1] + kotlin.math.sin(ang) * dist
                if (!insideAnyBuilding(map, tx, tz, 2.2f, tmp) && !map.isOnRoad(tx, tz, 1.4f) && !map.inWater(tx, tz)) {
                    val pKind = if (i % 3 == 0) PropKind.PALM_TREE else PropKind.TREE
                    outProps.add(PropInstance(pKind, V3(tx, 0f, tz), rnd() * 6.28f, 0.90f + rnd() * 0.35f))
                    if (i % 2 == 0) {
                        outProps.add(PropInstance(PropKind.SHRUB, V3(tx + 1.8f, 0f, tz + 1.1f), rnd() * 6.28f, 0.85f + rnd() * 0.45f))
                    }
                    if (i % 3 == 1) {
                        outProps.add(PropInstance(PropKind.BENCH, V3(tx + 2.2f, 0f, tz), ang + PI_F * 0.5f, 1f))
                    } else if (i % 4 == 2) {
                        outProps.add(PropInstance(PropKind.STREET_LAMP, V3(tx - 2.0f, 0f, tz), ang, 1f))
                    }
                }
            }
            // Dense manicured flowering shrubs in inner & outer park rings
            val shrubRing = max(24, treeCount * 2)
            for (i in 0 until shrubRing) {
                val ang = i * (TWO_PI_F / shrubRing) + 0.15f
                val sDist = if (pk[2] <= 40.0) (31.5f + (i % 2) * 3.5f) else (rad * (if (i % 2 == 0) 0.30f else 0.54f))
                val sx = parkXZ[0] + kotlin.math.cos(ang) * sDist
                val sz = parkXZ[1] + kotlin.math.sin(ang) * sDist
                if (!insideAnyBuilding(map, sx, sz, 1.2f, tmp) && !map.isOnRoad(sx, sz, 0.9f) && !map.inWater(sx, sz)) {
                    outProps.add(PropInstance(PropKind.SHRUB, V3(sx, 0f, sz), rnd() * 6.28f, 1.05f + rnd() * 0.50f))
                }
            }
        }

        // Scenic riverfront promenade props along map.waters (tall palms, vintage lamps, shrubs, benches)
        for (w in map.waters) {
            if (w.ptCount < 3) continue
            for (k in 0 until w.ptCount) {
                val i0 = w.firstPt + k
                val i1 = w.firstPt + ((k + 1) % w.ptCount)
                val ax = map.waterPtsX[i0]; val az = map.waterPtsZ[i0]
                val bx = map.waterPtsX[i1]; val bz = map.waterPtsZ[i1]
                val segLen = hypot(bx - ax, bz - az)
                if (segLen < 8f) continue
                val dx = (bx - ax) / segLen
                val dz = (bz - az) / segLen
                var nx = -dz; var nz = dx
                val mx = 0.5f * (ax + bx); val mz = 0.5f * (az + bz)
                if (map.inWater(mx + nx * 2.5f, mz + nz * 2.5f)) {
                    nx = -nx; nz = -nz
                }
                if (map.inWater(mx + nx * 2.5f, mz + nz * 2.5f)) continue

                val riverYaw = atan2(dx, dz)
                val step = 22f
                val count = (segLen / step).toInt()
                for (s in 0 until count) {
                    val t = (s + 0.5f) / max(1, count)
                    val px = lerpf(ax, bx, t)
                    val pz = lerpf(az, bz, t)
                    if (map.onBridge(px, pz)) continue

                    // Tall riverside palm tree on the red-brick promenade (2.8m inland)
                    val palmX = px + nx * 2.8f
                    val palmZ = pz + nz * 2.8f
                    if (!map.inWater(palmX, palmZ) && !map.onBridge(palmX, palmZ) && !map.isOnRoad(palmX, palmZ, 1.5f) && !insideAnyBuilding(map, palmX, palmZ, 1.8f, tmp)) {
                        outProps.add(PropInstance(PropKind.PALM_TREE, V3(palmX, 0.16f, palmZ), rnd() * 6.28f, 1.05f + rnd() * 0.32f))
                    }

                    // Street lamp & manicured shrub along the seawall
                    val lampX = px + nx * 1.15f
                    val lampZ = pz + nz * 1.15f
                    if (!map.inWater(lampX, lampZ) && !map.isOnRoad(lampX, lampZ, 1.2f) && !insideAnyBuilding(map, lampX, lampZ, 1.4f, tmp)) {
                        if (s % 2 == 0) {
                            outProps.add(PropInstance(PropKind.STREET_LAMP, V3(lampX, 0.16f, lampZ), riverYaw, 1f))
                        } else {
                            // Keep riverfront stone promenade clean (lamps & palms only)
                        }
                        if (s % 3 == 1) {
                            outProps.add(PropInstance(PropKind.BENCH, V3(px + nx * 3.8f, 0.16f, pz + nz * 3.8f), riverYaw + PI_F * 0.5f, 1f))
                        }
                    }
                }
            }
        }

                // Overlapping OSM roads and park rings can generate duplicate trees at the same spot.
        // Keep the first tree and drop any later tree closer than 2.0 m so no two trees overlap.
        run {
            val cell = 3.0f
            val occ = HashMap<Long, ArrayList<PropInstance>>()
            fun key(x: Float, z: Float): Long {
                val gx = kotlin.math.floor(x / cell).toLong()
                val gz = kotlin.math.floor(z / cell).toLong()
                return (gx shl 32) xor (gz and 0xFFFFFFFFL)
            }
            val it = outProps.iterator()
            while (it.hasNext()) {
                val p = it.next()
                val isTree = when (p.kind) {
                    PropKind.TREE, PropKind.PALM_TREE, PropKind.SUGAR_PALM, PropKind.FLAMBOYANT,
                    PropKind.FRANGIPANI, PropKind.BANANA, PropKind.BAMBOO -> true
                    else -> false
                }
                if (!isTree) continue
                val gx = kotlin.math.floor(p.pos.x / cell).toLong()
                val gz = kotlin.math.floor(p.pos.z / cell).toLong()
                var near = false
                for (dx in -1..1) for (dz in -1..1) {
                    val list = occ[((gx + dx) shl 32) xor ((gz + dz) and 0xFFFFFFFFL)] ?: continue
                    for (q in list) {
                        val ddx = q.pos.x - p.pos.x; val ddz = q.pos.z - p.pos.z
                        if (ddx * ddx + ddz * ddz < 2.0f * 2.0f) { near = true; break }
                    }
                    if (near) break
                }
                if (near) {
                    it.remove()
                } else {
                    occ.getOrPut(key(p.pos.x, p.pos.z)) { ArrayList(4) }.add(p)
                }
            }
        }

        for (i in outProps.indices) {
            val p = outProps[i]
            val isVeg = when (p.kind) {
                PropKind.TREE, PropKind.PALM_TREE, PropKind.SUGAR_PALM, PropKind.FLAMBOYANT,
                PropKind.FRANGIPANI, PropKind.BANANA, PropKind.BAMBOO -> true
                else -> false
            }
            if (!isVeg) continue
            val ty = map.terrainY(p.pos.x, p.pos.z)
            val dy = p.pos.y - ty
            // Keep deliberate 0.16m promenade deck offsets, but never leave trees floating
            // above sloping beach/hill ground or sunk into it.
            if (dy > 0.35f || dy < -0.05f) {
                outProps[i] = PropInstance(p.kind, V3(p.pos.x, ty + 0.02f, p.pos.z), p.yaw, p.scale)
            }
        }
        outPowerLines.computeBounds()
        outBridges.computeBounds()
    }

    /**
     * Parks Khmer cyclos (រទេះចាក់) on the pavement around the Riverside, old-town markets,
     * Royal Palace, Wat Phnom, Central Market and Wat Botum, where cyclo drivers wait for fares in real Phnom Penh.
     * Call after populateFromMap().
     */
    fun populateKhmerCyclos(map: MapData, outProps: MutableList<PropInstance>) {
        // lat, lon, how many cyclos to park around each real anchor
        val anchors = floatArrayOf(
            11.5690f, 104.9325f, 6f,   // Sisowath Quay Riverside
            11.5655f, 104.9328f, 6f,   // Riverside promenade south
            11.5720f, 104.9297f, 5f,   // Night Market / Old Market
            11.5600f, 104.9333f, 5f,   // Wat Botum riverside
            11.5700f, 104.9283f, 6f,   // Phsar Kandal
            11.5641f, 104.9313f, 5f,   // Royal Palace front
            11.5752f, 104.9246f, 5f,   // Wat Phnom / Post Office
            11.5698f, 104.9201f, 6f,   // Central Market
            11.5559f, 104.9292f, 5f,   // Independence Monument
            11.5560f, 104.9345f, 4f    // Hun Sen Park / NagaWorld
        )
        var rng = 0x2C710CE7L
        fun rnd(): Float {
            rng = (rng * 1664525L + 1013904223L) and 0xFFFFFFFFL
            return (rng and 0xFFFFL).toFloat() / 65535f
        }
        val xz = FloatArray(2)
        val tmp = FloatArray(2)
        var a = 0
        while (a + 2 < anchors.size) {
            map.worldFromLatLon(anchors[a].toDouble(), anchors[a + 1].toDouble(), xz)
            val want = anchors[a + 2].toInt()
            var placed = 0
            var tries = 0
            while (placed < want && tries < 90) {
                tries++
                val ang = rnd() * TWO_PI_F
                val rad = 8f + rnd() * 26f
                val x = xz[0] + cos(ang) * rad
                val z = xz[1] + sin(ang) * rad
                if (map.inWater(x, z) || map.isOnRoad(x, z, 0.7f)) continue
                if (insideAnyBuilding(map, x, z, 0.7f, tmp)) continue
                outProps.add(PropInstance(PropKind.CYCLO, V3(x, map.terrainY(x, z), z), rnd() * TWO_PI_F, 0.96f + rnd() * 0.10f))
                placed++
            }
            a += 3
        }
    }

    /**
     * Location-aware Phnom Penh vegetation, placed after populateFromMap()/populateKhmerCyclos().
     * Species follow the real city: Borassus sugar palms (ត្នោត) on boulevards and the outskirts,
     * flame trees (ដើមអង្គរក្រោម) and frangipani (ចំប៉ី) around pagodas, parks and the Royal Palace,
     * banana clumps (ចេក) in residential yards and bamboo groves (ឫស្សី) on the fringe.
     */
    fun populateKhmerVegetation(map: MapData, outProps: MutableList<PropInstance>) {
        var rng = 0x53A2F00DL
        fun rnd(): Float {
            rng = (rng * 1664525L + 1013904223L) and 0xFFFFFFFFL
            return (rng and 0xFFFFL).toFloat() / 65535f
        }
        val xz = FloatArray(2)
        val tmp = FloatArray(2)
        var added = 0
        val budget = 3200
        fun isTreeKind(k: Int): Boolean = when (k) {
            PropKind.TREE, PropKind.PALM_TREE, PropKind.SUGAR_PALM, PropKind.FLAMBOYANT,
            PropKind.FRANGIPANI, PropKind.BANANA, PropKind.BAMBOO -> true
            else -> false
        }
        // Spatial hash of every existing tree so new trees never stack on top of old ones.
        val spacingCell = 3.0f
        val occ = HashMap<Long, ArrayList<PropInstance>>()
        fun occKey(x: Float, z: Float): Long {
            val gx = kotlin.math.floor(x / spacingCell).toLong()
            val gz = kotlin.math.floor(z / spacingCell).toLong()
            return (gx shl 32) xor (gz and 0xFFFFFFFFL)
        }
        fun addOcc(p: PropInstance) {
            occ.getOrPut(occKey(p.pos.x, p.pos.z)) { ArrayList(4) }.add(p)
        }
        fun nearTree(x: Float, z: Float, minDist: Float): Boolean {
            val gx = kotlin.math.floor(x / spacingCell).toLong()
            val gz = kotlin.math.floor(z / spacingCell).toLong()
            val md2 = minDist * minDist
            for (dx in -1..1) for (dz in -1..1) {
                val list = occ[((gx + dx) shl 32) xor ((gz + dz) and 0xFFFFFFFFL)] ?: continue
                for (q in list) {
                    val ddx = q.pos.x - x; val ddz = q.pos.z - z
                    if (ddx * ddx + ddz * ddz < md2) return true
                }
            }
            return false
        }
        for (p in outProps) if (isTreeKind(p.kind)) addOcc(p)

        fun place(kind: Int, x: Float, z: Float, scale: Float, r: Float, roadMargin: Float): Boolean {
            if (added >= budget) return false
            if (map.inWater(x, z)) return false
            if (map.onBridge(x, z)) return false
            if (map.isOnRoad(x, z, r + roadMargin)) return false
            if (insideAnyBuilding(map, x, z, r + 0.6f, tmp)) return false
            val tree = isTreeKind(kind)
            if (tree && nearTree(x, z, 1.8f + 0.45f * scale)) return false
            val pp = PropInstance(kind, V3(x, map.terrainY(x, z), z), rnd() * TWO_PI_F, scale)
            outProps.add(pp)
            if (tree) addOcc(pp)
            added++
            return true
        }

        // 1) Pagoda grounds, Royal Palace / Silver Pagoda, National Museum, parks and stadium greens
        // lat, lon, outer radius (m), inner clear radius (m), target tree count
        val zones = floatArrayOf(
            11.5761f, 104.9232f, 125f, 58f, 55f,   // Wat Phnom hill
            11.5638f, 104.9301f, 118f, 46f, 70f,   // Royal Palace & Silver Pagoda
            11.5655f, 104.9293f, 80f, 34f, 34f,    // National Museum
            11.5596f, 104.9310f, 85f, 30f, 40f,    // Wat Botum
            11.5679f, 104.9296f, 75f, 28f, 34f,    // Wat Ounalom
            11.5640f, 104.9203f, 65f, 24f, 26f,    // Wat Koh
            11.5554f, 104.9267f, 75f, 28f, 34f,    // Wat Langka
            11.5564f, 104.9282f, 110f, 46f, 60f,   // Independence Monument park
            11.5566f, 104.9367f, 90f, 20f, 48f,    // Hun Sen Park
            11.5585f, 104.9120f, 160f, 88f, 80f,   // Olympic Stadium grounds
            11.5480f, 104.9326f, 80f, 28f, 40f     // Aeon Mall / Koh Pich gardens
        )
        var zi = 0
        while (zi + 4 < zones.size) {
            map.worldFromLatLon(zones[zi].toDouble(), zones[zi + 1].toDouble(), xz)
            val rOut = zones[zi + 2]; val rIn = zones[zi + 3]; val want = zones[zi + 4].toInt()
            val cx = xz[0]; val cz = xz[1]
            var placed = 0; var tries = 0
            while (placed < want && tries < want * 18) {
                tries++
                val a = rnd() * TWO_PI_F
                val rr = sqrt(rIn * rIn + rnd() * (rOut * rOut - rIn * rIn))
                val x = cx + cos(a) * rr; val z = cz + sin(a) * rr
                val roll = rnd()
                val kind = when {
                    roll < 0.24f -> PropKind.SUGAR_PALM
                    roll < 0.56f -> PropKind.FRANGIPANI
                    roll < 0.84f -> PropKind.TREE
                    else -> PropKind.PALM_TREE
                }
                val sc = when (kind) {
                    PropKind.SUGAR_PALM -> 0.88f + rnd() * 0.22f
                    PropKind.FRANGIPANI -> 0.92f + rnd() * 0.38f
                    PropKind.TREE -> 1.15f + rnd() * 0.45f
                    else -> 1.0f + rnd() * 0.25f
                }
                val clear = if (kind == PropKind.TREE) 1.5f else 0.9f
                if (place(kind, x, z, sc, clear, 2.2f)) placed++
            }
            zi += 5
        }

        // 2) Named boulevards: sugar palm pairs and flame trees along the kerb (Norodom, Sihanouk, Monivong, Russian Blvd, ...)
        val avenueKeys = arrayOf(
            // English aliases (present when tools/build_osm_map.py builds the map at CI time)
            "NORODOM", "SIHANOUK", "MONIVONG", "RUSSIAN", "KAMPUCHEA KROM", "MAO TSE",
            "PASTEUR", "SISOWATH", "SIVUTHA", "CHARLES DE GAULLE", "NEHRU", "CONFEDERATION",
            "NATIONAL HIGHWAY", "PREAH TRASAPAK", "OKNHA",
            // Khmer road names (always present in the bundled map.ppmap)
            "\u1793\u179a\u17c4\u178f\u17d2\u178f\u1798", "\u179f\u17b8\u17a0\u1793\u17bb", "\u1798\u17bb\u1793\u17b8\u179c\u1784\u17d2\u179f",
            "\u179a\u17bb\u179f\u17d2\u179f\u17ca\u17b8", "\u1780\u1798\u17d2\u1796\u17bb\u1787\u17b6\u1780\u17d2\u179a\u17c4\u1798", "\u1798\u17c9\u17c5\u179f\u17c1\u1791\u17bb\u1784",
            "\u1794\u17c9\u17b6\u179f\u17d2\u1791\u17b6\u179a", "\u179f\u17ca\u17b8\u179f\u17bb\u179c\u178f\u17d2\u1790\u17b7", "\u179f\u17ca\u17b8\u179c\u17bb\u178f\u17d2\u1790\u17b6",
            "\u178a\u17ba\u17a0\u17d2\u1782\u17c4\u179b", "\u178e\u17c1\u179a\u17bc", "\u1795\u17d2\u179b\u17bc\u179c\u1787\u17b6\u178f\u17b7"
        )
        for (ri in map.roads.indices) {
            val r = map.roads[ri]
            if (r.ptCount < 2 || (r.flags and 1) != 0) continue
            if (r.cls > RoadClass.TERTIARY) continue
            if (r.nameOff < 0) continue
            val nm = map.name(r.nameOff).uppercase()
            if (nm.isEmpty()) continue
            var isAvenue = false
            for (k in avenueKeys.indices) if (nm.contains(avenueKeys[k])) { isAvenue = true; break }
            if (!isAvenue) continue
            val halfW = map.roadWidth(r.cls) * 0.5f
            val sideOff = halfW + 3.7f
            for (pi in 0 until r.ptCount - 1) {
                val i0 = r.firstPt + pi; val i1 = i0 + 1
                val ax = map.roadPtsX[i0]; val az = map.roadPtsZ[i0]
                val bx = map.roadPtsX[i1]; val bz = map.roadPtsZ[i1]
                val dx = bx - ax; val dz = bz - az
                val segLen = hypot(dx, dz)
                if (segLen < 6f) continue
                val nx = -dz / segLen; val nz = dx / segLen
                var s = 8f + ((ri + pi) % 3) * 12f
                while (s < segLen) {
                    val t = s / segLen
                    val lx = ax + dx * t + nx * sideOff; val lz = az + dz * t + nz * sideOff
                    val rx = ax + dx * t - nx * sideOff; val rz = az + dz * t - nz * sideOff
                    val roll = rnd()
                    if (roll < 0.50f) {
                        val sc = 0.92f + rnd() * 0.22f
                        place(PropKind.SUGAR_PALM, lx, lz, sc, 0.8f, 1.2f)
                        place(PropKind.SUGAR_PALM, rx, rz, sc * (0.94f + rnd() * 0.1f), 0.8f, 1.2f)
                    } else if (roll < 0.76f) {
                        place(PropKind.FLAMBOYANT, lx, lz, 0.82f + rnd() * 0.30f, 1.2f, 1.5f)
                        place(PropKind.FLAMBOYANT, rx, rz, 0.82f + rnd() * 0.30f, 1.2f, 1.5f)
                    } else if (roll < 0.90f) {
                        place(PropKind.PALM_TREE, lx, lz, 0.9f + rnd() * 0.22f, 0.8f, 1.2f)
                        place(PropKind.PALM_TREE, rx, rz, 0.9f + rnd() * 0.22f, 0.8f, 1.2f)
                    } else {
                        place(PropKind.FRANGIPANI, lx, lz, 0.9f + rnd() * 0.28f, 0.9f, 1.2f)
                        place(PropKind.TREE, rx, rz, 1.05f + rnd() * 0.35f, 1.5f, 1.5f)
                    }
                    s += 40f
                }
            }
        }

        // 4) Suburban and rural fringe: sugar palms, bamboo groves and banana gardens
        for (i in 0 until 2800) {
            val a = rnd() * TWO_PI_F
            val rad = 1150f + rnd() * 1550f
            val x = cos(a) * rad; val z = sin(a) * rad
            val roll = rnd()
            when {
                roll < 0.46f -> place(PropKind.SUGAR_PALM, x, z, 1.0f + rnd() * 0.35f, 0.9f, 2.5f)
                roll < 0.72f -> place(PropKind.BAMBOO, x, z, 0.9f + rnd() * 0.45f, 1.6f, 1.5f)
                roll < 0.90f -> place(PropKind.BANANA, x, z, 0.9f + rnd() * 0.4f, 1.0f, 1.0f)
                else -> place(PropKind.TREE, x, z, 1.1f + rnd() * 0.5f, 1.6f, 2.0f)
            }
        }

        // 3) Residential lanes: banana clumps, frangipani and coconut palms in house yards
        for (ri in map.roads.indices) {
            val r = map.roads[ri]
            if (r.ptCount < 2 || (r.flags and 1) != 0) continue
            if (r.cls < RoadClass.RESIDENTIAL) continue
            val halfW = map.roadWidth(r.cls) * 0.5f
            for (pi in 0 until r.ptCount - 1) {
                val i0 = r.firstPt + pi; val i1 = i0 + 1
                val ax = map.roadPtsX[i0]; val az = map.roadPtsZ[i0]
                val bx = map.roadPtsX[i1]; val bz = map.roadPtsZ[i1]
                val dx = bx - ax; val dz = bz - az
                val segLen = hypot(dx, dz)
                if (segLen < 8f) continue
                val nx = -dz / segLen; val nz = dx / segLen
                var s = 7f + (ri % 5) * 2.5f
                while (s < segLen) {
                    val t = s / segLen
                    val side = if (((s + ri * 3f).toInt() and 2) == 0) 1f else -1f
                    val off = halfW + 4.2f + rnd() * 4.5f
                    val x = ax + dx * t + nx * off * side
                    val z = az + dz * t + nz * off * side
                    val roll = rnd()
                    if (roll < 0.44f) place(PropKind.BANANA, x, z, 0.85f + rnd() * 0.35f, 0.8f, 0.8f)
                    else if (roll < 0.64f) place(PropKind.FRANGIPANI, x, z, 0.78f + rnd() * 0.30f, 0.9f, 0.9f)
                    else if (roll < 0.82f) place(PropKind.PALM_TREE, x, z, 0.82f + rnd() * 0.25f, 0.8f, 0.9f)
                    s += 15f + rnd() * 15f
                }
            }
        }

    }

    /**
     * Automatically places 3D trees, palms, and undergrowth shrubs wherever ESA Sentinel-2 (10 m)
     * NDVI vegetation data indicates real greenery, while strictly avoiding roads, water, beaches,
     * and building footprints.
     */
    fun populateSentinelVegetation(
        map: MapData,
        outProps: ArrayList<PropInstance>,
        minX: Float,
        maxX: Float,
        minZ: Float,
        maxZ: Float,
        sampleVeg: (Float, Float) -> Float,
        sampleBuilt: (Float, Float) -> Float
    ) {
        if (maxX <= minX || maxZ <= minZ) return
        val tmp = FloatArray(2)
        // Spatial hash of every existing tree so Sentinel trees never double-place or overlap
        val cellSize = 3.0f
        fun isTreeKind(k: Int): Boolean = when (k) {
            PropKind.TREE, PropKind.PALM_TREE, PropKind.SUGAR_PALM, PropKind.FLAMBOYANT,
            PropKind.FRANGIPANI, PropKind.BANANA, PropKind.BAMBOO -> true
            else -> false
        }
        val occupied = HashMap<Long, ArrayList<PropInstance>>(outProps.size / 2 + 1024)
        fun cellKey(x: Float, z: Float): Long {
            val cx = kotlin.math.floor(x / cellSize).toLong()
            val cz = kotlin.math.floor(z / cellSize).toLong()
            return (cx shl 32) xor (cz and 0xFFFFFFFFL)
        }
        fun addOcc(p: PropInstance) {
            occupied.getOrPut(cellKey(p.pos.x, p.pos.z)) { ArrayList(4) }.add(p)
        }
        fun nearTree(x: Float, z: Float, minDist: Float): Boolean {
            val cx = kotlin.math.floor(x / cellSize).toLong()
            val cz = kotlin.math.floor(z / cellSize).toLong()
            val md2 = minDist * minDist
            for (dx in -1..1) for (dz in -1..1) {
                val list = occupied[((cx + dx) shl 32) xor ((cz + dz) and 0xFFFFFFFFL)] ?: continue
                for (q in list) {
                    val ddx = q.pos.x - x; val ddz = q.pos.z - z
                    if (ddx * ddx + ddz * ddz < md2) return true
                }
            }
            return false
        }
        for (p in outProps) if (isTreeKind(p.kind)) addOcc(p)

        val x0 = max(-3000f, minX + 12f)
        val x1 = min(3000f, maxX - 12f)
        val z0 = max(-3000f, minZ + 12f)
        val z1 = min(3000f, maxZ - 12f)
        val step = 11.0f
        var gx = x0
        while (gx <= x1) {
            var gz = z0
            while (gz <= z1) {
                val ix = kotlin.math.floor(gx / step).toInt()
                val iz = kotlin.math.floor(gz / step).toInt()
                var h = ix * 374761393 + iz * 668265263
                h = (h xor (h ushr 13)) * 1274126177
                val r0 = ((h ushr 0) and 0xFFFF) / 65535f
                val r1 = ((h ushr 16) and 0xFFFF) / 65535f
                val h2 = ((h xor 0x5bd1e995) * 0x27d4eb2d)
                val r2 = ((h2 ushr 0) and 0xFFFF) / 65535f
                val r3 = ((h2 ushr 16) and 0xFFFF) / 65535f

                val wx = gx + (r0 - 0.5f) * 7.6f
                val wz = gz + (r1 - 0.5f) * 7.6f
                val veg = sampleVeg(wx, wz)
                if (veg >= 0.34f) {
                    val built = sampleBuilt(wx, wz)
                    val prob = ((veg - 0.34f) / 0.44f).coerceIn(0.18f, 0.88f)
                    if (built < 0.28f && r2 <= prob) {
                        if (!nearTree(wx, wz, 2.2f) &&
                            hypot(wx, wz) > 32f &&
                            map.coastSignedDist(wx, wz) < -4.0f &&
                            !map.inWater(wx, wz) &&
                            !map.onBridge(wx, wz) &&
                            !map.isOnRoad(wx, wz, 2.2f) &&
                            !isInsideBuilding(map, wx, wz, 2.4f, tmp)
                        ) {
                            val ty = map.terrainY(wx, wz)
                            val isPalm = (h and 3) == 0
                            val kind = if (isPalm) PropKind.PALM_TREE else PropKind.TREE
                            val scale = (0.85f + r3 * 0.48f) * (0.90f + veg * 0.22f)
                            val tp = PropInstance(kind, V3(wx, ty, wz), r0 * TWO_PI_F, scale)
                            outProps.add(tp)
                            addOcc(tp)
                            if (veg >= 0.48f && r3 > 0.62f) {
                                val sx = wx + (r1 - 0.5f) * 3.2f
                                val sz = wz + (r0 - 0.5f) * 3.2f
                                if (!map.isOnRoad(sx, sz, 1.4f) && !map.inWater(sx, sz) && !isInsideBuilding(map, sx, sz, 1.2f, tmp)) {
                                    outProps.add(PropInstance(PropKind.SHRUB, V3(sx, map.terrainY(sx, sz), sz), r1 * TWO_PI_F, 0.85f + r2 * 0.45f))
                                }
                            }
                        }
                    }
                }
                gz += step
            }
            gx += step
        }
    }

}
