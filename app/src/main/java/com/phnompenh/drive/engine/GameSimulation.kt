package com.phnompenh.drive.engine

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

object VehicleModel {
    const val SUV = 0
    const val SEDAN = 1
    const val TUKTUK = 2
    const val MOTO = 3
    const val PICKUP = 4
    const val BUS = 5
    const val TRUCK = 6
    const val BOAT = 7
    const val CANOE = 8
    const val COUNT = 9
}

fun isWatercraft(model: Int): Boolean = model == VehicleModel.BOAT || model == VehicleModel.CANOE

data class VehicleDims(val length: Float, val width: Float, val height: Float)

fun vehicleDims(model: Int): VehicleDims = when (model) {
    VehicleModel.SEDAN -> VehicleDims(4.85f, 1.84f, 1.46f)
    VehicleModel.TUKTUK -> VehicleDims(3.10f, 1.45f, 1.85f)
    VehicleModel.MOTO -> VehicleDims(2.00f, 0.78f, 1.62f)
    VehicleModel.PICKUP -> VehicleDims(5.35f, 1.92f, 1.86f)
    VehicleModel.BUS -> VehicleDims(10.60f, 2.48f, 3.20f)
    VehicleModel.TRUCK -> VehicleDims(7.80f, 2.42f, 3.30f)
    VehicleModel.BOAT -> VehicleDims(6.40f, 2.25f, 1.40f)
    VehicleModel.CANOE -> VehicleDims(5.20f, 1.10f, 0.75f)
    else -> VehicleDims(4.90f, 1.90f, 1.72f)
}

class InputState(
    @JvmField var steer: Float = 0f,
    @JvmField var moveY: Float = 0f,
    @JvmField var throttle: Float = 0f,
    @JvmField var brake: Float = 0f,
    @JvmField var handbrake: Boolean = false,
    @JvmField var jump: Boolean = false,
    @JvmField var enterExit: Boolean = false,
    @JvmField var lookYawDelta: Float = 0f,
    @JvmField var lookPitchDelta: Float = 0f,
    @JvmField var isLooking: Boolean = false,
    @JvmField var fire: Boolean = false,
    @JvmField var switchWeapon: Boolean = false
)

class TrafficCar(
    @JvmField var road: Int = 0,
    @JvmField var s: Float = 0f,
    @JvmField var dir: Float = 1f,
    @JvmField var speed: Float = 8f,
    @JvmField var x: Float = 0f,
    @JvmField var z: Float = 0f,
    @JvmField var heading: Float = 0f,
    @JvmField var model: Int = VehicleModel.SEDAN,
    @JvmField var variant: Int = 0,
    @JvmField var wobble: Float = 0f,
    @JvmField var isPolice: Boolean = false
)

class Pedestrian(
    @JvmField var road: Int = 0,
    @JvmField var s: Float = 0f,
    @JvmField var dir: Float = 1f,
    @JvmField var sideSign: Float = 1f,
    @JvmField var speed: Float = 1.2f,
    @JvmField var x: Float = 0f,
    @JvmField var z: Float = 0f,
    @JvmField var heading: Float = 0f,
    @JvmField var phase: Float = 0f,
    @JvmField var look: Int = 0,
    @JvmField var variant: Int = 0,
    @JvmField var running: Boolean = false,
    @JvmField var hp: Float = 100f,
    @JvmField var downed: Boolean = false,
    @JvmField var downTimer: Float = 0f,
    @JvmField var isPolice: Boolean = false,
    @JvmField var fleeing: Boolean = false
)

class BulletTracer(
    @JvmField var x0: Float,
    @JvmField var y0: Float,
    @JvmField var z0: Float,
    @JvmField var x1: Float,
    @JvmField var y1: Float,
    @JvmField var z1: Float,
    @JvmField var life: Float = 0.14f
)

class Airplane(
    @JvmField var x: Float = 0f,
    @JvmField var y: Float = 160f,
    @JvmField var z: Float = 0f,
    @JvmField var heading: Float = 0f,
    @JvmField var bank: Float = 0f,
    @JvmField var orbitR: Float = 900f,
    @JvmField var orbitAngle: Float = 0f,
    @JvmField var omega: Float = 0.045f,
    @JvmField var centerX: Float = 0f,
    @JvmField var centerZ: Float = 0f
)

class WaterCraft(
    @JvmField var x: Float = 0f,
    @JvmField var z: Float = 0f,
    @JvmField var heading: Float = 0f,
    @JvmField var model: Int = VehicleModel.CANOE,
    @JvmField var speed: Float = 0f,
    @JvmField var docked: Boolean = true,
    @JvmField var bobPhase: Float = 0f
)

class GlbBoxCollider(
    @JvmField val x: Float,
    @JvmField val z: Float,
    @JvmField val cosY: Float,
    @JvmField val sinY: Float,
    @JvmField val halfW: Float,
    @JvmField val halfD: Float
)

class StaticObstacle(
    @JvmField val x: Float,
    @JvmField val z: Float,
    @JvmField val radius: Float,
    @JvmField val topY: Float,
    @JvmField val climbable: Boolean
)

class Game {
    val map = MapData()

    val staticObstacles = ArrayList<StaticObstacle>()
    val glbBuildingColliders = ArrayList<GlbBoxCollider>()

    private fun pushCircleOutOfObb(c: GlbBoxCollider, cx: Float, cz: Float, r: Float, out: FloatArray): Boolean {
        val dx = cx - c.x
        val dz = cz - c.z
        val maxR = max(c.halfW, c.halfD) + r
        if (abs(dx) > maxR || abs(dz) > maxR) return false
        val lx = dx * c.cosY - dz * c.sinY
        val lz = dx * c.sinY + dz * c.cosY
        val clx = clampf(lx, -c.halfW, c.halfW)
        val clz = clampf(lz, -c.halfD, c.halfD)
        val ox = lx - clx
        val oz = lz - clz
        val d2 = ox * ox + oz * oz
        if (d2 >= r * r) return false
        val pushLx: Float
        val pushLz: Float
        if (d2 > 1e-6f) {
            val d = sqrt(d2)
            val pen = r - d
            pushLx = (ox / d) * pen
            pushLz = (oz / d) * pen
        } else {
            val penX = c.halfW - abs(lx)
            val penZ = c.halfD - abs(lz)
            if (penX < penZ) {
                pushLx = if (lx >= 0f) penX + r else -(penX + r)
                pushLz = 0f
            } else {
                pushLx = 0f
                pushLz = if (lz >= 0f) penZ + r else -(penZ + r)
            }
        }
        out[0] = pushLx * c.cosY + pushLz * c.sinY
        out[1] = -pushLx * c.sinY + pushLz * c.cosY
        return true
    }
    private val obsCellSize = 40f
    private val obsGrid = HashMap<Long, IntArray>()

    fun rebuildObstacleGrid() {
        obsGrid.clear()
        val buckets = HashMap<Long, ArrayList<Int>>()
        for (i in staticObstacles.indices) {
            val o = staticObstacles[i]
            val r = o.radius
            val gx0 = kotlin.math.floor((o.x - r) / obsCellSize).toInt()
            val gx1 = kotlin.math.floor((o.x + r) / obsCellSize).toInt()
            val gz0 = kotlin.math.floor((o.z - r) / obsCellSize).toInt()
            val gz1 = kotlin.math.floor((o.z + r) / obsCellSize).toInt()
            for (gz in gz0..gz1) {
                for (gx in gx0..gx1) {
                    val key = (gx.toLong() shl 32) or (gz.toLong() and 0xFFFFFFFFL)
                    buckets.getOrPut(key) { ArrayList(4) }.add(i)
                }
            }
        }
        for ((k, list) in buckets) {
            obsGrid[k] = list.toIntArray()
        }
    }

    private inline fun queryObstacles(x: Float, z: Float, radius: Float, fn: (StaticObstacle) -> Unit) {
        if (obsGrid.isEmpty()) return
        val gx0 = kotlin.math.floor((x - radius) / obsCellSize).toInt()
        val gx1 = kotlin.math.floor((x + radius) / obsCellSize).toInt()
        val gz0 = kotlin.math.floor((z - radius) / obsCellSize).toInt()
        val gz1 = kotlin.math.floor((z + radius) / obsCellSize).toInt()
        for (gz in gz0..gz1) {
            for (gx in gx0..gx1) {
                val key = (gx.toLong() shl 32) or (gz.toLong() and 0xFFFFFFFFL)
                val arr = obsGrid[key] ?: continue
                for (idx in arr) {
                    fn(staticObstacles[idx])
                }
            }
        }
    }

    @JvmField var onFoot: Boolean = true
    @JvmField var swimming: Boolean = false
    @JvmField var px: Float = 0f
    @JvmField var py: Float = 0f
    @JvmField var pz: Float = 0f
    @JvmField var heading: Float = 0f
    @JvmField var speed: Float = 0f
    @JvmField var walkPhase: Float = 0f
    @JvmField var jumpVel: Float = 0f
    @JvmField var steerSmooth: Float = 0f

    @JvmField var model: Int = VehicleModel.TUKTUK
    @JvmField var carX: Float = 0f
    @JvmField var carZ: Float = 0f
    @JvmField var carHeading: Float = 0f

    @JvmField var health: Float = 1f
    @JvmField var armor: Float = 0.85f
    @JvmField var money: Int = 45280
    @JvmField var wantedStars: Int = 0
    @JvmField var activeWeapon: Int = 2 // 0=Fist, 1=Pistol, 2=Rifle, 3=Shotgun
    @JvmField var fireCooldown: Float = 0f
    @JvmField var muzzleFlashTimer: Float = 0f
    @JvmField var punchTimer: Float = 0f
    @JvmField var bustedTimer: Float = 0f
    @JvmField var bustedBannerTimer: Float = 0f
    @JvmField var wantedDecayTimer: Float = 0f
    val tracers = ArrayList<BulletTracer>()

    @JvmField var camX: Float = 0f
    @JvmField var camY: Float = 8f
    @JvmField var camZ: Float = 14f
    @JvmField var camYaw: Float = 0f
    @JvmField var camPitch: Float = 0.06f
    @JvmField var camFov: Float = 1.02f
    private var lookIdleTimer: Float = 99f

