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
    const val COUNT = 7
}

data class VehicleDims(val length: Float, val width: Float, val height: Float)

fun vehicleDims(model: Int): VehicleDims = when (model) {
    VehicleModel.SEDAN -> VehicleDims(4.85f, 1.84f, 1.46f)
    VehicleModel.TUKTUK -> VehicleDims(3.10f, 1.45f, 1.85f)
    VehicleModel.MOTO -> VehicleDims(2.00f, 0.78f, 1.62f)
    VehicleModel.PICKUP -> VehicleDims(5.35f, 1.92f, 1.86f)
    VehicleModel.BUS -> VehicleDims(10.60f, 2.48f, 3.20f)
    VehicleModel.TRUCK -> VehicleDims(7.80f, 2.42f, 3.30f)
    else -> VehicleDims(4.90f, 1.90f, 1.72f)
}

class InputState(
    @JvmField var steer: Float = 0f,
    @JvmField var moveY: Float = 0f,
    @JvmField var throttle: Float = 0f,
    @JvmField var brake: Float = 0f,
    @JvmField var handbrake: Boolean = false,
    @JvmField var jump: Boolean = false,
    @JvmField var enterExit: Boolean = false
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
    @JvmField var pace: Float = 1f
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
    @JvmField var crossing: Boolean = false,
    @JvmField var waiting: Boolean = false,
    @JvmField var waitTime: Float = 0f,
    @JvmField var targetX: Float = 0f,
    @JvmField var targetZ: Float = 0f,
    @JvmField var knockTime: Float = 0f,
    @JvmField var knockVX: Float = 0f,
    @JvmField var knockVZ: Float = 0f,
    @JvmField var stuckTime: Float = 0f,
    @JvmField var ghostTime: Float = 0f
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

class Game {
    val map = MapData()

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
    @JvmField var wantedStars: Int = 2

    @JvmField var camX: Float = 0f
    @JvmField var camY: Float = 8f
    @JvmField var camZ: Float = 14f
    @JvmField var camYaw: Float = 0f
    @JvmField var camFov: Float = 1.02f

    @JvmField var elapsed: Float = 0f
    @JvmField var timeOfDay: Float = 14.42f
    @JvmField var distanceDriven: Float = 0f
    @JvmField var fuel: Float = 0.82f
    @JvmField var playerVariant: Int = 0

    val traffic = ArrayList<TrafficCar>()
    val peds = ArrayList<Pedestrian>()
    val planes = ArrayList<Airplane>()

    /** The aircraft the player can actually board, taxi and fly. */
    val playerPlane = Airplane()

    @JvmField var inPlane: Boolean = false
    @JvmField var planeSpeed: Float = 0f
    @JvmField var planePitch: Float = 0f
    @JvmField var planeBank: Float = 0f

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
        spawnTraffic(58)
        planes.clear()
        planes.add(Airplane(0f, 108f, 0f, 0f, -0.15f, 580f, 0.2f, 0.055f, 0f, 0f))
        planes.add(Airplane(0f, 142f, 0f, 0f, 0.14f, 820f, 2.3f, -0.042f, 220f, -150f))
        planes.add(Airplane(0f, 178f, 0f, 0f, -0.12f, 1080f, 4.4f, 0.036f, -220f, 180f))
        parkAirportPlane()
        spawnPeds(96)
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
        inPlane = false
        planeSpeed = 0f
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
            model = VehicleModel.TUKTUK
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
            VehicleModel.SEDAN, VehicleModel.SUV, VehicleModel.SEDAN, VehicleModel.SEDAN,
            VehicleModel.PICKUP, VehicleModel.TUKTUK, VehicleModel.SEDAN, VehicleModel.SUV,
            VehicleModel.SEDAN, VehicleModel.SEDAN, VehicleModel.BUS, VehicleModel.TRUCK
        )
        for (i in 0 until count) {
            val road = drivableRoads[(rnd01() * drivableRoads.size).toInt() % drivableRoads.size]
            val len = roadTotal[road]
            val s = rndRange(0f, len)
            val dir = if (rnd01() < 0.5f) -1f else 1f
            val spd = rndRange(6f, 14f)
            val variant = (rnd01() * 99.99f).toInt() % 100
            val mdl = if (variant >= 60) VehicleModel.MOTO else baseModels[variant % 12]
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

            for (j in traffic.indices) {
                if (j == idx) continue
                val o = traffic[j]
                if (o.road == c.road && o.dir == c.dir) {
                    val ds = (o.s - c.s) * c.dir
                    if (ds > 0f && ds < 10.5f) {
                        yieldFactor = min(yieldFactor, if (ds < 6f) 0f else 0.35f)
                    }
                }
            }

            // Stop for pedestrians who are walking across in front of this car
            val fx = sin(c.heading)
            val fz = cos(c.heading)
            for (j in peds.indices) {
                val p = peds[j]
                if (p.waiting) continue
                val rx = p.x - c.x
                val rz = p.z - c.z
                val ahead = rx * fx + rz * fz
                val inPath = p.crossing || p.knockTime > 0f
                val reach = if (inPath) 11f else vehicleDims(c.model).length * 0.5f + 5f
                val halfLane = if (inPath) 2.4f else 1.6f
                if (ahead > 0f && ahead < reach && abs(rx * fz - rz * fx) < halfLane) {
                    yieldFactor = 0f
                    break
                }
            }
            c.pace = yieldFactor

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
            if (!hit && pushCircleOutOfPolygon(map, map.buildings[i], x, z, 1.3f, pushTmp)) {
                hit = true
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
            p.crossing = false
            p.waiting = false
            p.knockTime = 0f
            p.stuckTime = 0f
            p.ghostTime = 0f
            p.x = sx
            p.z = sz
            p.heading = sampleTmp[2] + (if (dir > 0f) 0f else PI_F)
            return true
        }
        return false
    }

    /** Sidewalk position beside a road. Writes into out3 (x, z, road heading). */
    private fun sidewalkPoint(road: Int, s: Float, sideSign: Float, out3: FloatArray): Boolean {
        if (!sampleRoad(road, s, out3)) return false
        val side = sideSign * (map.roadWidth(map.roads[road].cls) * 0.5f + 0.95f)
        val h = out3[2]
        out3[0] += cos(h) * side
        out3[1] -= sin(h) * side
        return true
    }

    private fun insideBuilding(x: Float, z: Float): Boolean {
        var hit = false
        map.grid.query(x, z, 3f) { i ->
            if (!hit && pushCircleOutOfPolygon(map, map.buildings[i], x, z, 0.3f, pushTmp)) hit = true
        }
        return hit
    }

    /** A straight walk is usable if it is short and does not go through water or a building. */
    private fun walkable(ax: Float, az: Float, bx: Float, bz: Float): Boolean {
        if (hypot(bx - ax, bz - az) > 40f) return false
        for (i in 1..4) {
            val t = i / 4f
            val x = ax + (bx - ax) * t
            val z = az + (bz - az) * t
            if (map.inWater(x, z) || insideBuilding(x, z)) return false
        }
        return true
    }

    private fun startCrossing(p: Pedestrian, tx: Float, tz: Float) {
        p.targetX = tx
        p.targetZ = tz
        p.crossing = true
        p.waiting = true
        p.waitTime = 0f
        p.heading = atan2(tx - p.x, tz - p.z)
    }

    private fun carThreatens(cx: Float, cz: Float, h: Float, p: Pedestrian): Boolean {
        val vx = p.targetX - p.x
        val vz = p.targetZ - p.z
        val len2 = max(vx * vx + vz * vz, 0.01f)
        var d = 0f
        while (d <= 22f) {
            val x = cx + sin(h) * d
            val z = cz + cos(h) * d
            val t = clampf(((x - p.x) * vx + (z - p.z) * vz) / len2, 0f, 1f)
            if (hypot(x - p.x - vx * t, z - p.z - vz * t) < 2.2f) return true
            d += 2f
        }
        return false
    }

    private fun safeToCross(p: Pedestrian): Boolean {
        if (!onFoot && abs(speed) > 1f && carThreatens(px, pz, heading, p)) return false
        for (c in traffic) {
            if (c.pace > 0.1f && carThreatens(c.x, c.z, c.heading, p)) return false
        }
        return true
    }

    /** Index of the painted zebra (same rule as WorldGeometryBuilder) passed between two road distances. */
    private fun crosswalkBetween(road: Int, a: Float, b: Float): Float {
        val rd = map.roads[road]
        if (rd.cls > RoadClass.TERTIARY || rd.ptCount < 2) return -1f
        for (end in 0..1) {
            val i0 = rd.firstPt + if (end == 0) 0 else rd.ptCount - 2
            val len = roadCum[i0 + 1] - roadCum[i0]
            val mx = (map.roadPtsX[i0] + map.roadPtsX[i0 + 1]) * 0.5f
            val mz = (map.roadPtsZ[i0] + map.roadPtsZ[i0 + 1]) * 0.5f
            if (len <= 28f || abs(mx) >= 950f || abs(mz) >= 950f) continue
            val s = roadCum[i0] + if (end == 0) 3.6f else len - 3.8f
            if (s >= min(a, b) && s < max(a, b)) return s
        }
        return -1f
    }

    private fun updatePeds(dt: Float) {
        for (i in peds.indices) {
            val p = peds[i]
            val len = roadTotal[p.road]
            if (len < 1f) continue
            val dpx = p.x - px
            val dpz = p.z - pz
            val far2 = dpx * dpx + dpz * dpz
            if (far2 > 220f * 220f) {
                relocatePed(p, 28f, 180f)
                continue
            }
            val pace = if (!onFoot && far2 < 4.5f * 4.5f) 0f else 1f

            if (p.ghostTime > 0f) p.ghostTime -= dt
            if (p.knockTime > 0f) {
                // Knocked down: slide, slow down, then get up
                p.knockTime -= dt
                val nx = p.x + p.knockVX * dt
                val nz = p.z + p.knockVZ * dt
                if (!insideBuilding(nx, nz) && !map.inWater(nx, nz)) {
                    p.x = nx
                    p.z = nz
                }
                val drag = max(0f, 1f - 3.5f * dt)
                p.knockVX *= drag
                p.knockVZ *= drag
                continue
            }

            if (p.crossing) {
                if (p.waiting) {
                    p.waitTime += dt
                    if (safeToCross(p)) {
                        p.waiting = false
                    } else if (p.waitTime > 20f) {
                        relocatePed(p, 60f, 180f)
                    }
                    continue
                }
                val dx = p.targetX - p.x
                val dz = p.targetZ - p.z
                val d = hypot(dx, dz)
                val step = p.speed * 1.15f * pace * dt
                if (d <= step || d < 0.05f) {
                    p.x = p.targetX
                    p.z = p.targetZ
                    p.crossing = false
                } else {
                    p.x += dx / d * step
                    p.z += dz / d * step
                    p.heading = atan2(dx, dz)
                    p.phase += dt * pace * (2f + p.speed * 2.5f)
                }
                continue
            }

            val prevS = p.s
            var nextS = p.s + p.speed * pace * dt * p.dir

            // Cross the road at a zebra crossing
            val zebra = crosswalkBetween(p.road, prevS, nextS)
            if (pace > 0f && zebra >= 0f && rnd01() < 0.5f &&
                sidewalkPoint(p.road, zebra, -p.sideSign, sampleTmp) &&
                walkable(p.x, p.z, sampleTmp[0], sampleTmp[1])
            ) {
                p.s = zebra
                p.sideSign = -p.sideSign
                startCrossing(p, sampleTmp[0], sampleTmp[1])
                continue
            }

            // Turn onto intersecting streets
            var newRoad = p.road
            var newS = nextS
            var newDir = p.dir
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
                        newRoad = mj.targetRoad
                        newS = mj.targetS
                        newDir = mj.targetDir
                        break
                    }
                }
            }
            val curLen = roadTotal[newRoad]
            if (newS > curLen || newS < 0f) {
                val links = if (newS > curLen) roadEndLinks[newRoad] else roadStartLinks[newRoad]
                if (links.isNotEmpty()) {
                    val pick = links[(rnd01() * links.size).toInt().coerceIn(0, links.size - 1)]
                    newRoad = pick.road
                    newS = pick.s
                    newDir = pick.dir
                } else {
                    p.dir = -p.dir
                    continue
                }
            }
            if (newRoad != p.road) {
                // Walk to the first clear sidewalk spot on the new street instead of jumping there.
                // The junction itself is usually asphalt, so look further along both sides.
                var ahead = 0f
                var found = false
                while (ahead <= 30f && !found) {
                    val s2 = newS + ahead * newDir
                    if (s2 < 0f || s2 > roadTotal[newRoad]) break
                    for (flip in 0..1) {
                        val side = if (flip == 0) p.sideSign else -p.sideSign
                        if (sidewalkPoint(newRoad, s2, side, sampleTmp) &&
                            !map.isOnRoad(sampleTmp[0], sampleTmp[1], 0.1f) &&
                            walkable(p.x, p.z, sampleTmp[0], sampleTmp[1])
                        ) {
                            p.road = newRoad
                            p.s = s2
                            p.dir = newDir
                            p.sideSign = side
                            startCrossing(p, sampleTmp[0], sampleTmp[1])
                            found = true
                            break
                        }
                    }
                    ahead += 1.5f
                }
                if (!found) p.dir = -p.dir
                continue
            }

            if (!sidewalkPoint(p.road, newS, p.sideSign, sampleTmp)) continue
            var nx = sampleTmp[0]
            var nz = sampleTmp[1]
            val h = sampleTmp[2]
            if (map.inWater(nx, nz)) {
                p.dir = -p.dir
                continue
            }

            // A side street cuts the sidewalk: stop at the kerb and cross it
            if (pace > 0f && map.isOnRoad(nx, nz, 0.1f)) {
                var ahead = 2f
                var found = false
                while (ahead <= 36f && !found) {
                    val s2 = newS + ahead * p.dir
                    if (s2 < 0f || s2 > roadTotal[p.road]) break
                    if (sidewalkPoint(p.road, s2, p.sideSign, sampleTmp) &&
                        !map.isOnRoad(sampleTmp[0], sampleTmp[1], 0.35f) &&
                        walkable(p.x, p.z, sampleTmp[0], sampleTmp[1])
                    ) {
                        p.s = s2
                        startCrossing(p, sampleTmp[0], sampleTmp[1])
                        found = true
                    }
                    ahead += 1.5f
                }
                if (!found) p.dir = -p.dir
                continue
            }

            map.grid.query(nx, nz, 3f) { bIdx ->
                if (pushCircleOutOfPolygon(map, map.buildings[bIdx], nx, nz, 0.55f, pushTmp)) {
                    nx += pushTmp[0]
                    nz += pushTmp[1]
                }
            }
            p.s = newS
            p.x = nx
            p.z = nz
            p.heading = h + (if (p.dir > 0f) 0f else PI_F)
            if (pace > 0f) p.phase += dt * (2f + p.speed * 2.5f)
        }
    }

    /** Pushes a circle out of a vehicle's rectangle. Result (new x, z) is written to out. */
    private fun pushOutOfCar(
        x: Float, z: Float, radius: Float,
        carCx: Float, carCz: Float, carH: Float, carModel: Int, out: FloatArray
    ): Boolean {
        val d = vehicleDims(carModel)
        val halfW = d.width * 0.5f + radius
        val halfL = d.length * 0.5f + radius
        val dx = x - carCx
        val dz = z - carCz
        if (abs(dx) > halfL + halfW || abs(dz) > halfL + halfW) return false
        val fx = sin(carH)
        val fz = cos(carH)
        var along = dx * fx + dz * fz
        var side = dx * fz - dz * fx
        if (abs(side) >= halfW || abs(along) >= halfL) return false
        if (halfW - abs(side) < halfL - abs(along)) {
            side = if (side >= 0f) halfW else -halfW
        } else {
            along = if (along >= 0f) halfL else -halfL
        }
        out[0] = carCx + along * fx + side * fz
        out[1] = carCz + along * fz - side * fx
        return true
    }

    private fun knockDown(p: Pedestrian) {
        if (!p.crossing) {
            // remember where he was walking so he returns there after getting up
            p.targetX = p.x
            p.targetZ = p.z
            p.crossing = true
        }
        p.waiting = false
        p.knockTime = 3.5f
        p.knockVX = sin(heading) * speed * 0.55f
        p.knockVZ = cos(heading) * speed * 0.55f
        p.heading = atan2(-p.knockVX, -p.knockVZ)
    }

    /** People never overlap cars: on-foot player vs every car, and pedestrians vs every car. */
    private fun resolveActorCollisions(dt: Float) {
        val out = FloatArray(2)
        if (onFoot && !swimming) {
            if (pushOutOfCar(px, pz, 0.4f, carX, carZ, carHeading, model, out)) {
                px = out[0]
                pz = out[1]
            }
            for (c in traffic) {
                if (pushOutOfCar(px, pz, 0.4f, c.x, c.z, c.heading, c.model, out)) {
                    px = out[0]
                    pz = out[1]
                }
            }
        }

        val carPx = if (onFoot) carX else px
        val carPz = if (onFoot) carZ else pz
        val carH = if (onFoot) carHeading else heading
        for (p in peds) {
            var pushed = false
            if (pushOutOfCar(p.x, p.z, 0.35f, carPx, carPz, carH, model, out)) {
                if (!onFoot && abs(speed) > 2.5f && p.knockTime <= 0f) {
                    knockDown(p)
                    speed *= 0.85f
                }
                p.x = out[0]
                p.z = out[1]
                pushed = true
            }
            if (p.ghostTime <= 0f) {
                for (c in traffic) {
                    if (pushOutOfCar(p.x, p.z, 0.35f, c.x, c.z, c.heading, c.model, out)) {
                        p.x = out[0]
                        p.z = out[1]
                        pushed = true
                    }
                }
            }
            if (!pushed) {
                p.stuckTime = 0f
                continue
            }
            if (!p.crossing) {
                // walk back to the sidewalk spot once the way is clear
                if (sidewalkPoint(p.road, p.s, p.sideSign, sampleTmp)) {
                    p.targetX = sampleTmp[0]
                    p.targetZ = sampleTmp[1]
                    p.crossing = true
                    p.waiting = false
                }
            }
            p.stuckTime += dt
            if (p.stuckTime > 2.5f) {
                // blocked by a stopped car for too long: let him slip past instead of deadlocking
                p.ghostTime = 2f
                p.stuckTime = 0f
            }
        }
    }

    private fun collideTraffic() {
        val pd = vehicleDims(model)
        for (i in traffic.indices) {
            val c = traffic[i]
            val d = vehicleDims(c.model)
            val dx = px - c.x
            val dz = pz - c.z
            val minD = (pd.length + d.length) * 0.28f + 0.30f
            val d2 = dx * dx + dz * dz
            if (d2 > minD * minD || d2 < 1e-4f) continue
            val dd = sqrt(d2)
            val push = min(minD - dd, 0.75f)
            px += (dx / dd) * push * 0.65f
            pz += (dz / dd) * push * 0.65f
            speed *= 0.72f
        }
    }

    fun nearVehicle(maxDist: Float = 6f): Boolean {
        if (!onFoot) return true
        if (nearPlane(max(maxDist, 18f))) return true
        val maxD2 = maxDist * maxDist
        val dCar2 = (px - carX) * (px - carX) + (pz - carZ) * (pz - carZ)
        if (dCar2 <= maxD2) return true
        for (i in traffic.indices) {
            val dx = px - traffic[i].x
            val dz = pz - traffic[i].z
            if (dx * dx + dz * dz <= maxD2) return true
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
        if (hit) {
            val cap = 6f
            if (speed > cap) speed = cap
            if (speed < -cap) speed = -cap
        }
        px = clampf(px, map.minX - 650f, map.maxX + 120f)
        pz = clampf(pz, map.minZ - 650f, map.maxZ + 120f)
    }

    /* ------------------------------------------------------------------
     * Flyable aircraft
     * ------------------------------------------------------------------ */

    private fun parkAirportPlane() {
        val p = playerPlane
        p.x = map.runwayAX
        p.z = map.runwayAZ + 180f
        p.y = map.roadSurfaceY(p.x, p.z) + 3.4f
        p.heading = map.airportHeading
        p.bank = 0f
        p.orbitR = 0f
        p.omega = 0f
        p.centerX = p.x
        p.centerZ = p.z
        if (!planes.contains(p)) planes.add(p)
    }

    fun nearPlane(maxDist: Float = 18f): Boolean {
        val dx = px - playerPlane.x
        val dz = pz - playerPlane.z
        return dx * dx + dz * dz <= maxDist * maxDist
    }

    private fun groundY(p: Airplane): Float = map.roadSurfaceY(p.x, p.z) + 3.4f

    private fun boardPlane() {
        val p = playerPlane
        inPlane = true
        onFoot = false
        px = p.x
        pz = p.z
        py = p.y
        heading = p.heading
        speed = 0f
        planeSpeed = 0f
        planePitch = 0f
        planeBank = 0f
        camFov = 0.95f
        currentStreetName = "ព្រលានយន្តហោះ"
    }

    private fun leavePlane() {
        val p = playerPlane
        inPlane = false
        onFoot = true
        speed = 0f
        planeSpeed = 0f
        planePitch = 0f
        val rightX = -cos(p.heading)
        val rightZ = sin(p.heading)
        px = p.x + rightX * 10f
        pz = p.z + rightZ * 10f
        py = map.roadSurfaceY(px, pz)
        heading = p.heading
        if (p.y < groundY(p)) p.y = groundY(p)
        camFov = 0.80f
    }

    private fun updatePlayerPlane(dt: Float, steerIn: Float, moveYIn: Float, throttleIn: Float, brakeIn: Float) {
        val p = playerPlane
        val g = groundY(p)
        val liftSpeed = 46f

        if (throttleIn > 0.05f) {
            planeSpeed += 30f * throttleIn * dt
        } else if (brakeIn > 0.05f) {
            planeSpeed -= (if (p.y > g + 2f) 18f else 42f) * brakeIn * dt
        } else {
            planeSpeed -= 1.6f * dt
        }
        planeSpeed = clampf(planeSpeed, 0f, 96f)

        val turnAuthority = 0.30f + clampf(planeSpeed / 70f, 0f, 1f) * 1.25f
        p.heading -= steerIn * turnAuthority * dt
        planeBank = lerpf(planeBank, -steerIn * 0.62f, clampf(dt * 3f, 0f, 1f))
        p.bank = planeBank
        planePitch = approach(planePitch, clampf(moveYIn, -1f, 1f) * 0.42f, dt * 2.4f)

        val fwdX = sin(p.heading)
        val fwdZ = cos(p.heading)
        p.x += fwdX * planeSpeed * dt
        p.z += fwdZ * planeSpeed * dt

        if (planeSpeed > liftSpeed) {
            val climb = (planeSpeed - liftSpeed) * 0.42f + planePitch * planeSpeed * 1.35f
            p.y += climb * dt
        } else {
            p.y -= 9f * dt
        }
        if (p.y < g) p.y = g
        if (p.y > 1400f) p.y = 1400f

        p.x = clampf(p.x, map.minX - 2500f, map.maxX + 2500f)
        p.z = clampf(p.z, map.minZ - 2500f, map.maxZ + 2500f)

        px = p.x
        pz = p.z
        py = p.y
        heading = p.heading
        speed = planeSpeed
        carHeading = p.heading
        distanceDriven += planeSpeed * dt

        timeOfDay += dt * (24f / 1440f)
        if (timeOfDay >= 24f) timeOfDay -= 24f
        updateTraffic(dt)
        updatePeds(dt)
        updatePlanes(dt)

        val back = 24f + planeSpeed * 0.22f
        val height = p.y + 9f + planeSpeed * 0.02f
        camX = lerpf(camX, p.x - fwdX * back, clampf(dt * 3.4f, 0f, 1f))
        camZ = lerpf(camZ, p.z - fwdZ * back, clampf(dt * 3.4f, 0f, 1f))
        camY = lerpf(camY, height, clampf(dt * 3f, 0f, 1f))
        camYaw += angleDelta(camYaw, p.heading) * clampf(dt * 4f, 0f, 1f)
        camFov = lerpf(camFov, 0.92f + clampf(planeSpeed / 96f, 0f, 1f) * 0.16f, clampf(dt * 2f, 0f, 1f))

        if (!p.x.isFinite() || !p.y.isFinite() || !p.z.isFinite() || !planeSpeed.isFinite()) {
            p.x = map.runwayAX
            p.z = map.runwayAZ + 180f
            p.y = g
            planeSpeed = 0f
        }
    }

    private fun updatePlanes(dt: Float) {
        for (i in planes.indices) {
            val a = planes[i]
            if (a === playerPlane) continue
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
            if (inPlane) {
                leavePlane()
            } else if (onFoot && nearPlane(18f)) {
                boardPlane()
            } else if (!onFoot) {
                carX = px
                carZ = pz
                carHeading = heading
                px = carX - cos(carHeading) * 2.2f
                pz = carZ + sin(carHeading) * 2.2f
                py = 0f
                speed = 0f
                onFoot = true
            } else {
                var bestD2 = 36f
                var hijackIdx = -1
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
                if (hijackIdx == -2) {
                    px = carX
                    pz = carZ
                    heading = carHeading
                    py = 0f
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
                    py = 0f
                    onFoot = false
                    relocateTraffic(t, 50f, 240f)
                }
            }
        }

        steerSmooth = approach(steerSmooth, clampf(steerIn, -1f, 1f), dt * 7f)

        if (inPlane) {
            updatePlayerPlane(dt, steerSmooth, moveYIn, throttleIn, brakeIn)
            return
        }

        if (onFoot) {
            heading -= steerSmooth * 2.6f * dt
            var moveAxis = if (abs(moveYIn) > 0.05f) moveYIn else throttleIn
            if (abs(moveYIn) <= 0.05f && throttleIn <= 0.05f && abs(steerIn) > 0.18f) {
                moveAxis = min(0.85f, abs(steerIn) * 0.85f)
            }
            val sprinting = (throttleIn > 0.5f && abs(moveYIn) > 0.05f) || (throttleIn > 0.85f)
            swimming = map.inWater(px, pz)
            val maxWalk = if (swimming) {
                if (sprinting) 3.2f else 2.1f
            } else {
                if (sprinting) 6.8f else 3.4f
            }
            val targetSpd = moveAxis * maxWalk
            speed = approach(speed, targetSpd, dt * 10f)

            val surfY = map.roadSurfaceY(px, pz)
            if (swimming) {
                py = approach(py, -0.78f, dt * 6f)
                jumpVel = 0f
            } else {
                if (rawIn.jump && py <= surfY + 0.05f) jumpVel = 5.6f
                jumpVel -= 15.5f * dt
                py += jumpVel * dt
                if (py <= surfY) {
                    py = surfY
                    jumpVel = 0f
                }
            }

            val fwdX = sin(heading)
            val fwdZ = cos(heading)
            px += fwdX * speed * dt
            pz += fwdZ * speed * dt
            if (abs(speed) > 0.15f) walkPhase += dt * (2.5f + abs(speed) * 2.2f)

            map.grid.query(px, pz, 5f) { index ->
                if (pushCircleOutOfPolygon(map, map.buildings[index], px, pz, 0.55f, pushTmp)) {
                    px += pushTmp[0]
                    pz += pushTmp[1]
                }
            }
            px = clampf(px, map.minX - 650f, map.maxX + 120f)
            pz = clampf(pz, map.minZ - 650f, map.maxZ + 120f)

            timeOfDay += dt * (24f / 1440f)
            if (timeOfDay >= 24f) timeOfDay -= 24f
            updateTraffic(dt)
            updatePeds(dt)
            resolveActorCollisions(dt)
            updatePlanes(dt)

            val back = 2.55f
            val height = 1.62f + py * 0.6f
            val wantX = px - fwdX * back
            val wantZ = pz - fwdZ * back
            val k = clampf(dt * 7.5f, 0f, 1f)
            camX = lerpf(camX, wantX, k)
            camZ = lerpf(camZ, wantZ, k)
            camY = lerpf(camY, height, clampf(dt * 6f, 0f, 1f))
            var bIter = 0
            while (bIter < 8 && cameraBlocked(camX, camZ)) {
                camX = lerpf(camX, px, 0.34f)
                camZ = lerpf(camZ, pz, 0.34f)
                camY = lerpf(camY, height + 1.4f, 0.30f)
                bIter++
            }
            camYaw += angleDelta(camYaw, heading) * clampf(dt * 7.5f, 0f, 1f)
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
        if (map.inWater(px, pz)) {
            px = prevPx
            pz = prevPz
            speed *= -0.25f
        }
        carX = px
        carZ = pz
        carHeading = heading
        updateTraffic(dt)
        updatePeds(dt)
        resolveActorCollisions(dt)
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

        val surfY = map.roadSurfaceY(px, pz)
        val twoWheel = (model == VehicleModel.MOTO || model == VehicleModel.TUKTUK)
        val back = if (twoWheel) (4.1f + sp * 0.04f) else (5.8f + sp * 0.05f)
        val height = surfY + (if (twoWheel) 2.15f else 2.55f) + sp * 0.018f
        val wantX = px - fwdX * back
        val wantZ = pz - fwdZ * back
        val k = clampf(dt * (5f + sp * 0.12f), 0f, 1f)
        camX = lerpf(camX, wantX, k)
        camZ = lerpf(camZ, wantZ, k)
        camY = lerpf(camY, height, clampf(dt * 3.5f, 0f, 1f))

        var bIter = 0
        while (bIter < 12 && cameraBlocked(camX, camZ)) {
            camX = lerpf(camX, px, 0.34f)
            camZ = lerpf(camZ, pz, 0.34f)
            camY = lerpf(camY, height + 2.2f, 0.30f)
            bIter++
        }
        camYaw += angleDelta(camYaw, heading) * clampf(dt * 5.2f, 0f, 1f)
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