    @JvmField var elapsed: Float = 0f
    @JvmField var timeOfDay: Float = 14.42f
    @JvmField var distanceDriven: Float = 0f
    @JvmField var fuel: Float = 0.82f
    @JvmField var playerVariant: Int = 0

    val traffic = ArrayList<TrafficCar>()
    val peds = ArrayList<Pedestrian>()
    val planes = ArrayList<Airplane>()
    val boats = ArrayList<WaterCraft>()

    val roadGraph = RoadGraph(map)
    @Volatile @JvmField var activeRoute: ActiveRoute? = null
    @Volatile @JvmField var routeWaypointIdx: Int = 0
    @Volatile @JvmField var autoWalkEnabled: Boolean = false
    @Volatile @JvmField var routeArrived: Boolean = false
    @Volatile @JvmField var routeRevision: Int = 0
    @Volatile @JvmField var currentStreetName: String = ""

    private val actionLock = Any()
    private val pendingActions = ArrayDeque<() -> Unit>()
    private var streetCheckTimer: Float = 0f

    private class RoadLink(
        val road: Int,
        val s: Float,
        val dir: Float
    )

    private class MidJunction(
        val triggerS: Float,
        val targetRoad: Int,
        val targetS: Float,
        val targetDir: Float
    )

    private var roadCum = FloatArray(0)
    private var roadTotal = FloatArray(0)
    private var drivableRoads = IntArray(0)
    private var roadStartLinks: Array<ArrayList<RoadLink>> = emptyArray()
    private var roadEndLinks: Array<ArrayList<RoadLink>> = emptyArray()
    private var roadMidLinks: Array<ArrayList<MidJunction>> = emptyArray()
    private var rng: Long = 0x9E3779B9L
    private val sampleTmp = FloatArray(3)
    private val pushTmp = FloatArray(2)
    private val entranceTmp = BuildingEntranceTmp()

    fun speedKmh(): Float = speed * 3.6f

    fun init(mapBytes: ByteArray): Boolean {
        if (!map.load(mapBytes)) return false
        buildRoadTable()

        val found3 = FloatArray(3)
        var x = 0f
        var z = 0f
        var h = 0f
        if (!map.nearestRoadPoint(0f, 0f, 900f, found3)) {
            if (map.roadPtsX.isEmpty()) return false
            x = map.roadPtsX[0]
            z = map.roadPtsZ[0]
        } else {
            x = found3[0]
            z = found3[1]
            h = found3[2]
        }

        // Start on the busiest avenue in the map, so the city is around the player.
        var best = -1
        for (ri in map.roads.indices) {
            val rd = map.roads[ri]
            if (rd.cls > RoadClass.SECONDARY || rd.ptCount < 2) continue
            var k = 0
            while (k + 1 < rd.ptCount) {
                val ptIdx = rd.firstPt + k
                val px0 = map.roadPtsX[ptIdx]
                val pz0 = map.roadPtsZ[ptIdx]
                if (abs(px0) <= 1500f && abs(pz0) <= 1500f) {
                    var count = 0
                    map.grid.query(px0, pz0, 55f) { b ->
                        val bd = map.buildings[b]
                        var j = 0
                        while (j < bd.ptCount) {
                            val vx = map.buildPtsX[bd.firstPt + j]
                            val vz = map.buildPtsZ[bd.firstPt + j]
                            val dx = vx - px0
                            val dz = vz - pz0
                            if (dx * dx + dz * dz < 55f * 55f) {
                                count++
                                break
                            }
                            j += 2
                        }
                    }
                    if (count > best) {
                        best = count
                        x = px0
                        z = pz0
                        val dx = map.roadPtsX[ptIdx + 1] - px0
                        val dz = map.roadPtsZ[ptIdx + 1] - pz0
                        if (dx * dx + dz * dz > 0.04f) h = atan2(dx, dz)
                    }
                }
                k += 3
            }
        }

        resetPlayer(x, z, h)
        traffic.clear()
        planes.clear()
        // 10 modern 2026 commercial airliners cruising & orbiting across Phnom Penh & Airport
        planes.add(Airplane(0f, 108f, 0f, 0f, -0.15f, 580f, 0.2f, 0.055f, 0f, 0f))
        planes.add(Airplane(0f, 142f, 0f, 0f, 0.14f, 820f, 2.3f, -0.042f, 220f, -150f))
        planes.add(Airplane(0f, 178f, 0f, 0f, -0.12f, 1080f, 4.4f, 0.036f, -220f, 180f))
        planes.add(Airplane(0f, 124f, 0f, 0f, 0.13f, 700f, 1.1f, 0.048f, -450f, -620f))
        planes.add(Airplane(0f, 156f, 0f, 0f, -0.11f, 940f, 3.2f, -0.038f, 540f, 320f))
        planes.add(Airplane(0f, 195f, 0f, 0f, 0.10f, 1240f, 5.1f, 0.031f, -880f, -250f))
        planes.add(Airplane(0f, 118f, 0f, 0f, -0.14f, 650f, 0.8f, -0.050f, -1850f, 420f))
        planes.add(Airplane(0f, 165f, 0f, 0f, 0.12f, 980f, 2.8f, 0.040f, -2100f, -350f))
        planes.add(Airplane(0f, 212f, 0f, 0f, -0.09f, 1380f, 4.0f, -0.028f, 120f, -1200f))
        planes.add(Airplane(0f, 232f, 0f, 0f, 0.09f, 1520f, 5.8f, 0.025f, -320f, 850f))
        peds.clear()
        boats.clear()
        return true
    }

    fun worldFromLatLon(lat: Double, lon: Double, outXZ: FloatArray) {
        map.worldFromLatLon(lat, lon, outXZ)
    }

    fun postAction(action: () -> Unit) {
        synchronized(actionLock) {
            pendingActions.addLast(action)
        }
    }

    private fun drainPendingActions() {
        while (true) {
            val next = synchronized(actionLock) {
                if (pendingActions.isEmpty()) null else pendingActions.removeFirst()
            } ?: break
            next()
        }
    }

    fun teleportToLatLon(lat: Double, lon: Double, preferOnFoot: Boolean = true, headingOverride: Float? = null) {
        val xz = FloatArray(2)
        map.worldFromLatLon(lat, lon, xz)
        var tx = clampf(xz[0], map.minX - 600f, map.maxX + 100f)
        var tz = clampf(xz[1], map.minZ - 600f, map.maxZ + 100f)
        val snap = FloatArray(3)
        var th = headingOverride ?: heading
        if (map.nearestRoadPoint(tx, tz, 90f, snap, drivableOnly = !preferOnFoot)) {
            tx = snap[0]
            tz = snap[1]
            if (headingOverride == null) th = snap[2]
        }
        // Push safely out of any building polygon
        for (pass in 0 until 2) {
            map.grid.query(tx, tz, 6f) { idx ->
                if (pushCircleOutOfPolygon(map, map.buildings[idx], tx, tz, if (preferOnFoot) 0.8f else 2.0f, pushTmp)) {
                    tx += pushTmp[0]
                    tz += pushTmp[1]
                }
            }
        }
        val rightX = -cos(th)
        val rightZ = sin(th)
        val fwdX = sin(th)
        val fwdZ = cos(th)
        resetPlayer(tx, tz, th)
        onFoot = preferOnFoot
        if (preferOnFoot) {
            model = VehicleModel.SEDAN
            px = tx - rightX * 1.15f
            pz = tz - rightZ * 1.15f
            carX = px + rightX * 2.5f + fwdX * 1.0f
            carZ = pz + rightZ * 2.5f + fwdZ * 1.0f
            carHeading = th
            camX = px - fwdX * 2.6f
            camZ = pz - fwdZ * 2.6f
            camY = map.roadSurfaceY(px, pz) + 1.65f
            camFov = 0.80f
        } else {
            camX = px - fwdX * 6.0f
            camZ = pz - fwdZ * 6.0f
            camY = map.roadSurfaceY(px, pz) + 2.55f
            camFov = 0.86f
        }
        py = map.roadSurfaceY(px, pz)
        currentStreetName = map.nearestRoadName(px, pz, 45f)
        traffic.removeAll {
            hypot(it.x - px, it.z - pz) < 12f
        }
    }

    fun applyRoute(route: ActiveRoute, teleportToStart: Boolean, startAutoWalk: Boolean) {
        activeRoute = route
        routeArrived = false
        routeWaypointIdx = if (route.waypointsX.size > 1) 1 else 0
        autoWalkEnabled = startAutoWalk
        routeRevision++
        if (teleportToStart && route.waypointsX.isNotEmpty()) {
            val h0 = if (route.waypointsX.size >= 2) {
                atan2(route.waypointsX[1] - route.waypointsX[0], route.waypointsZ[1] - route.waypointsZ[0])
            } else {
                heading
            }
            val (lat0, lon0) = map.latLonFromWorld(route.waypointsX[0], route.waypointsZ[0])
            teleportToLatLon(lat0, lon0, preferOnFoot = (route.mode == TravelMode.WALKING), headingOverride = h0)
        } else {
            onFoot = (route.mode == TravelMode.WALKING)
            if (onFoot) {
                carX = px
                carZ = pz
                carHeading = heading
            }
        }
    }

    fun clearRoute() {
        activeRoute = null
        autoWalkEnabled = false
        routeArrived = false
        routeWaypointIdx = 0
        routeRevision++
    }

    fun remainingRouteMeters(): Float {
        val route = activeRoute ?: return 0f
        if (route.waypointsX.isEmpty() || routeArrived) return 0f
        val idx = routeWaypointIdx.coerceIn(0, route.waypointsX.lastIndex)
        var dist = hypot(route.waypointsX[idx] - px, route.waypointsZ[idx] - pz)
        for (i in idx + 1 until route.waypointsX.size) {
            dist += hypot(route.waypointsX[i] - route.waypointsX[i - 1], route.waypointsZ[i] - route.waypointsZ[i - 1])
        }
        return dist
    }

    fun currentRouteStep(): RouteStep? {
        val route = activeRoute ?: return null
        if (route.steps.isEmpty()) return null
        if (routeArrived) return route.steps.last()
        var chosen = route.steps.first()
        for (st in route.steps) {
            if (st.startWaypointIdx <= routeWaypointIdx) chosen = st
        }
        return chosen
    }

    fun resetPlayer(x: Float, z: Float, newHeading: Float) {
        onFoot = false
        px = x
        py = 0f
        pz = z
        heading = newHeading
        carX = x
        carZ = z
        carHeading = newHeading
        speed = 0f
        walkPhase = 0f
        jumpVel = 0f
        steerSmooth = 0f
        camYaw = newHeading
        val back = 13f
        camX = x - sin(newHeading) * back
        camZ = z - cos(newHeading) * back
        camY = 7.2f
    }

    private fun rnd01(): Float {
        rng = (rng * 1664525L + 1013904223L) and 0xFFFFFFFFL
        return ((rng ushr 8) and 0xFFFFFFL).toFloat() / 16777215f
    }

    private fun rndRange(lo: Float, hi: Float): Float = lo + (hi - lo) * rnd01()

    private fun buildRoadTable() {
        roadCum = FloatArray(map.roadPtsX.size)
        roadTotal = FloatArray(map.roads.size)
        val drivableList = ArrayList<Int>(map.roads.size)
        for (ri in map.roads.indices) {
            val rd = map.roads[ri]
            var acc = 0f
            for (k in 0 until rd.ptCount) {
                if (k > 0) {
                    val i0 = rd.firstPt + k - 1
                    val i1 = i0 + 1
                    acc += hypot(map.roadPtsX[i1] - map.roadPtsX[i0], map.roadPtsZ[i1] - map.roadPtsZ[i0])
                }
                roadCum[rd.firstPt + k] = acc
            }
            roadTotal[ri] = acc
            if (map.drivable(rd.cls) && acc > 24f) drivableList.add(ri)
        }
        drivableRoads = drivableList.toIntArray()

        // Spatial index of drivable road vertices so traffic and pedestrians roam across intersections city-wide
        val nRoads = map.roads.size
        roadStartLinks = Array(nRoads) { ArrayList(3) }
        roadEndLinks = Array(nRoads) { ArrayList(3) }
        roadMidLinks = Array(nRoads) { ArrayList(4) }
        if (drivableRoads.isEmpty()) return

        val vCell = 16f
        val ptGrid = HashMap<Long, ArrayList<Long>>(drivableRoads.size * 4)
        for (ri in drivableRoads) {
            val rd = map.roads[ri]
            for (k in 0 until rd.ptCount) {
                val px = map.roadPtsX[rd.firstPt + k]
                val pz = map.roadPtsZ[rd.firstPt + k]
                val gx = kotlin.math.floor(px / vCell).toInt()
                val gz = kotlin.math.floor(pz / vCell).toInt()
                val key = (gx.toLong() shl 32) or (gz.toLong() and 0xFFFFFFFFL)
                val packed = (ri.toLong() shl 32) or (k.toLong() and 0xFFFFFFFFL)
                ptGrid.getOrPut(key) { ArrayList(4) }.add(packed)
            }
        }

        val snapR2 = 14f * 14f
        fun populateEndpointLinks(ri: Int, endPtIdx: Int, outLinks: ArrayList<RoadLink>) {
            val px = map.roadPtsX[endPtIdx]
            val pz = map.roadPtsZ[endPtIdx]
            val gx = kotlin.math.floor(px / vCell).toInt()
            val gz = kotlin.math.floor(pz / vCell).toInt()
            for (dz in -1..1) {
                for (dx in -1..1) {
                    val key = ((gx + dx).toLong() shl 32) or ((gz + dz).toLong() and 0xFFFFFFFFL)
                    val list = ptGrid[key] ?: continue
                    for (idx in list.indices) {
                        val packed = list[idx]
                        val oRoad = (packed ushr 32).toInt()
                        if (oRoad == ri) continue
                        val oK = (packed and 0xFFFFFFFFL).toInt()
                        val oRd = map.roads[oRoad]
                        val oPtIdx = oRd.firstPt + oK
                        val ddx = map.roadPtsX[oPtIdx] - px
                        val ddz = map.roadPtsZ[oPtIdx] - pz
                        if (ddx * ddx + ddz * ddz > snapR2) continue
                        val oS = roadCum[oPtIdx]
                        val oLen = roadTotal[oRoad]
                        val already = outLinks.any { it.road == oRoad }
                        if (already) continue
                        if (oS < oLen * 0.85f && outLinks.size < 8) {
                            outLinks.add(RoadLink(oRoad, oS, 1f))
                        }
                        if (oS > oLen * 0.15f && outLinks.size < 8) {
                            outLinks.add(RoadLink(oRoad, oS, -1f))
                        }
                        // Also register reverse mid-road turn onto ri if oK is interior to oRoad
                        val midList = roadMidLinks[oRoad]
                        if (oS > 12f && oS < oLen - 12f && midList.size < 10 && midList.none { it.targetRoad == ri }) {
                            val riAtStart = (endPtIdx == map.roads[ri].firstPt)
                            midList.add(
                                MidJunction(
                                    triggerS = oS,
                                    targetRoad = ri,
                                    targetS = if (riAtStart) 0f else roadTotal[ri],
                                    targetDir = if (riAtStart) 1f else -1f
                                )
                            )
                        }
                    }
                }
            }
        }

        for (ri in drivableRoads) {
            val rd = map.roads[ri]
            if (rd.ptCount < 2) continue
            populateEndpointLinks(ri, rd.firstPt, roadStartLinks[ri])
            populateEndpointLinks(ri, rd.firstPt + rd.ptCount - 1, roadEndLinks[ri])
        }
    }

    private fun sampleRoad(roadIdx: Int, s: Float, out3: FloatArray): Boolean {
        val rd = map.roads[roadIdx]
        if (rd.ptCount < 2) return false
        val base = rd.firstPt
        var lo = 0
        var hi = rd.ptCount - 1
        while (lo + 1 < hi) {
            val mid = (lo + hi) ushr 1
            if (roadCum[base + mid] <= s) lo = mid else hi = mid
        }
        val ax = map.roadPtsX[base + lo]
        val az = map.roadPtsZ[base + lo]
        val bx = map.roadPtsX[base + hi]
        val bz = map.roadPtsZ[base + hi]
        val segLen = hypot(bx - ax, bz - az)
        var t = 0f
        if (segLen > 1e-4f) t = clampf((s - roadCum[base + lo]) / segLen, 0f, 1f)
        out3[0] = ax + (bx - ax) * t
        out3[1] = az + (bz - az) * t
        out3[2] = atan2(bx - ax, bz - az)
        return true
    }

    private fun spawnTraffic(count: Int) {
        traffic.clear()
        if (drivableRoads.isEmpty()) return
        traffic.ensureCapacity(count)
        val baseModels = intArrayOf(
            VehicleModel.SEDAN, VehicleModel.MOTO, VehicleModel.TUKTUK, VehicleModel.SEDAN,
            VehicleModel.MOTO, VehicleModel.TUKTUK, VehicleModel.SUV, VehicleModel.PICKUP,
            VehicleModel.MOTO, VehicleModel.SEDAN, VehicleModel.BUS, VehicleModel.TRUCK
        )
        for (i in 0 until count) {
            val road = drivableRoads[(rnd01() * drivableRoads.size).toInt() % drivableRoads.size]
            val len = roadTotal[road]
            val s = rndRange(0f, len)
            val dir = if (rnd01() < 0.5f) -1f else 1f
            val spd = rndRange(6f, 14f)
            val variant = (rnd01() * 99.99f).toInt() % 100
            val mdl = if (variant >= 55) VehicleModel.MOTO else baseModels[variant % 12]
            val wobble = rndRange(0f, TWO_PI_F)
            val c = TrafficCar(road = road, s = s, dir = dir, speed = spd, model = mdl, variant = variant, wobble = wobble)
            if (sampleRoad(road, s, sampleTmp)) {
                val sx = sampleTmp[0]
                val sz = sampleTmp[1]
                val sh = sampleTmp[2]
                val wanted = if (dir > 0f) sh else sh + PI_F
                val laneOff = min(map.roadWidth(map.roads[road].cls) * 0.24f, 3f)
                c.x = sx - cos(wanted) * laneOff
                c.z = sz + sin(wanted) * laneOff
                c.heading = wanted
                val dxp = sx - px
                val dzp = sz - pz
                if (dxp * dxp + dzp * dzp < 35f * 35f) continue
            }
            traffic.add(c)
        }
    }

    private fun updateCombatAndPolice(dt: Float, rawIn: InputState) {
        if (fireCooldown > 0f) fireCooldown = max(0f, fireCooldown - dt)
        if (muzzleFlashTimer > 0f) muzzleFlashTimer = max(0f, muzzleFlashTimer - dt)
        if (punchTimer > 0f) punchTimer = max(0f, punchTimer - dt)
        if (bustedBannerTimer > 0f) bustedBannerTimer = max(0f, bustedBannerTimer - dt)
        var ti = tracers.size - 1
        while (ti >= 0) {
            tracers[ti].life -= dt
            if (tracers[ti].life <= 0f) tracers.removeAt(ti)
            ti--
        }
        if (rawIn.switchWeapon) {
            activeWeapon = (activeWeapon + 1) % 4
        }
        if (onFoot && rawIn.fire && fireCooldown <= 0f && !swimming) {
            val isMelee = (activeWeapon == 0)
            if (isMelee) {
                punchTimer = 0.26f
                fireCooldown = 0.38f
                val fx = sin(heading); val fz = cos(heading)
                for (p in peds) {
                    if (p.downed) continue
                    val dx = p.x - px; val dz = p.z - pz
                    val d = hypot(dx, dz)
                    if (d < 2.35f && (dx * fx + dz * fz) > -0.2f) {
                        p.hp -= 60f
                        p.fleeing = true; p.running = true
                        if (p.hp <= 0f) { p.downed = true; p.downTimer = 14f; money += 35 }
                        wantedStars = min(5, max(1, wantedStars + 1))
                        wantedDecayTimer = 0f
                        break
                    }
                }
            } else {
                muzzleFlashTimer = 0.08f
                fireCooldown = when (activeWeapon) {
                    1 -> 0.28f
                    3 -> 0.65f
                    else -> 0.12f
                }
                val pellets = if (activeWeapon == 3) 4 else 1
                val dmg = when (activeWeapon) {
                    1 -> 45f
                    3 -> 40f
                    else -> 55f
                }
                val gunY = max(map.roadSurfaceY(px, pz), py) + 1.28f
                var hitAny = false
                for (pel in 0 until pellets) {
                    val spread = if (pellets > 1) (pel - 1.5f) * 0.055f else 0f
                    val ang = heading + spread
                    val fx = sin(ang); val fz = cos(ang)
                    var bestDist = 48f
                    var bestPed: Pedestrian? = null
                    for (p in peds) {
                        if (p.downed) continue
                        val dx = p.x - px; val dz = p.z - pz
                        val proj = dx * fx + dz * fz
                        if (proj <= 0.4f || proj >= bestDist) continue
                        val perp = abs(dx * fz - dz * fx)
                        if (perp < 0.85f) {
                            bestDist = proj
                            bestPed = p
                        }
                    }
                    val sx = px + fx * 0.55f; val sz = pz + fz * 0.55f
                    val ex = px + fx * bestDist; val ez = pz + fz * bestDist
                    tracers.add(BulletTracer(sx, gunY, sz, ex, gunY - 0.08f, ez, 0.13f))
                    if (bestPed != null) {
                        hitAny = true
                        bestPed.hp -= dmg
                        bestPed.fleeing = true; bestPed.running = true
                        if (bestPed.hp <= 0f) {
                            bestPed.downed = true
                            bestPed.downTimer = 14f
                            money += 50
                        }
                    }
                }
                for (p in peds) {
                    if (!p.downed && !p.isPolice) {
                        val d2 = (p.x - px) * (p.x - px) + (p.z - pz) * (p.z - pz)
                        if (d2 < 24f * 24f) { p.fleeing = true; p.running = true }
                    }
                }
                if (hitAny) {
                    wantedStars = min(5, max(1, wantedStars + 1))
                    wantedDecayTimer = 0f
                } else if (wantedStars == 0) {
                    wantedStars = 1
                    wantedDecayTimer = 0f
                }
            }
        }

        if (wantedStars > 0) {
            val targetCopCars = min(traffic.size, 1 + wantedStars * 2)
            var copCarCount = 0
            for (c in traffic) if (c.isPolice) copCarCount++
            if (copCarCount < targetCopCars) {
                for (c in traffic) {
                    if (!c.isPolice && !isWatercraft(c.model)) {
                        c.isPolice = true
                        c.model = VehicleModel.SUV
                        if (hypot(c.x - px, c.z - pz) > 125f) {
                            relocateTraffic(c, 45f, 105f)
                        }
                        copCarCount++
                        if (copCarCount >= targetCopCars) break
                    }
                }
            }
            val targetCops = min(peds.size, 2 + wantedStars * 2)
            var copCount = 0
            var closestCopD2 = 1e9f
            for (p in peds) {
                if (p.isPolice && !p.downed) {
                    copCount++
                    val d2 = (p.x - px) * (p.x - px) + (p.z - pz) * (p.z - pz)
                    if (d2 < closestCopD2) closestCopD2 = d2
                }
            }
            if (copCount < targetCops) {
                for (p in peds) {
                    if (!p.isPolice && !p.downed) {
                        val d2 = (p.x - px) * (p.x - px) + (p.z - pz) * (p.z - pz)
                        if (d2 > 18f * 18f && d2 < 95f * 95f) {
                            p.isPolice = true
                            p.hp = 120f
                            copCount++
                            if (copCount >= targetCops) break
                        }
                    }
                }
            }
            var closestCopCarD2 = 1e9f
            for (c in traffic) {
                if (c.isPolice) {
                    val d2 = (c.x - px) * (c.x - px) + (c.z - pz) * (c.z - pz)
                    if (d2 < closestCopCarD2) closestCopCarD2 = d2
                }
            }
            val arrestDist2 = if (onFoot) 2.2f * 2.2f else 5.0f * 5.0f
            val canArrest = (closestCopD2 < arrestDist2) || (closestCopCarD2 < 5.2f * 5.2f && abs(speed) < 2.2f)
            if (canArrest) {
                bustedTimer += dt
                if (bustedTimer >= 1.15f) {
                    bustedBannerTimer = 3.0f
                    bustedTimer = 0f
                    wantedStars = 0
                    health = 1f
                    money = max(0, money - 250)
                    for (c in traffic) c.isPolice = false
                    for (p in peds) {
                        if (p.isPolice) {
                            p.isPolice = false
                            relocatePed(p, 55f, 150f)
                        }
                    }
                }
            } else {
                bustedTimer = max(0f, bustedTimer - dt * 0.6f)
            }
            if (closestCopD2 > 45f * 45f && closestCopCarD2 > 55f * 55f) {
                wantedDecayTimer += dt
                if (wantedDecayTimer > 22f) {
                    wantedStars = max(0, wantedStars - 1)
                    wantedDecayTimer = 0f
                    if (wantedStars == 0) {
                        for (c in traffic) c.isPolice = false
                        for (p in peds) p.isPolice = false
                    }
                }
            } else {
                wantedDecayTimer = 0f
            }
        } else {
            bustedTimer = 0f
            for (c in traffic) c.isPolice = false
        }
    }

    private fun updateTraffic(dt: Float) {
        for (idx in traffic.indices) {
            val c = traffic[idx]
            val len = roadTotal[c.road]
            if (len < 1f) continue

            val dpx = c.x - px
            val dpz = c.z - pz
            val dp2 = dpx * dpx + dpz * dpz
            var yieldFactor = 1f
            if (dp2 < 8.5f * 8.5f) yieldFactor = 0f
            else if (dp2 < 16f * 16f) yieldFactor = 0.35f

            val cfX = sin(c.heading)
            val cfZ = cos(c.heading)
            val cMinSep = (vehicleDims(c.model).length + 4.5f) * 0.5f
            for (j in traffic.indices) {
                if (j == idx) continue
                val o = traffic[j]
                if (o.road == c.road && o.dir == c.dir) {
                    val ds = (o.s - c.s) * c.dir
                    if (ds > 0f && ds < 11.5f) {
                        yieldFactor = min(yieldFactor, if (ds < 6.8f) 0f else 0.35f)
                    }
                } else {
                    val odx = o.x - c.x
                    val odz = o.z - c.z
                    val od2 = odx * odx + odz * odz
                    if (od2 < 10.5f * 10.5f) {
                        val ahead = odx * cfX + odz * cfZ
                        if (ahead > 0.2f && ahead < cMinSep + 5.5f) {
                            yieldFactor = min(yieldFactor, if (ahead < cMinSep + 2.0f) 0f else 0.35f)
                        }
                    }
                }
            }

            if (c.isPolice && wantedStars > 0) {
                val dxP = px - c.x
                val dzP = pz - c.z
                val dP = hypot(dxP, dzP)
                if (dP > 260f) {
                    relocateTraffic(c, 45f, 105f)
                } else if (dP > 6.5f) {
                    val chaseSpd = 13.5f + wantedStars * 2.2f
                    val desiredYaw = atan2(dxP, dzP)
                    c.heading += angleDelta(c.heading, desiredYaw) * clampf(dt * 4.5f, 0f, 1f)
                    val step = min(chaseSpd * dt, dP - 4.5f)
                    var nx = c.x + sin(c.heading) * step
                    var nz = c.z + cos(c.heading) * step
                    map.grid.query(nx, nz, 4.5f) { bIdx ->
                        if (pushCircleOutOfPolygon(map, map.buildings[bIdx], nx, nz, 1.85f, pushTmp)) {
                            nx += pushTmp[0]
                            nz += pushTmp[1]
                        }
                    }
                    if (!map.inWater(nx, nz)) {
                        c.x = nx
                        c.z = nz
                    }
                    c.wobble += dt
                    continue
                } else {
                    // Police SUV arrived: deploy an officer beside the car if none is nearby yet
                    var nearCop = false
                    for (p in peds) {
                        if (p.isPolice && !p.downed) {
                            val pdx = p.x - px
                            val pdz = p.z - pz
                            if (pdx * pdx + pdz * pdz < 14f * 14f) {
                                nearCop = true
                                break
                            }
                        }
                    }
                    if (!nearCop) {
                        for (p in peds) {
                            if (!p.isPolice && !p.downed) {
                                val pdx = p.x - px
                                val pdz = p.z - pz
                                if (pdx * pdx + pdz * pdz > 24f * 24f) {
                                    p.isPolice = true
                                    p.hp = 120f
                                    p.running = true
                                    p.x = c.x + cos(c.heading) * 1.9f
                                    p.z = c.z - sin(c.heading) * 1.9f
                                    p.heading = atan2(px - p.x, pz - p.z)
                                    break
                                }
                            }
                        }
                    }
                    c.wobble += dt
                    continue
                }
            }
            val prevS = c.s
            c.s += c.speed * yieldFactor * dt * c.dir

            // Check mid-avenue intersection turns for organic city-wide movement
            if (yieldFactor > 0.1f && c.road in roadMidLinks.indices) {
                val mids = roadMidLinks[c.road]
                for (mIdx in mids.indices) {
                    val mj = mids[mIdx]
                    val crossed = if (c.dir > 0f) {
                        prevS < mj.triggerS && c.s >= mj.triggerS
                    } else {
                        prevS > mj.triggerS && c.s <= mj.triggerS
                    }
                    if (crossed && rnd01() < 0.30f) {
                        c.road = mj.targetRoad
                        c.s = mj.targetS
                        c.dir = mj.targetDir
                        break
                    }
                }
            }

            val curLen = roadTotal[c.road]
            if (c.s > curLen || c.s < 0f) {
                val links = if (c.s > curLen) roadEndLinks[c.road] else roadStartLinks[c.road]
                if (links.isNotEmpty()) {
                    val pick = links[(rnd01() * links.size).toInt().coerceIn(0, links.size - 1)]
                    c.road = pick.road
                    c.s = pick.s
                    c.dir = pick.dir
                } else if (dp2 > 95f * 95f && relocateTraffic(c, 90f, 300f)) {
                    continue
                } else {
                    if (c.s > curLen) { c.s = curLen; c.dir = -1f }
                    if (c.s < 0f) { c.s = 0f; c.dir = 1f }
                }
            }

            if (!sampleRoad(c.road, c.s, sampleTmp)) continue
            val hx = sampleTmp[2]
            val wanted = if (c.dir > 0f) hx else hx + PI_F
            val laneOff = min(map.roadWidth(map.roads[c.road].cls) * 0.24f, 3f)
            val targetX = sampleTmp[0] - cos(wanted) * laneOff
            val targetZ = sampleTmp[1] + sin(wanted) * laneOff

            val blend = clampf(dt * 8f, 0f, 1f)
            val jumpD2 = (targetX - c.x) * (targetX - c.x) + (targetZ - c.z) * (targetZ - c.z)
            if (jumpD2 < 81f) {
                c.x = targetX
                c.z = targetZ
            } else {
                c.x += (targetX - c.x) * blend
                c.z += (targetZ - c.z) * blend
            }
            c.heading += angleDelta(c.heading, wanted) * clampf(dt * 6f, 0f, 1f)
            c.wobble += dt

            if (dp2 > 380f * 380f) {
                relocateTraffic(c, 75f, 290f)
            }
        }
    }

    private fun cameraBlocked(x: Float, z: Float): Boolean {
        var hit = false
        map.grid.query(x, z, 3f) { i ->
            if (!hit) {
                val b = map.buildings[i]
                if (onFoot) {
                    computeBuildingEntrance(map, b, entranceTmp)
                    if (entranceTmp.valid && pointInPolygon(map.buildPtsX, map.buildPtsZ, b.firstPt, b.ptCount, px, pz)) {
                        return@query
                    }
                }
                if (pushCircleOutOfPolygon(map, b, x, z, 1.3f, pushTmp)) {
                    hit = true
                }
            }
        }
        return hit
    }

    private fun spawnPeds(count: Int) {
        peds.clear()
        if (drivableRoads.isEmpty()) return
        for (i in 0 until count) {
            for (attempt in 0 until 6) {
                val rIdx = drivableRoads[(rnd01() * (drivableRoads.size - 1)).toInt().coerceIn(0, drivableRoads.size - 1)]
                val len = roadTotal[rIdx]
                if (len < 12f) continue
                val s = rnd01() * len
                val dir = if (rnd01() < 0.5f) 1f else -1f
                val sideSign = if (rnd01() < 0.5f) 1f else -1f
                val running = rnd01() < 0.16f
                val spd = if (running) 2.6f + rnd01() * 1.1f else 0.9f + rnd01() * 0.8f
                val phase = rnd01() * TWO_PI_F
                val look = if (rnd01() < 0.5f) 0 else 1
                val variant = (rnd01() * 99.99f).toInt() % 100
                if (!sampleRoad(rIdx, s, sampleTmp)) continue
                val rd = map.roads[rIdx]
                val side = sideSign * (map.roadWidth(rd.cls) * 0.5f + 0.95f)
                val x = sampleTmp[0] + cos(sampleTmp[2]) * side
                val z = sampleTmp[1] - sin(sampleTmp[2]) * side
                if (map.isOnRoad(x, z, 0.35f) || map.inWater(x, z)) continue
                val dxp = x - px
                val dzp = z - pz
                if (dxp * dxp + dzp * dzp < 144f) continue
                peds.add(Pedestrian(rIdx, s, dir, sideSign, spd, x, z, sampleTmp[2], phase, look, variant, running))
                break
            }
        }
    }

    private fun relocateTraffic(c: TrafficCar, minD: Float, maxD: Float): Boolean {
        if (drivableRoads.isEmpty()) return false
        for (t in 0 until 18) {
            val ri = drivableRoads[(rnd01() * (drivableRoads.size - 1)).toInt().coerceIn(0, drivableRoads.size - 1)]
            val len = roadTotal[ri]
            if (len < 40f) continue
            val s = rnd01() * len
            if (!sampleRoad(ri, s, sampleTmp)) continue
            val x = sampleTmp[0]
            val z = sampleTmp[1]
            val h = sampleTmp[2]
            val d = hypot(x - px, z - pz)
            if (d < minD || d > maxD) continue
            val laneOff = min(map.roadWidth(map.roads[ri].cls) * 0.24f, 3f)
            c.road = ri
            c.s = s
            c.x = x - cos(h) * laneOff
            c.z = z + sin(h) * laneOff
            c.heading = h
            c.dir = 1f
            return true
        }
        return false
    }

    private fun relocatePed(p: Pedestrian, minD: Float, maxD: Float): Boolean {
        if (drivableRoads.isEmpty()) return false
        for (t in 0 until 18) {
            val ri = drivableRoads[(rnd01() * (drivableRoads.size - 1)).toInt().coerceIn(0, drivableRoads.size - 1)]
            val len = roadTotal[ri]
            if (len < 20f) continue
            val s = rnd01() * len
            if (!sampleRoad(ri, s, sampleTmp)) continue
            val rd = map.roads[ri]
            val dir = if (rnd01() < 0.5f) 1f else -1f
            val side = dir * (map.roadWidth(rd.cls) * 0.5f + 0.95f)
            val sx = sampleTmp[0] + cos(sampleTmp[2]) * side
            val sz = sampleTmp[1] - sin(sampleTmp[2]) * side
            if (map.isOnRoad(sx, sz, 0.35f) || map.inWater(sx, sz)) continue
            val d = hypot(sx - px, sz - pz)
            if (d < minD || d > maxD) continue
            p.road = ri
            p.s = s
            p.dir = dir
            p.sideSign = dir
            p.x = sx
            p.z = sz
            p.heading = sampleTmp[2] + (if (dir > 0f) 0f else PI_F)
            return true
        }
        return false
    }

    private fun updatePeds(dt: Float) {
        for (i in peds.indices) {
            val p = peds[i]
            if (p.downed) {
                p.downTimer -= dt
                if (p.downTimer <= 0f) {
                    p.downed = false
                    p.hp = 100f
                    p.isPolice = false
                    p.fleeing = false
                    relocatePed(p, 75f, 175f)
                }
                continue
            }
            val len = roadTotal[p.road]
            if (len < 1f) continue
            val dpx = p.x - px
            val dpz = p.z - pz
            val far2 = dpx * dpx + dpz * dpz
            if (p.isPolice && wantedStars > 0) {
                val distP = sqrt(far2)
                if (distP > 190f) {
                    relocatePed(p, 35f, 90f)
                } else if (distP > 1.35f) {
                    val chaseYaw = atan2(px - p.x, pz - p.z)
                    p.heading = chaseYaw
                    p.running = true
                    val spd = 5.4f + wantedStars * 0.35f
                    var nx = p.x + sin(chaseYaw) * spd * dt
                    var nz = p.z + cos(chaseYaw) * spd * dt
                    map.grid.query(nx, nz, 3f) { bIdx ->
                        if (pushCircleOutOfPolygon(map, map.buildings[bIdx], nx, nz, 0.55f, pushTmp)) {
                            nx += pushTmp[0]
                            nz += pushTmp[1]
                        }
                    }
                    if (!map.inWater(nx, nz)) {
                        p.x = nx
                        p.z = nz
                    }
                    p.phase += dt * 13f
                }
                continue
            } else if (p.isPolice && wantedStars == 0) {
                p.isPolice = false
                p.running = false
            }
            if (far2 > 220f * 220f) {
                relocatePed(p, 28f, 180f)
                continue
            }
            val pace = if (!onFoot && far2 < 4.5f * 4.5f) 0f else 1f
            val prevS = p.s
            var nextS = p.s + p.speed * pace * dt * p.dir

            // Turn onto intersecting streets along sidewalks
            if (pace > 0f && p.road in roadMidLinks.indices) {
                val mids = roadMidLinks[p.road]
                for (mIdx in mids.indices) {
                    val mj = mids[mIdx]
                    val crossed = if (p.dir > 0f) {
                        prevS < mj.triggerS && nextS >= mj.triggerS
                    } else {
                        prevS > mj.triggerS && nextS <= mj.triggerS
                    }
                    if (crossed && rnd01() < 0.25f) {
                        p.road = mj.targetRoad
                        nextS = mj.targetS
                        p.dir = mj.targetDir
                        break
                    }
                }
            }

            val curLen = roadTotal[p.road]
            if (nextS > curLen || nextS < 0f) {
                val links = if (nextS > curLen) roadEndLinks[p.road] else roadStartLinks[p.road]
                if (links.isNotEmpty()) {
                    val pick = links[(rnd01() * links.size).toInt().coerceIn(0, links.size - 1)]
                    p.road = pick.road
                    nextS = pick.s
                    p.dir = pick.dir
                } else {
                    if (nextS > curLen) { nextS = curLen; p.dir = -1f }
                    if (nextS < 0f) { nextS = 0f; p.dir = 1f }
                }
            }

            if (!sampleRoad(p.road, nextS, sampleTmp)) continue
            val h = sampleTmp[2]
            val rd = map.roads[p.road]
            val side = p.sideSign * (map.roadWidth(rd.cls) * 0.5f + 0.95f)
            var nx = sampleTmp[0] + cos(h) * side
            var nz = sampleTmp[1] - sin(h) * side
            if (map.inWater(nx, nz)) {
                p.dir = -p.dir
                continue
            }
            map.grid.query(nx, nz, 3f) { bIdx ->
                if (pushCircleOutOfPolygon(map, map.buildings[bIdx], nx, nz, 0.55f, pushTmp)) {
                    nx += pushTmp[0]
                    nz += pushTmp[1]
                }
            }
            // Keep pedestrians out of player vehicle and nearby traffic cars
            val vehAvoidX = if (onFoot) carX else px
            val vehAvoidZ = if (onFoot) carZ else pz
            val pdx = nx - vehAvoidX
            val pdz = nz - vehAvoidZ
            val pMinR = vehicleDims(model).width * 0.5f + 1.15f
            val pd2 = pdx * pdx + pdz * pdz
            if (pd2 < pMinR * pMinR && pd2 > 1e-4f) {
                val pdd = sqrt(pd2)
                val push = pMinR - pdd
                nx += (pdx / pdd) * push
                nz += (pdz / pdd) * push
            }
            for (ti in traffic.indices) {
                val tc = traffic[ti]
                val tdx = nx - tc.x
                val tdz = nz - tc.z
                val tMinR = vehicleDims(tc.model).width * 0.5f + 1.05f
                val td2 = tdx * tdx + tdz * tdz
                if (td2 < tMinR * tMinR && td2 > 1e-4f) {
                    val tdd = sqrt(td2)
                    val push = tMinR - tdd
                    nx += (tdx / tdd) * push
                    nz += (tdz / tdd) * push
                }
            }
            p.s = nextS
            p.x = nx
            p.z = nz
            p.heading = h + (if (p.dir > 0f) 0f else PI_F)
            if (pace > 0f) p.phase += dt * (2f + p.speed * 2.5f)
        }
    }

    private fun pushVehiclePair(
        ax: Float, az: Float, aH: Float, aD: VehicleDims,
        bx: Float, bz: Float, bH: Float, bD: VehicleDims
    ): Boolean {
        val cdx = ax - bx
        val cdz = az - bz
        val maxReach = (aD.length + bD.length) * 0.55f + 1.2f
        if (cdx * cdx + cdz * cdz > maxReach * maxReach) return false
        val afX = sin(aH); val afZ = cos(aH)
        val bfX = sin(bH); val bfZ = cos(bH)
        val rA = aD.width * 0.48f
        val rB = bD.width * 0.48f
        val minD = rA + rB + 0.12f
        val minD2 = minD * minD
        val aSpan = max(0.1f, aD.length * 0.34f)
        val bSpan = max(0.1f, bD.length * 0.34f)
        var hit = false
        for (si in -1..1) {
            val sx = px + afX * (si * aSpan)
            val sz = pz + afZ * (si * aSpan)
            for (sj in -1..1) {
                val tx = bx + bfX * (sj * bSpan)
                val tz = bz + bfZ * (sj * bSpan)
                val dx = sx - tx
                val dz = sz - tz
                val d2 = dx * dx + dz * dz
                if (d2 < minD2 && d2 > 1e-5f) {
                    val dd = sqrt(d2)
                    val push = minD - dd
                    px += (dx / dd) * push
                    pz += (dz / dd) * push
                    hit = true
                }
            }
        }
        return hit
    }

    private fun collideTraffic() {
        val pd = vehicleDims(model)
        for (i in traffic.indices) {
            val c = traffic[i]
            val d = vehicleDims(c.model)
            if (pushVehiclePair(px, pz, heading, pd, c.x, c.z, c.heading, d)) {
                speed *= 0.25f
            }
        }
    }

    fun nearVehicle(maxDist: Float = 6f): Boolean {
        if (!onFoot) return true
        val maxD2 = maxDist * maxDist
        val dCar2 = (px - carX) * (px - carX) + (pz - carZ) * (pz - carZ)
        if (dCar2 <= maxD2) return true
        for (i in traffic.indices) {
            val dx = px - traffic[i].x
            val dz = pz - traffic[i].z
            if (dx * dx + dz * dz <= maxD2) return true
        }
        val boatD2 = (maxDist + 2.5f) * (maxDist + 2.5f)
        for (i in boats.indices) {
            val dx = px - boats[i].x
            val dz = pz - boats[i].z
            if (dx * dx + dz * dz <= boatD2) return true
        }
        return false
    }

    private fun collidePlayer() {
        val d = vehicleDims(model)
        val radius = d.width * 0.5f * 0.92f
        val fwdX = sin(heading)
        val fwdZ = cos(heading)
        val off0 = -d.length * 0.30f
        val off1 = 0f
        val off2 = d.length * 0.30f
        var hit = false
        for (pass in 0 until 2) {
            for (i in 0 until 3) {
                val off = when (i) {
                    0 -> off0
                    1 -> off1
                    else -> off2
                }
                val ox = px + fwdX * off
                val oz = pz + fwdZ * off
                map.grid.query(ox, oz, radius + 6f) { index ->
                    val b = map.buildings[index]
                    if (pushCircleOutOfPolygon(map, b, ox, oz, radius, pushTmp)) {
                        px += pushTmp[0]
                        pz += pushTmp[1]
                        hit = true
                    }
                }
            }
        }
        for (i in 0 until 3) {
            val off = when (i) {
                0 -> off0
                1 -> off1
                else -> off2
            }
            val ox = px + fwdX * off
            val oz = pz + fwdZ * off
            queryObstacles(ox, oz, radius + 1.5f) { obs ->
                val dx = ox - obs.x
                val dz = oz - obs.z
                val minR = radius + obs.radius
                val d2 = dx * dx + dz * dz
                if (d2 < minR * minR && d2 > 1e-5f) {
                    val dd = sqrt(d2)
                    val push = minR - dd
                    px += (dx / dd) * push
                    pz += (dz / dd) * push
                    hit = true
                }
            }
            for (ci in glbBuildingColliders.indices) {
                val col = glbBuildingColliders[ci]
                if (pushCircleOutOfObb(col, ox, oz, radius, pushTmp)) {
                    px += pushTmp[0]
                    pz += pushTmp[1]
                    hit = true
                }
            }
        }
        if (hit) {
            val cap = 4.5f
            if (speed > cap) speed = cap
            if (speed < -cap) speed = -cap
        }
        px = clampf(px, map.minX - 650f, map.maxX + 120f)
        pz = clampf(pz, map.minZ - 650f, map.maxZ + 120f)
    }

    private fun spawnBoats() {
        boats.clear()
        val xz = FloatArray(2)
        val dockSpots = arrayOf(
            doubleArrayOf(11.5652, 104.9347, 0.35, 1.0), // Sisowath Quay pier - Canoe
            doubleArrayOf(11.5648, 104.9349, 0.25, 0.0), // Sisowath Quay pier - Speedboat
            doubleArrayOf(11.5625, 104.9362, 0.45, 1.0), // Chaktomuk riverfront - Canoe
            doubleArrayOf(11.5621, 104.9365, 0.45, 0.0), // Chaktomuk riverfront - Speedboat
            doubleArrayOf(11.5562, 104.9395, 0.10, 1.0), // Koh Pich channel - Canoe
            doubleArrayOf(11.5558, 104.9397, 0.10, 0.0)  // Koh Pich channel - Speedboat
        )
        for (d in dockSpots) {
            map.worldFromLatLon(d[0], d[1], xz)
            var bx = xz[0]
            var bz = xz[1]
            for (step in 0..8) {
                if (map.inWater(bx, bz)) break
                bx += 4.5f
            }
            if (map.inWater(bx, bz)) {
                val mdl = if (d[3] > 0.5) VehicleModel.CANOE else VehicleModel.BOAT
                boats.add(WaterCraft(bx, bz, d[2].toFloat(), mdl, 0f, true, rndRange(0f, TWO_PI_F)))
            }
        }
        if (map.inWater(56f, -842f)) {
            boats.add(WaterCraft(52f, -842f, 0.6f, VehicleModel.CANOE, 0f, true, 0.4f))
            boats.add(WaterCraft(62f, -838f, -1.2f, VehicleModel.BOAT, 0f, true, 1.8f))
        }
        for (i in 0 until 14) {
            val rx = rndRange(880f, 1850f)
            val rz = rndRange(-2200f, 1800f)
            if (map.inWater(rx, rz)) {
                val mdl = if (i % 2 == 0) VehicleModel.CANOE else VehicleModel.BOAT
                val h = if (rnd01() < 0.5f) rndRange(-0.25f, 0.25f) else rndRange(PI_F - 0.25f, PI_F + 0.25f)
                val spd = if (mdl == VehicleModel.BOAT) rndRange(5.5f, 9.5f) else rndRange(2.4f, 4.2f)
                boats.add(WaterCraft(rx, rz, h, mdl, spd, false, rndRange(0f, TWO_PI_F)))
            }
        }
    }

    private fun updateBoats(dt: Float) {
        for (i in boats.indices) {
            val b = boats[i]
            b.bobPhase += dt * (if (b.docked) 1.8f else 3.2f)
            if (b.docked || b.speed <= 0.05f) continue
            val nx = b.x + sin(b.heading) * b.speed * dt
            val nz = b.z + cos(b.heading) * b.speed * dt
            if (map.inWater(nx, nz) && nx > map.minX && nx < map.maxX && nz > map.minZ && nz < map.maxZ) {
                b.x = nx
                b.z = nz
            } else {
                b.heading = wrapAngle(b.heading + PI_F * 0.85f)
            }
        }
    }

    private fun updatePlanes(dt: Float) {
        for (i in planes.indices) {
            val a = planes[i]
            a.orbitAngle += a.omega * dt
            a.x = a.centerX + cos(a.orbitAngle) * a.orbitR
            a.z = a.centerZ + sin(a.orbitAngle) * a.orbitR
            val dir = if (a.omega >= 0f) 1f else -1f
            a.heading = atan2(-sin(a.orbitAngle) * dir, cos(a.orbitAngle) * dir)
            a.bank = if (a.omega >= 0f) -0.18f else 0.18f
        }
    }

    fun update(rawDt: Float, rawIn: InputState) {
        drainPendingActions()
        if (!rawDt.isFinite() || rawDt <= 0f) return
        val dt = min(rawDt, 0.05f)
        var steerIn = if (rawIn.steer.isFinite()) rawIn.steer else 0f
        var moveYIn = if (rawIn.moveY.isFinite()) rawIn.moveY else 0f
        var throttleIn = if (rawIn.throttle.isFinite()) rawIn.throttle else 0f
        val brakeIn = if (rawIn.brake.isFinite()) rawIn.brake else 0f

        streetCheckTimer += dt
        if (streetCheckTimer >= 0.28f) {
            streetCheckTimer = 0f
            currentStreetName = map.nearestRoadName(px, pz, 45f)
        }

        // Route progress & optional auto-walk / auto-drive navigation
        val manualControl = abs(steerIn) > 0.14f || abs(moveYIn) > 0.14f || throttleIn > 0.14f || brakeIn > 0.14f
        if (manualControl && autoWalkEnabled) {
            autoWalkEnabled = false
        }
        val route = activeRoute
        if (route != null && route.waypointsX.isNotEmpty() && !routeArrived) {
            val arriveDist = if (onFoot) 6.5f else 11.0f
            while (routeWaypointIdx < route.waypointsX.size - 1) {
                val dxW = route.waypointsX[routeWaypointIdx] - px
                val dzW = route.waypointsZ[routeWaypointIdx] - pz
                if (dxW * dxW + dzW * dzW < arriveDist * arriveDist) {
                    routeWaypointIdx++
                } else {
                    break
                }
            }
            val lastIdx = route.waypointsX.lastIndex
            val dDest = hypot(route.waypointsX[lastIdx] - px, route.waypointsZ[lastIdx] - pz)
            if (routeWaypointIdx >= lastIdx && dDest < arriveDist) {
                routeArrived = true
                autoWalkEnabled = false
            } else if (autoWalkEnabled) {
                val tx = route.waypointsX[routeWaypointIdx]
                val tz = route.waypointsZ[routeWaypointIdx]
                val targetHeading = atan2(tx - px, tz - pz)
                val diff = angleDelta(heading, targetHeading)
                if (onFoot) {
                    steerIn = clampf(-diff * 1.4f, -1f, 1f)
                    moveYIn = 1f
                    throttleIn = if (dDest > 120f && abs(diff) < 0.35f) 0.9f else 0.35f
                } else {
                    steerIn = clampf(-diff * 1.6f, -1f, 1f)
                    throttleIn = if (abs(diff) > 0.65f) 0.25f else if (dDest < 35f) 0.30f else 0.62f
                }
            }
        }

        val prevPx = if (px.isFinite()) px else 0f
        val prevPz = if (pz.isFinite()) pz else 0f
        val prevHeading = if (heading.isFinite()) heading else 0f
        elapsed += dt

        if (rawIn.enterExit) {
            if (!onFoot) {
                if (isWatercraft(model)) {
                    boats.add(WaterCraft(px, pz, heading, model, 0f, true, elapsed))
                    var exitX = px - cos(heading) * 2.4f
                    var exitZ = pz + sin(heading) * 2.4f
                    for (angStep in 0 until 8) {
                        val a = angStep * (PI_F * 0.25f)
                        val tx = px + cos(a) * 3.2f
                        val tz = pz + sin(a) * 3.2f
                        if (!map.inWater(tx, tz)) {
                            exitX = tx; exitZ = tz; break
                        }
                    }
                    px = exitX
                    pz = exitZ
                    swimming = map.inWater(px, pz)
                    py = if (swimming) -0.08f else map.roadSurfaceY(px, pz)
                    speed = 0f
                    model = VehicleModel.SEDAN
                    onFoot = true
                } else {
                    carX = px
                    carZ = pz
                    carHeading = heading
                    px = carX - cos(carHeading) * 2.2f
                    pz = carZ + sin(carHeading) * 2.2f
                    py = map.roadSurfaceY(px, pz)
                    speed = 0f
                    onFoot = true
                }
            } else {
                var bestD2 = 36f
                var hijackIdx = -1
                var boatIdx = -1
                val dCar2 = (px - carX) * (px - carX) + (pz - carZ) * (pz - carZ)
                if (dCar2 < bestD2) {
                    bestD2 = dCar2
                    hijackIdx = -2
                }
                for (i in traffic.indices) {
                    val d2 = (px - traffic[i].x) * (px - traffic[i].x) + (pz - traffic[i].z) * (pz - traffic[i].z)
                    if (d2 < bestD2) {
                        bestD2 = d2
                        hijackIdx = i
                    }
                }
                var bestBoatD2 = 64f
                for (i in boats.indices) {
                    val d2 = (px - boats[i].x) * (px - boats[i].x) + (pz - boats[i].z) * (pz - boats[i].z)
                    if (d2 < bestBoatD2) {
                        bestBoatD2 = d2
                        boatIdx = i
                    }
                }
                if (boatIdx >= 0 && bestBoatD2 <= bestD2 + 12f) {
                    val b = boats.removeAt(boatIdx)
                    model = b.model
                    px = b.x
                    pz = b.z
                    heading = b.heading
                    py = 0f
                    speed = 0f
                    swimming = false
                    onFoot = false
                } else if (hijackIdx == -2) {
                    px = carX
                    pz = carZ
                    heading = carHeading
                    py = map.roadSurfaceY(px, pz)
                    onFoot = false
                } else if (hijackIdx >= 0) {
                    val t = traffic[hijackIdx]
                    model = t.model
                    px = t.x
                    pz = t.z
                    heading = t.heading
                    carX = px
                    carZ = pz
                    carHeading = heading
                    py = map.roadSurfaceY(px, pz)
                    onFoot = false
                    relocateTraffic(t, 50f, 240f)
                }
            }
        }

        if (abs(rawIn.lookYawDelta) > 1e-5f || abs(rawIn.lookPitchDelta) > 1e-5f || rawIn.isLooking) {
            camYaw = wrapAngle(camYaw - rawIn.lookYawDelta)
            camPitch = clampf(camPitch - rawIn.lookPitchDelta, -0.55f, 0.85f)
            lookIdleTimer = 0f
        } else {
            lookIdleTimer += dt
        }

        steerSmooth = approach(steerSmooth, clampf(steerIn, -1f, 1f), dt * 7f)

        if (onFoot) {
            // Camera-relative 360-degree walking so joystick up/down/left/right matches the screen view
            val joyMag = hypot(steerIn, moveYIn)
            val sprinting = (throttleIn > 0.5f && joyMag > 0.05f) || (throttleIn > 0.85f)
            swimming = map.inWater(px, pz)
            val maxWalk = if (swimming) {
                if (sprinting) 3.2f else 2.1f
            } else {
                if (sprinting) 6.8f else 3.4f
            }

            val moveInputX: Float
            val moveInputZ: Float
            val moveStrength: Float
            if (joyMag > 0.06f) {
                val jx = clampf(steerIn, -1f, 1f)
                val jy = clampf(moveYIn, -1f, 1f)
                val invMag = min(1f, joyMag) / max(0.001f, joyMag)
                val sx = jx * invMag
                val sy = jy * invMag
                moveInputX = sin(camYaw) * sy - cos(camYaw) * sx
                moveInputZ = cos(camYaw) * sy + sin(camYaw) * sx
                moveStrength = min(1f, joyMag)
                val targetHeading = atan2(moveInputX, moveInputZ)
                heading = wrapAngle(heading + angleDelta(heading, targetHeading) * clampf(dt * 12f, 0f, 1f))
            } else if (throttleIn > 0.05f) {
                moveInputX = sin(camYaw)
                moveInputZ = cos(camYaw)
                moveStrength = throttleIn
                heading = wrapAngle(heading + angleDelta(heading, camYaw) * clampf(dt * 10f, 0f, 1f))
            } else {
                moveInputX = sin(heading)
                moveInputZ = cos(heading)
                moveStrength = 0f
            }

            val targetSpd = moveStrength * maxWalk
            speed = approach(speed, targetSpd, dt * 10f)

            var surfY = map.roadSurfaceY(px, pz)
            // Allow climbing/standing on top of parked player car, nearby traffic vehicles, climbable props, and low podiums
            fun checkVehRoof(vx: Float, vz: Float, vH: Float, vModel: Int) {
                val vd = vehicleDims(vModel)
                val dx = px - vx
                val dz = pz - vz
                val maxR = vd.length * 0.55f + 0.5f
                if (dx * dx + dz * dz > maxR * maxR) return
                val fX = sin(vH); val fZ = cos(vH)
                val rX = cos(vH); val rZ = -sin(vH)
                val localZ = dx * fX + dz * fZ
                val localX = dx * rX + dz * rZ
                val hw = vd.width * 0.5f + 0.15f
                val hl = vd.length * 0.5f + 0.15f
                if (abs(localX) <= hw && abs(localZ) <= hl) {
                    val topY = map.roadSurfaceY(vx, vz) + vd.height * 0.88f
                    if (py >= topY - 0.85f) {
                        surfY = max(surfY, topY)
                    }
                }
            }
            checkVehRoof(carX, carZ, carHeading, model)
            for (ti in traffic.indices) {
                val tc = traffic[ti]
                checkVehRoof(tc.x, tc.z, tc.heading, tc.model)
            }
            queryObstacles(px, pz, 1.5f) { obs ->
                if (obs.climbable) {
                    val dx = px - obs.x; val dz = pz - obs.z
                    if (dx * dx + dz * dz <= (obs.radius + 0.25f) * (obs.radius + 0.25f) && py >= obs.topY - 0.75f) {
                        surfY = max(surfY, obs.topY)
                    }
                }
            }
            map.grid.query(px, pz, 3f) { index ->
                val b = map.buildings[index]
                if (b.height <= 4.5f) {
                    val bTop = map.terrainY(px, pz) + b.height
                    if (py >= bTop - 1.15f && pointInPolygon(map.buildPtsX, map.buildPtsZ, b.firstPt, b.ptCount, px, pz)) {
                        surfY = max(surfY, bTop)
                    }
                }
            }

            if (swimming) {
                py = approach(py, -0.08f + sin(walkPhase * 1.4f) * 0.04f, dt * 6f)
                jumpVel = 0f
            } else {
                if (rawIn.jump && py <= surfY + 0.08f) jumpVel = 6.2f
                jumpVel -= 15.5f * dt
                py += jumpVel * dt
                if (py <= surfY) {
                    py = surfY
                    jumpVel = 0f
                }
            }

            val moveDirX = if (moveStrength > 0.02f) moveInputX else sin(heading)
            val moveDirZ = if (moveStrength > 0.02f) moveInputZ else cos(heading)
            px += moveDirX * speed * dt
            pz += moveDirZ * speed * dt
            if (abs(speed) > 0.15f) {
                walkPhase += dt * (2.5f + abs(speed) * 2.2f)
            } else {
                walkPhase += dt * 1.6f
            }

            var insideBuilding = false
            map.grid.query(px, pz, 5f) { index ->
                val b = map.buildings[index]
                val bTop = map.terrainY(px, pz) + b.height
                if (b.height <= 2.2f && py >= bTop - 1.15f) return@query
                computeBuildingEntrance(map, b, entranceTmp)
                if (entranceTmp.valid && py <= map.terrainY(px, pz) + 1.8f) {
                    val dxD = px - entranceTmp.doorX
                    val dzD = pz - entranceTmp.doorZ
                    val alongEdge = dxD * entranceTmp.ex + dzD * entranceTmp.ez
                    val alongNorm = dxD * entranceTmp.nx + dzD * entranceTmp.nz
                    val inDoorCorridor = abs(alongEdge) <= (entranceTmp.halfW - 0.28f) && alongNorm in -1.35f..1.45f
                    val insideOuter = pointInPolygon(map.buildPtsX, map.buildPtsZ, b.firstPt, b.ptCount, px, pz)
                    if (inDoorCorridor) {
                        val maxLat = (entranceTmp.halfW - 0.34f).coerceAtLeast(0.25f)
                        if (abs(alongEdge) > maxLat) {
                            val pushLat = (abs(alongEdge) - maxLat) * (if (alongEdge > 0f) -1f else 1f)
                            px += entranceTmp.ex * pushLat
                            pz += entranceTmp.ez * pushLat
                        }
                        if (insideOuter) insideBuilding = true
                        return@query
                    }
                    if (insideOuter) {
                        insideBuilding = true
                        if (pushCircleInsidePolygon(map, b, px, pz, 0.70f, pushTmp)) {
                            px += pushTmp[0]
                            pz += pushTmp[1]
                        }
                        return@query
                    }
                }
                if (pushCircleOutOfPolygon(map, b, px, pz, 0.40f, pushTmp)) {
                    px += pushTmp[0]
                    pz += pushTmp[1]
                }
            }
            for (ci in glbBuildingColliders.indices) {
                val col = glbBuildingColliders[ci]
                if (pushCircleOutOfObb(col, px, pz, 0.40f, pushTmp)) {
                    px += pushTmp[0]
                    pz += pushTmp[1]
                }
            }
            queryObstacles(px, pz, 1.5f) { obs ->
                if (obs.climbable && py >= obs.topY - 0.75f) return@queryObstacles
                val dx = px - obs.x; val dz = pz - obs.z
                val minR = 0.50f + obs.radius
                val d2 = dx * dx + dz * dz
                if (d2 < minR * minR && d2 > 1e-5f) {
                    val dd = sqrt(d2)
                    px += (dx / dd) * (minR - dd)
                    pz += (dz / dd) * (minR - dd)
                }
            }
            fun pushFootOutOfVeh(vx: Float, vz: Float, vH: Float, vModel: Int) {
                val vd = vehicleDims(vModel)
                val topY = map.roadSurfaceY(vx, vz) + vd.height * 0.88f
                if (py >= topY - 0.85f) return
                val dx = px - vx; val dz = pz - vz
                val maxR = vd.length * 0.55f + 0.65f
                if (dx * dx + dz * dz > maxR * maxR) return
                val fX = sin(vH); val fZ = cos(vH)
                val rX = cos(vH); val rZ = -sin(vH)
                val localZ = dx * fX + dz * fZ
                val localX = dx * rX + dz * rZ
                val hw = vd.width * 0.5f + 0.42f
                val hl = vd.length * 0.5f + 0.42f
                if (abs(localX) < hw && abs(localZ) < hl) {
                    val penX = hw - abs(localX)
                    val penZ = hl - abs(localZ)
                    if (penX < penZ) {
                        val sgn = if (localX >= 0f) 1f else -1f
                        px += rX * penX * sgn
                        pz += rZ * penX * sgn
                    } else {
                        val sgn = if (localZ >= 0f) 1f else -1f
                        px += fX * penZ * sgn
                        pz += fZ * penZ * sgn
                    }
                }
            }
            pushFootOutOfVeh(carX, carZ, carHeading, model)
            for (ti in traffic.indices) {
                val tc = traffic[ti]
                pushFootOutOfVeh(tc.x, tc.z, tc.heading, tc.model)
            }
            px = clampf(px, map.minX - 650f, map.maxX + 120f)
            pz = clampf(pz, map.minZ - 650f, map.maxZ + 120f)

            timeOfDay += dt * (24f / 1440f)
            if (timeOfDay >= 24f) timeOfDay -= 24f
            updateTraffic(dt)
            updatePeds(dt)
        updateCombatAndPolice(dt, rawIn)
            updateCombatAndPolice(dt, rawIn)
            updateBoats(dt)
            updatePlanes(dt)

            val back = if (insideBuilding) 1.70f else 2.55f
            val pivotY = max(surfY, py) + 1.38f
            val horDist = back * cos(camPitch)
            val wantX = px - sin(camYaw) * horDist
            val wantZ = pz - cos(camYaw) * horDist
            val rawWantY = max(surfY + 0.35f, pivotY - sin(camPitch) * back + 0.28f)
            val wantY = if (insideBuilding) min(rawWantY, surfY + 2.45f) else rawWantY
            val k = clampf(dt * 12f, 0f, 1f)
            camX = lerpf(camX, wantX, k)
            camZ = lerpf(camZ, wantZ, k)
            camY = lerpf(camY, wantY, clampf(dt * 10f, 0f, 1f))
            var bIter = 0
            while (bIter < 8 && cameraBlocked(camX, camZ)) {
                camX = lerpf(camX, px, 0.34f)
                camZ = lerpf(camZ, pz, 0.34f)
                camY = lerpf(camY, wantY + 1.2f, 0.30f)
                bIter++
            }
            camFov = lerpf(camFov, 0.80f, clampf(dt * 4f, 0f, 1f))
            return
        }

        val maxSpeed = 46f
        val maxReverse = 11f
        val accel = 13.8f

        if (throttleIn > 0f) {
            speed += accel * throttleIn * (1f - 0.85f * clampf(speed / maxSpeed, 0f, 1f)) * dt
        }
        if (brakeIn > 0f) {
            if (speed > 0.4f) {
                speed -= 24f * brakeIn * dt
            } else {
                speed -= 7.5f * brakeIn * dt
                if (speed < -maxReverse) speed = -maxReverse
            }
        }
        if (rawIn.handbrake && abs(speed) > 1f) {
            speed *= max(0f, 1f - 1.6f * dt)
        }
        if (throttleIn <= 0f && brakeIn <= 0f) {
            val drag = 2.8f * dt + 0.010f * abs(speed) * dt
            if (speed > 0f) speed = max(0f, speed - drag)
            else if (speed < 0f) speed = min(0f, speed + drag)
        }
        speed = clampf(speed, -maxReverse, maxSpeed)

        val sp = abs(speed)
        var turnRate = 2.45f * clampf(sp / 3.5f, 0f, 1f) / (1f + sp * 0.032f)
        if (rawIn.handbrake && sp > 6f) turnRate *= 1.38f
        if (speed < 0f) turnRate = -turnRate
        heading -= steerSmooth * turnRate * dt

        val fwdX = sin(heading)
        val fwdZ = cos(heading)
        px += fwdX * speed * dt
        pz += fwdZ * speed * dt
        carX = px
        carZ = pz
        carHeading = heading
        distanceDriven += sp * dt

        timeOfDay += dt * (24f / 1440f)
        if (timeOfDay >= 24f) timeOfDay -= 24f
        collidePlayer()
        collideTraffic()
        if (isWatercraft(model)) {
            if (!map.inWater(px, pz)) {
                px = prevPx
                pz = prevPz
                speed *= -0.25f
            }
        } else {
            val wd = vehicleDims(model)
            val hw = wd.width * 0.48f
            val hl = wd.length * 0.48f
            val rx = cos(heading)
            val rz = -sin(heading)
            val hitsWater = map.inWater(px, pz) ||
                map.inWater(px + fwdX * hl + rx * hw, pz + fwdZ * hl + rz * hw) ||
                map.inWater(px + fwdX * hl - rx * hw, pz + fwdZ * hl - rz * hw) ||
                map.inWater(px - fwdX * hl + rx * hw, pz - fwdZ * hl + rz * hw) ||
                map.inWater(px - fwdX * hl - rx * hw, pz - fwdZ * hl - rz * hw)
            if (hitsWater) {
                px = prevPx
                pz = prevPz
                speed *= -0.25f
            }
            carX = px
            carZ = pz
            carHeading = heading
        }
        updateTraffic(dt)
        updatePeds(dt)
        updateBoats(dt)
        updatePlanes(dt)

        if (!px.isFinite() || !pz.isFinite() || !heading.isFinite() || !speed.isFinite()) {
            px = prevPx
            pz = prevPz
            carX = prevPx
            carZ = prevPz
            heading = prevHeading
            carHeading = prevHeading
            speed = 0f
        }

        if (!rawIn.isLooking && lookIdleTimer > 1.8f && sp > 1.5f) {
            camYaw = wrapAngle(camYaw + angleDelta(camYaw, heading) * clampf(dt * 3.6f, 0f, 1f))
            camPitch = lerpf(camPitch, 0.04f, clampf(dt * 2.5f, 0f, 1f))
        }
        val surfY = map.roadSurfaceY(px, pz)
        val twoWheel = (model == VehicleModel.MOTO || model == VehicleModel.TUKTUK)
        val back = if (twoWheel) (3.9f + sp * 0.04f) else (5.1f + sp * 0.045f)
        val baseHeight = surfY + (if (twoWheel) 2.05f else 2.25f) + sp * 0.016f
        val horDist = back * cos(camPitch)
        val wantX = px - sin(camYaw) * horDist
        val wantZ = pz - cos(camYaw) * horDist
        val wantY = max(surfY + 0.55f, baseHeight - sin(camPitch) * back * 0.7f)
        val k = clampf(dt * (8f + sp * 0.12f), 0f, 1f)
        camX = lerpf(camX, wantX, k)
        camZ = lerpf(camZ, wantZ, k)
        camY = lerpf(camY, wantY, clampf(dt * 6f, 0f, 1f))

        var bIter = 0
        while (bIter < 12 && cameraBlocked(camX, camZ)) {
            camX = lerpf(camX, px, 0.34f)
            camZ = lerpf(camZ, pz, 0.34f)
            camY = lerpf(camY, wantY + 2.2f, 0.30f)
            bIter++
        }
        camFov = lerpf(camFov, 0.86f + clampf(sp / maxSpeed, 0f, 1f) * 0.18f, clampf(dt * 2.5f, 0f, 1f))

        if (!camX.isFinite() || !camY.isFinite() || !camZ.isFinite() || !camYaw.isFinite() || !camFov.isFinite()) {
            camYaw = heading
            camX = px - sin(heading) * 5.8f
            camZ = pz - cos(heading) * 5.8f
            camY = surfY + 2.55f
            camFov = 0.86f
        }
    }
}
