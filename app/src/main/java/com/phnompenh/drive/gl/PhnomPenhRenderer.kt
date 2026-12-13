package com.phnompenh.drive.gl

import android.content.Context
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import android.view.MotionEvent
import com.phnompenh.drive.engine.ActiveRoute
import com.phnompenh.drive.engine.CharacterRig
import com.phnompenh.drive.engine.CharAnimState
import com.phnompenh.drive.engine.EnvironmentMeshLibrary
import com.phnompenh.drive.audio.CityAudioEngine
import com.phnompenh.drive.engine.Game
import com.phnompenh.drive.engine.GlbBuiltModel
import com.phnompenh.drive.engine.GlbConfig
import com.phnompenh.drive.engine.GlbKind
import com.phnompenh.drive.engine.emitAnimatedGlbPart
import com.phnompenh.drive.engine.isWatercraft
import com.phnompenh.drive.engine.GlbLibraryBuilder
import com.phnompenh.drive.engine.InputState
import com.phnompenh.drive.engine.LandmarkLibrary
import com.phnompenh.drive.engine.LiveBuildingFootprint
import com.phnompenh.drive.engine.LiveStreetProp
import com.phnompenh.drive.engine.OsmLiveClient
import com.phnompenh.drive.engine.M4
import com.phnompenh.drive.engine.MapData
import com.phnompenh.drive.engine.NativeEngine
import com.phnompenh.drive.engine.Materials
import com.phnompenh.drive.engine.MeshBuilder
import com.phnompenh.drive.engine.MeshData
import com.phnompenh.drive.engine.MeshLODLevel
import com.phnompenh.drive.engine.PlaceCatalog
import com.phnompenh.drive.engine.PlaceEntry
import com.phnompenh.drive.engine.PropInstance
import com.phnompenh.drive.engine.PropKind
import com.phnompenh.drive.engine.TravelMode
import com.phnompenh.drive.engine.V3
import com.phnompenh.drive.engine.VehicleBodyArch
import com.phnompenh.drive.engine.VehicleMeshLibrary
import com.phnompenh.drive.engine.VehicleModel
import com.phnompenh.drive.engine.clampf
import com.phnompenh.drive.engine.cross
import com.phnompenh.drive.engine.generateProceduralPbrMaps
import com.phnompenh.drive.engine.getVehicleVariant
import com.phnompenh.drive.engine.normalize
import com.phnompenh.drive.engine.removeLandmarkOverlappingBuildings
import com.phnompenh.drive.engine.v3
import com.phnompenh.drive.engine.vehicleDims
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

private const val FOG_DENSITY = 0.00055f
private const val VIEW_DISTANCE = 450.0f
private const val VERTEX_PBR_BYTES = 60
private const val GLB_TREE_DRAW_DISTANCE = 320f

data class GraphicsSettings(
    val shadowQuality: Int = 2, // 0=Off, 1=Medium(1536), 2=High(2048)
    val grassDensity: Int = 2,  // 0=Low, 1=Medium, 2=High
    val viewDistance: Int = 1   // 0=Near, 1=Normal, 2=Far
)

private class GpuMesh(
    var vbo: Int = 0,
    var ibo: Int = 0,
    var indexCount: Int = 0
)

private class GlbGpuPart(
    val mesh: GpuMesh = GpuMesh(),
    var tex: Int = 0,
    var normalTex: Int = 0,
    var mrTex: Int = 0,
    var albedoMode: Float = 0f,   // 0 = vertex colour, 4 = sRGB texture, 5 = sRGB texture + alpha cutout
    var cutout: Boolean = false
)

private class GlbGpuModel(val kind: Int, val file: String, val name: String, val width: Float, val length: Float, val height: Float = 1.48f) {
    val parts = ArrayList<GlbGpuPart>()
}

private class VehicleGpuLODs {
    val body = Array(MeshLODLevel.LOD_COUNT) { GpuMesh() }
    val wheel = Array(MeshLODLevel.LOD_COUNT) { GpuMesh() }
}

class DriveInputController {
    private val lock = Any()
    private var steer = 0f
    private var moveY = 0f
    private var gas = false
    private var brake = false
    private var enterExit = false
    private var fire = false
    private var switchWeapon = false

    private var mapPanning = false
    private var mapPanLastX = 0f
    private var mapPanLastY = 0f

    private var joyPointerId = -1
    private var lookPointerId = -1
    private var lookLastX = 0f
    private var lookLastY = 0f
    private var lookYawDelta = 0f
    private var lookPitchDelta = 0f

    var viewWidth: Int = 1
    var viewHeight: Int = 1

    // Map bounds updated after map load
    @Volatile var mapMinX = -4500f
    @Volatile var mapMaxX = 4500f
    @Volatile var mapMinZ = -4500f
    @Volatile var mapMaxZ = 4500f

    // Player snapshot mirrored from simulation for UI hit testing
    @Volatile var simOnFoot = true
    @Volatile var simNearVehicle = false
    @Volatile var simPx = 0f
    @Volatile var simPz = 0f

    var fullMap = false
        private set
    var fullMapCenterX = 0f
        private set
    var fullMapCenterZ = 0f
        private set
    var fullMapRange = 1600f
        private set
    var onFullMapChanged: ((Boolean) -> Unit)? = null

    fun closeFullMap() {
        val changed = synchronized(lock) {
            if (fullMap) {
                fullMap = false
                mapPanning = false
                true
            } else {
                false
            }
        }
        if (changed) onFullMapChanged?.invoke(false)
    }

    fun onLostFocus() {
        synchronized(lock) {
            gas = false
            brake = false
            fire = false
            steer = 0f
            moveY = 0f
            joyPointerId = -1
            lookPointerId = -1
            lookYawDelta = 0f
            lookPitchDelta = 0f
        }
    }

    fun consumeInto(outInput: InputState, outHud: HudState) {
        synchronized(lock) {
            outInput.steer = steer
            outInput.moveY = moveY
            outInput.throttle = if (gas) 1f else 0f
            outInput.brake = if (brake) 1f else 0f
            outInput.jump = brake
            outInput.handbrake = false
            outInput.enterExit = enterExit
            enterExit = false
            outInput.fire = fire
            outInput.switchWeapon = switchWeapon
            switchWeapon = false
            outInput.lookYawDelta = lookYawDelta
            outInput.lookPitchDelta = lookPitchDelta
            outInput.isLooking = lookPointerId != -1
            lookYawDelta = 0f
            lookPitchDelta = 0f

            outHud.gasHeld = gas
            outHud.brakeHeld = brake
            outHud.fireHeld = fire
            outHud.fullMap = fullMap
            outHud.fullMapCenterX = fullMapCenterX
            outHud.fullMapCenterZ = fullMapCenterZ
            outHud.fullMapRange = fullMapRange
        }
    }

    fun handleTouchEvent(event: MotionEvent): Boolean {
        val w = viewWidth.toFloat()
        val h = viewHeight.toFloat()
        if (w <= 0f || h <= 0f) return true
        val masked = event.actionMasked
        val index = event.actionIndex
        val count = event.pointerCount
        val ax = w / h
        val isDown = masked == MotionEvent.ACTION_DOWN || masked == MotionEvent.ACTION_POINTER_DOWN

        synchronized(lock) {
            if (fullMap) {
                steer = 0f
                moveY = 0f
                gas = false
                brake = false
                if (count > 0) {
                    val sx = event.getX(0)
                    val sy = event.getY(0)
                    val hx = (2f * sx / w - 1f) * ax
                    val hy = 1f - 2f * sy / h
                    if (isDown) {
                        if (hx > ax - 0.28f && hy > 0.74f) {
                            fullMap = false
                            mapPanning = false
                            onFullMapChanged?.invoke(false)
                            return true
                        }
                        if (hypot(hx - (ax - 0.14f), hy - (-0.48f)) < 0.13f) {
                            fullMapRange = max(350f, fullMapRange * 0.68f)
                            return true
                        }
                        if (hypot(hx - (ax - 0.14f), hy - (-0.74f)) < 0.13f) {
                            fullMapRange = min(3500f, fullMapRange * 1.45f)
                            return true
                        }
                        if (hx < -ax + 0.42f && hy < -0.60f) {
                            fullMapCenterX = simPx
                            fullMapCenterZ = simPz
                            return true
                        }
                        mapPanning = true
                        mapPanLastX = sx
                        mapPanLastY = sy
                    } else if (masked == MotionEvent.ACTION_MOVE && mapPanning) {
                        val dx = sx - mapPanLastX
                        val dy = sy - mapPanLastY
                        mapPanLastX = sx
                        mapPanLastY = sy
                        val mPerPx = (2f * fullMapRange) / h
                        fullMapCenterX = clampf(fullMapCenterX - dx * mPerPx, mapMinX, mapMaxX)
                        fullMapCenterZ = clampf(fullMapCenterZ - dy * mPerPx, mapMinZ, mapMaxZ)
                    } else if (masked == MotionEvent.ACTION_UP || masked == MotionEvent.ACTION_CANCEL) {
                        mapPanning = false
                    }
                }
                return true
            }

            if (isDown && index in 0 until count) {
                val sx = event.getX(index)
                val sy = event.getY(index)
                val mmPixels = min(w, h) * 0.28f
                val mmCx = 0.035f * w + mmPixels * 0.5f
                val mmCy = 0.045f * h + mmPixels * 0.5f
                if (hypot(sx - mmCx, sy - mmCy) <= mmPixels * 0.54f) {
                    steer = 0f
                    moveY = 0f
                    gas = false
                    brake = false
                    onFullMapChanged?.invoke(true)
                    return true
                }
            }

            val onFoot = simOnFoot
            val canCar = simNearVehicle
            val joyX = -ax + 0.34f; val joyY = -0.58f
            val leftSteerX = -ax + 0.23f; val rightSteerX = -ax + 0.58f; val steerY = -0.60f
            val gasX = if (onFoot) ax - 0.25f else ax - 0.23f
            val gasY = if (onFoot) -0.60f else -0.58f
            val brkX = if (onFoot) ax - 0.60f else ax - 0.59f
            val brkY = if (onFoot) -0.68f else -0.64f
            val carX = if (onFoot) ax - 0.42f else ax - 0.40f
            val carY = if (onFoot) -0.30f else -0.26f
            val fireX = ax - 0.19f; val fireY = -0.26f
            val weapX = ax - 0.122f; val weapY = 0.862f

            if (isDown && index in 0 until count) {
                val pid = event.getPointerId(index)
                val sx = event.getX(index)
                val sy = event.getY(index)
                val hx = (2f * sx / w - 1f) * ax
                val hy = 1f - 2f * sy / h

                var hitControl = false
                if (onFoot && joyPointerId == -1 && hypot(hx - joyX, hy - joyY) < 0.36f) {
                    joyPointerId = pid
                    hitControl = true
                } else if (!onFoot && (hypot(hx - leftSteerX, hy - steerY) < 0.24f || hypot(hx - rightSteerX, hy - steerY) < 0.24f)) {
                    hitControl = true
                } else if (canCar && hypot(hx - carX, hy - carY) < 0.20f) {
                    enterExit = true
                    hitControl = true
                } else if (onFoot && hypot(hx - fireX, hy - fireY) < 0.18f) {
                    hitControl = true
                } else if (hypot(hx - weapX, hy - weapY) < 0.13f) {
                    switchWeapon = true
                    hitControl = true
                } else if (hypot(hx - gasX, hy - gasY) < 0.28f || hypot(hx - brkX, hy - brkY) < 0.24f) {
                    hitControl = true
                }

                if (!hitControl && lookPointerId == -1) {
                    lookPointerId = pid
                    lookLastX = sx
                    lookLastY = sy
                }
            }

            if (masked == MotionEvent.ACTION_MOVE && lookPointerId != -1) {
                val li = event.findPointerIndex(lookPointerId)
                if (li >= 0 && li < count) {
                    val sx = event.getX(li)
                    val sy = event.getY(li)
                    val dx = sx - lookLastX
                    val dy = sy - lookLastY
                    lookLastX = sx
                    lookLastY = sy
                    lookYawDelta += (dx / h) * 3.4f
                    lookPitchDelta += (dy / h) * 2.4f
                }
            }

            if (masked == MotionEvent.ACTION_POINTER_UP && index in 0 until count) {
                val upId = event.getPointerId(index)
                if (upId == joyPointerId) joyPointerId = -1
                if (upId == lookPointerId) lookPointerId = -1
            }

            var newSteer = 0f
            var newMoveY = 0f
            var newGas = false
            var newBrake = false
            var newFire = false

            for (i in 0 until count) {
                if (masked == MotionEvent.ACTION_POINTER_UP && i == index) continue
                val pid = event.getPointerId(i)
                val sx = event.getX(i)
                val sy = event.getY(i)
                val hx = (2f * sx / w - 1f) * ax
                val hy = 1f - 2f * sy / h

                if (pid == joyPointerId && onFoot) {
                    newSteer = clampf((hx - joyX) / 0.22f, -1f, 1f)
                    newMoveY = clampf((hy - joyY) / 0.22f, -1f, 1f)
                    continue
                }
                if (pid == lookPointerId) continue

                if (!onFoot && hx < 0f) {
                    val dL = hypot(hx - leftSteerX, hy - steerY)
                    val dR = hypot(hx - rightSteerX, hy - steerY)
                    if (dL < 0.24f) newSteer = -1f
                    else if (dR < 0.24f) newSteer = 1f
                } else if (hx >= 0f) {
                    val dGas = hypot(hx - gasX, hy - gasY)
                    val dBrk = hypot(hx - brkX, hy - brkY)
                    if (dGas < 0.28f) newGas = true
                    else if (dBrk < 0.24f) newBrake = true
                    if (onFoot && hypot(hx - fireX, hy - fireY) < 0.18f) newFire = true
                }
            }

            if (masked == MotionEvent.ACTION_UP || masked == MotionEvent.ACTION_CANCEL) {
                joyPointerId = -1
                lookPointerId = -1
                newSteer = 0f
                newMoveY = 0f
                newGas = false
                newBrake = false
                newFire = false
            }
            steer = newSteer
            moveY = newMoveY
            gas = newGas
            brake = newBrake
            fire = newFire
        }
        return true
    }
}

data class NavSnapshot(
    val lat: Double = 11.5564,
    val lon: Double = 104.9282,
    val wx: Float = 0f,
    val wz: Float = 0f,
    val headingRad: Float = 0f,
    val onFoot: Boolean = true,
    val currentStreet: String = "",
    val hasRoute: Boolean = false,
    val originName: String = "",
    val destName: String = "",
    val nextInstruction: String = "",
    val remainingMeters: Float = 0f,
    val totalMeters: Float = 0f,
    val autoWalk: Boolean = false,
    val arrived: Boolean = false,
    val mode: TravelMode = TravelMode.WALKING,
    val routeSource: String = ""
)

class PhnomPenhRenderer(
    private val context: Context,
    val inputController: DriveInputController,
    private val onReadyChanged: (ready: Boolean, error: String?) -> Unit,
    private val onRadioChanged: (active: Boolean) -> Unit,
    private val onNavSnapshot: (NavSnapshot) -> Unit = {}
) : GLSurfaceView.Renderer {

    companion object {
        private const val TAG = "PPDriveRenderer"
    }

    private val game = Game()
    private val inputState = InputState()
    private val hudState = HudState()
    private val upload = DirectUploadScratch()

    private var width = 1
    private var height = 1
    private var frame = 0L
    private var startNs = 0L
    private var lastNs = 0L
    private var ready = false
    private var failed = false
    private var initStep = 0
    private var radioActive = false

    // Shaders & uniforms
    private var texProg = 0; private var groundProg = 0; private var waterProg = 0
    private var hudProg = 0; private var skyProg = 0; private var pbrProg = 0; private var shadowProg = 0
    private var shadowFbo = 0; private var shadowDepthTex = 0
    @Volatile private var graphicsSettings: GraphicsSettings = loadSavedGraphicsSettings()
    @Volatile private var shadowMapSize: Int = if (graphicsSettings.shadowQuality == 1) 1536 else 2048
    @Volatile private var pendingShadowResize = false

    private fun loadSavedGraphicsSettings(): GraphicsSettings {
        val prefs = context.getSharedPreferences("phnompenh_gfx", Context.MODE_PRIVATE)
        return GraphicsSettings(
            shadowQuality = prefs.getInt("shadowQuality", 2).coerceIn(0, 2),
            grassDensity = prefs.getInt("grassDensity", 2).coerceIn(0, 2),
            viewDistance = prefs.getInt("viewDistance", 1).coerceIn(0, 2)
        )
    }

    fun getGraphicsSettings(): GraphicsSettings = graphicsSettings

    fun updateGraphicsSettings(next: GraphicsSettings) {
        val clamped = GraphicsSettings(
            shadowQuality = next.shadowQuality.coerceIn(0, 2),
            grassDensity = next.grassDensity.coerceIn(0, 2),
            viewDistance = next.viewDistance.coerceIn(0, 2)
        )
        val prevShadow = graphicsSettings.shadowQuality
        graphicsSettings = clamped
        context.getSharedPreferences("phnompenh_gfx", Context.MODE_PRIVATE).edit()
            .putInt("shadowQuality", clamped.shadowQuality)
            .putInt("grassDensity", clamped.grassDensity)
            .putInt("viewDistance", clamped.viewDistance)
            .apply()
        val newSize = if (clamped.shadowQuality == 1) 1536 else 2048
        if (clamped.shadowQuality > 0 && (newSize != shadowMapSize || prevShadow == 0)) {
            shadowMapSize = newSize
            pendingShadowResize = true
        }
    }

    private fun effectiveViewDistance(): Float = when (graphicsSettings.viewDistance) {
        0 -> 300f
        2 -> 640f
        else -> VIEW_DISTANCE
    }

    private var uTexMvp = -1; private var uTexTex = -1; private var uTexCam = -1
    private var uTexFog = -1; private var uTexFogColor = -1; private var uTexAlpha = -1
    private var uTexDay = -1; private var uTexNight = -1; private var uTexLightVP = -1
    private var uTexShadowTex = -1; private var uTexShadowParams = -1
    private var uTexAsphalt = -1; private var uTexAsphaltNorm = -1
    private var uTexSurfTex = -1; private var uTexBuildingPbr = -1

    private var uGroundMvp = -1; private var uGroundCam = -1; private var uGroundFog = -1
    private var uGroundFogColor = -1; private var uGroundGrass = -1
    private var uGroundSentTex = -1; private var uGroundSentRect = -1; private var uGroundHasSent = -1
    private var sentTex = 0
    private var sentRect = floatArrayOf(0f, 0f, 0f, 0f)   // minX, minZ, 1/width, 1/height of the Sentinel-2 texture (world metres)
    private var sentVegGrid: ByteArray? = null
    private var sentBuiltGrid: ByteArray? = null
    private var sentGridW = 0
    private var sentGridH = 0
    private var sentMinX = 0f
    private var sentMaxX = 0f
    private var sentMinZ = 0f
    private var sentMaxZ = 0f
    private val grassTmp = FloatArray(2)

    private var uWaterMvp = -1; private var uWaterCam = -1; private var uWaterTime = -1
    private var uWaterFog = -1; private var uWaterFogColor = -1; private var uWaterPlayer = -1
    private var uWaterSun = -1

    private var uHudMvp = -1; private var uHudClip = -1
    private var uSkySun = -1; private var uSkyAspect = -1; private var uSkyNight = -1
    private var uSkyTime = -1; private var uSkyCamFwd = -1; private var uSkyCamRight = -1
    private var uSkyCamUp = -1; private var uSkyTanHalfFov = -1
    private var uSkyTex = -1; private var uSkyHasTex = -1; private var uSkyFog = -1
    private var skyboxTex = 0

    private var uPbrMvp = -1; private var uPbrModel = -1; private var uPbrLightVP = -1
    private var uPbrCam = -1; private var uPbrSun = -1; private var uPbrDay = -1
    private var uPbrFogColor = -1; private var uPbrFog = -1; private var uPbrNight = -1
    private var uPbrNormTex = -1; private var uPbrSurfTex = -1; private var uPbrShadowTex = -1; private var uPbrShadowParams = -1
    private var uPbrPaint = -1; private var uPbrUsePaint = -1
    private var uPbrAlbedoTex = -1; private var uPbrAlbedoMode = -1
    private var uPbrGlbNormTex = -1; private var uPbrGlbMrTex = -1; private var uPbrGlbMaps = -1
    private var uPbrWindTime = -1; private var uPbrWindAmp = -1
    private var uShadMvp = -1

    // Textures
    private var facadeTex = 0
    private var asphaltTex = 0; private var asphaltNormTex = 0; private var grassTex = 0
    private var foliageTex = 0; private var monumentTex = 0; private var glassFacadeTex = 0; private var cambodianFlagTex = 0; private var buildingPbrTex = 0
    private var pbrNormTex = 0; private var pbrSurfTex = 0

    // Buffers
    private var roadVbo = 0; private var waterVbo = 0; private var groundVbo = 0; private var fullVbo = 0; private var groundVertCount = 0
    private var hudVbo = 0; private var minimapVbo = 0; private var routeVbo = 0
    private var roadVerts = 0; private var waterVerts = 0; private var minimapVerts = 0; private var routeVerts = 0
    private var builtRouteRev = -1
    private var lastNavEmitNs = 0L
    @Volatile private var osmStreaming = false
    private var lastOsmFetchX = Float.NaN
    private var lastOsmFetchZ = Float.NaN
    private var lastOsmAttemptNs = 0L
    @Volatile private var cachedPlaces: List<PlaceEntry>? = null

    private val chunks = HashMap<Long, ChunkGpu>()
    private val cellRangeTmp = IntArray(4)

    // 3D Libraries & GPU meshes
    private val vehLib = VehicleMeshLibrary()
    private val landmarkLib = LandmarkLibrary()
    private val envLib = EnvironmentMeshLibrary()

    // GLB models downloaded by tools/fetch_mint_glb.py (assets/models/mint)
    private val glbPeople = ArrayList<GlbGpuModel>()
    private val glbTrees = ArrayList<GlbGpuModel>()
    private val glbPalms = ArrayList<GlbGpuModel>()
    private val glbBenches = ArrayList<GlbGpuModel>()
    private val glbLamps = ArrayList<GlbGpuModel>()
    private val glbParkProps = ArrayList<GlbGpuModel>()
    private val glbShrubs = ArrayList<GlbGpuModel>()
    private val glbGrass = ArrayList<GlbGpuModel>()
    private val glbFlowers = ArrayList<GlbGpuModel>()
    private val glbRocks = ArrayList<GlbGpuModel>()
    private val glbFences = ArrayList<GlbGpuModel>()
    private val glbStalls = ArrayList<GlbGpuModel>()
    private val glbSigns = ArrayList<GlbGpuModel>()
    private val glbTrafficLights = ArrayList<GlbGpuModel>()
    private val glbBoats = ArrayList<GlbGpuModel>()
    private val glbModWalls = ArrayList<GlbGpuModel>()
    private val glbModWindows = ArrayList<GlbGpuModel>()
    private val glbModRoofs = ArrayList<GlbGpuModel>()
    private val glbModDoors = ArrayList<GlbGpuModel>()
    private val glbModDetails = ArrayList<GlbGpuModel>()
    private class ModPiece(val model: GlbGpuModel, val mat: M4, val isDetail: Boolean)
    private val chunkModBuildings = HashMap<Long, List<ModPiece>>(512)
    private val vehDynTmp = FloatArray(3)
    private class GlbBuildingPlacement(
        val modelIdx: Int,
        val x: Float, val z: Float,
        val yaw: Float,
        val sx: Float, val sy: Float, val sz: Float
    )
    private val glbBuildings = ArrayList<GlbGpuModel>()
    private val glbHouseIds = ArrayList<Int>()
    private val glbShopIds = ArrayList<Int>()
    private val glbTowerIds = ArrayList<Int>()
    private val glbBuildingPlacements = ArrayList<GlbBuildingPlacement>()
    private val glbVehicles = Array(VehicleModel.COUNT) { ArrayList<GlbGpuModel>() }
    private var glbVehicleTotal = 0
    private var glbPoliceCar: GlbGpuModel? = null
    private val glbPolicePeople = ArrayList<GlbGpuModel>()
    private val glbPolicePeopleSrc = ArrayList<GlbBuiltModel>()

    private val vehGpu = ArrayList<VehicleGpuLODs>()
    private val propGpu = Array(PropKind.COUNT) { Array(MeshLODLevel.LOD_COUNT) { GpuMesh() } }
    private val airplaneGpu = Array(MeshLODLevel.LOD_COUNT) { GpuMesh() }
    private val landmarkGpu = ArrayList<Array<GpuMesh>>()
    private val cambodianFlagClothGpu = GpuMesh()
    private val smallPoleFlagGpu = GpuMesh()
    private val powerLinesGpu = GpuMesh()
    private val bridgesGpu = GpuMesh()
    private val unitBoxGpu = GpuMesh()
    private var envPopulated = false
    private val propInstances = ArrayList<PropInstance>()

    // Per-frame scratch buffers
    private val hudVerts = FloatVec(8192)
    private val glbPeopleSrc = ArrayList<GlbBuiltModel>()
    private val glbAnimMesh = MeshData()
    private var glbAnimVbo = 0
    private var glbAnimIbo = 0
    private val tmpXZ = FloatArray(2)
    private val bgQuadBuf = ByteBuffer.allocateDirect(6 * 6 * 4).order(ByteOrder.nativeOrder())
    private val bgDiscBuf = ByteBuffer.allocateDirect(36 * 3 * 6 * 4).order(ByteOrder.nativeOrder())

    private fun aspect(): Float = if (height > 0) width.toFloat() / height.toFloat() else 1f

    fun isWorldReady(): Boolean = ready

    fun getMapDataOrNull(): MapData? = if (ready) game.map else null

    fun getPlacesCatalog(): List<PlaceEntry> {
        cachedPlaces?.let { return it }
        if (!ready) return emptyList()
        val built = PlaceCatalog.buildFromMap(game.map)
        cachedPlaces = built
        return built
    }

    fun findOfflineRoute(
        originLat: Double,
        originLon: Double,
        destLat: Double,
        destLon: Double,
        originName: String,
        destName: String,
        mode: TravelMode
    ): ActiveRoute {
        val xz0 = FloatArray(2)
        val xz1 = FloatArray(2)
        game.map.worldFromLatLon(originLat, originLon, xz0)
        game.map.worldFromLatLon(destLat, destLon, xz1)
        return game.roadGraph.findRoute(xz0[0], xz0[1], xz1[0], xz1[1], originName, destName, mode)
    }

    fun applyRoute(route: ActiveRoute, teleportToStart: Boolean, autoWalk: Boolean) {
        game.postAction {
            game.applyRoute(route, teleportToStart, autoWalk)
            emitNavSnapshot(force = true)
        }
    }

    fun switchPlayerVehicle(newModel: Int, newVariant: Int = 0) {
        game.postAction {
            game.model = newModel
            game.playerVariant = newVariant
            if (game.onFoot) {
                val fwdX = sin(game.heading)
                val fwdZ = cos(game.heading)
                val rightX = -cos(game.heading)
                val rightZ = sin(game.heading)
                game.carX = game.px + rightX * 2.15f + fwdX * 3.60f
                game.carZ = game.pz + rightZ * 2.15f + fwdZ * 3.60f
                game.carHeading = game.heading
            }
        }
    }

    fun teleportTo(lat: Double, lon: Double, onFoot: Boolean) {
        game.postAction {
            game.teleportToLatLon(lat, lon, preferOnFoot = onFoot)
            emitNavSnapshot(force = true)
        }
    }

    fun setAutoWalk(enabled: Boolean) {
        game.postAction {
            if (game.activeRoute != null && !game.routeArrived) {
                game.autoWalkEnabled = enabled
                emitNavSnapshot(force = true)
            }
        }
    }

    fun setTravelMode(walking: Boolean) {
        game.postAction {
            if (walking && !game.onFoot) {
                game.carX = game.px
                game.carZ = game.pz
                game.carHeading = game.heading
                game.px -= cos(game.carHeading) * 2.2f
                game.pz += sin(game.carHeading) * 2.2f
                game.speed = 0f
                game.onFoot = true
            } else if (!walking && game.onFoot) {
                game.px = game.carX
                game.pz = game.carZ
                game.heading = game.carHeading
                game.speed = 0f
                game.onFoot = false
            }
            emitNavSnapshot(force = true)
        }
    }

    fun clearRoute() {
        game.postAction {
            game.clearRoute()
            emitNavSnapshot(force = true)
        }
    }

    fun getCurrentRoute(): ActiveRoute? = game.activeRoute

    fun injectLiveBuildings(
        footprints: List<LiveBuildingFootprint>,
        onComplete: ((Int) -> Unit)? = null
    ) {
        if (footprints.isEmpty()) {
            onComplete?.invoke(0)
            return
        }
        game.postAction {
            val beforeSz = game.map.buildings.size
            val added = game.map.mergeLiveBuildings(footprints)
            if (added > 0) {
                cachedPlaces = null
                val ids = IntArray(1)
                for (entry in chunks.values) {
                    if (entry.vbo != 0) {
                        ids[0] = entry.vbo
                        GLES30.glDeleteBuffers(1, ids, 0)
                    }
                }
                chunks.clear()
                if (glbBuildings.isNotEmpty() || game.map.buildings.size != beforeSz) {
                    rebuildGlbBuildingPlacements()
                }
            }
            onComplete?.invoke(added)
        }
    }

    private fun rebuildGlbBuildingPlacements() {
            glbBuildingPlacements.clear()
            if (glbBuildings.isNotEmpty()) {
                val pxTmp = FloatVec(64)
                val pzTmp = FloatVec(64)
                val fit = FloatArray(7)
                for (bi in game.map.buildings.indices) {
                    if (!WorldGeometryBuilder.computeGlbBuildingFit(game.map, bi, pxTmp, pzTmp, fit)) continue
                    val cat = fit[6].toInt()
                    val pool = when (cat) {
                        2 -> when {
                            glbTowerIds.isNotEmpty() -> glbTowerIds
                            glbShopIds.isNotEmpty() -> glbShopIds
                            else -> glbHouseIds
                        }
                        1 -> when {
                            glbShopIds.isNotEmpty() -> glbShopIds
                            glbHouseIds.isNotEmpty() -> glbHouseIds
                            else -> glbTowerIds
                        }
                        else -> when {
                            glbHouseIds.isNotEmpty() -> glbHouseIds
                            glbShopIds.isNotEmpty() -> glbShopIds
                            else -> glbTowerIds
                        }
                    }
                    val hIdx = ((bi * 2654435761L) and 0x7FFFFFFFL).toInt()
                    val mIdx = if (pool.isNotEmpty()) pool[hIdx % pool.size] else (hIdx % glbBuildings.size)
                    val g = glbBuildings[mIdx]
                    val pw = fit[3]
                    val ph = fit[4]
                    val pd = fit[5]
                    val gw = max(0.25f, g.width)
                    val gd = max(0.25f, g.length)
                    // Choose 0 or 90-degree rotation to best match parcel orientation
                    val err0 = abs((pw / max(0.1f, pd)) - (gw / gd))
                    val err90 = abs((pw / max(0.1f, pd)) - (gd / gw))
                    val rot90 = err90 < err0 * 0.85f
                    val yaw = if (rot90) fit[2] + (Math.PI.toFloat() * 0.5f) else fit[2]
                    val boxW = if (rot90) pd else pw
                    val boxD = if (rot90) pw else pd
                    // Use exact old-system OSM building height (ph) while fitting footprint (pw x pd)
                    val sx = boxW
                    val sy = ph
                    val sz = boxD
                    glbBuildingPlacements.add(
                        GlbBuildingPlacement(mIdx, fit[0], fit[1], yaw, sx, sy, sz)
                    )
                }
            }
            game.glbBuildingColliders.clear()
            for (bp in glbBuildingPlacements) {
                game.glbBuildingColliders.add(
                    com.phnompenh.drive.engine.GlbBoxCollider(
                        bp.x, bp.z,
                        kotlin.math.cos(bp.yaw), -kotlin.math.sin(bp.yaw),
                        bp.sx * 0.47f, bp.sz * 0.47f
                    )
                )
            }
    }

    private fun applyBakedOsmProps(jsonBytes: ByteArray?) {
        if (jsonBytes == null || jsonBytes.isEmpty()) return
        try {
            val arr = org.json.JSONArray(String(jsonBytes, Charsets.UTF_8))
            if (arr.length() < 20) return
            val osmPts = ArrayList<PropInstance>(arr.length())
            for (i in 0 until arr.length()) {
                val rec = arr.optJSONArray(i) ?: continue
                val kindId = rec.optInt(0, -1)
                if (kindId !in 0 until PropKind.COUNT) continue
                val wx = rec.optDouble(1, 0.0).toFloat()
                val wz = rec.optDouble(2, 0.0).toFloat()
                val yaw = rec.optDouble(3, 0.0).toFloat()
                val sc = rec.optDouble(4, 1.0).toFloat()
                val roadMargin = when (kindId) {
                    PropKind.FENCE, PropKind.BARRIER -> 0.25f
                    PropKind.KHMER_STALL, PropKind.BENCH, PropKind.STREET_LAMP, PropKind.SHOP_SIGN -> 0.45f
                    else -> 1.15f
                }
                if (!game.map.isOnRoad(wx, wz, roadMargin) && !game.map.inWater(wx, wz)) {
                    val py = game.map.terrainY(wx, wz)
                    osmPts.add(PropInstance(kindId, com.phnompenh.drive.engine.V3(wx, py, wz), yaw, sc))
                }
            }
            if (osmPts.size < 50) return
            // Keep sidewalk utility poles only in 60m cells that have no OSM poles, replace all other procedural props
            val osmPoleCells = HashSet<Long>()
            for (op in osmPts) {
                if (op.kind == PropKind.UTILITY_POLE) {
                    val cx = kotlin.math.floor(op.pos.x / 60f).toInt()
                    val cz = kotlin.math.floor(op.pos.z / 60f).toInt()
                    osmPoleCells.add((cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL))
                }
            }
            val keptPoles = ArrayList<PropInstance>()
            for (ex in propInstances) {
                if (ex.kind == PropKind.UTILITY_POLE) {
                    val cx = kotlin.math.floor(ex.pos.x / 60f).toInt()
                    val cz = kotlin.math.floor(ex.pos.z / 60f).toInt()
                    if (!osmPoleCells.contains((cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL))) {
                        keptPoles.add(ex)
                    }
                }
            }
            propInstances.clear()
            for (op in osmPts) {
                if (propInstances.size >= 65_000) break
                propInstances.add(op)
            }
            for (kp in keptPoles) {
                if (propInstances.size >= 65_000) break
                propInstances.add(kp)
            }
        } catch (_: Throwable) {
        }
    }

    private fun injectLiveStreetProps(props: List<LiveStreetProp>, centerX: Float, centerZ: Float, replaceRadiusM: Float) {
        if (props.isEmpty()) return
        game.postAction {
            val r2 = replaceRadiusM * replaceRadiusM
            val it = propInstances.iterator()
            while (it.hasNext()) {
                val ex = it.next()
                val dx = ex.pos.x - centerX
                val dz = ex.pos.z - centerZ
                if (dx * dx + dz * dz < r2) {
                    it.remove()
                }
            }
            for (p in props) {
                if (propInstances.size >= 65_000) break
                val py = game.map.terrainY(p.wx, p.wz)
                propInstances.add(PropInstance(p.kind, com.phnompenh.drive.engine.V3(p.wx, py, p.wz), p.yaw, p.scale))
            }
        }
    }

    private fun maybeStreamLiveOsm() {
        if (!ready || osmStreaming) return
        val now = System.nanoTime()
        if (now - lastOsmAttemptNs < 12_000_000_000L) return
        val needFetch = lastOsmFetchX.isNaN() ||
            hypot(game.px - lastOsmFetchX, game.pz - lastOsmFetchZ) > 300f
        if (!needFetch) return

        osmStreaming = true
        lastOsmAttemptNs = now
        val fx = game.px
        val fz = game.pz
        lastOsmFetchX = fx
        lastOsmFetchZ = fz
        val (lat, lon) = game.map.latLonFromWorld(fx, fz)
        val t = Thread({
            try {
                val res = OsmLiveClient.fetchLiveBuildingsAround(lat, lon, game.map, radiusMeters = 520)
                if (res.footprints.isEmpty() && res.streetProps.isEmpty()) {
                    lastOsmFetchX = Float.NaN
                } else {
                    if (res.footprints.isNotEmpty()) {
                        injectLiveBuildings(res.footprints, null)
                    }
                    if (res.streetProps.isNotEmpty()) {
                        injectLiveStreetProps(res.streetProps, fx, fz, 480f)
                    }
                }
            } catch (_: Exception) {
            } finally {
                osmStreaming = false
            }
        }, "LiveOsmStream")
        t.isDaemon = true
        t.start()
    }

    private fun emitNavSnapshot(force: Boolean = false) {
        if (!ready) return
        val now = System.nanoTime()
        if (!force && now - lastNavEmitNs < 220_000_000L) return
        lastNavEmitNs = now
        val (lat, lon) = game.map.latLonFromWorld(game.px, game.pz)
        val route = game.activeRoute
        val step = game.currentRouteStep()
        onNavSnapshot(
            NavSnapshot(
                lat = lat,
                lon = lon,
                wx = game.px,
                wz = game.pz,
                headingRad = game.heading,
                onFoot = game.onFoot,
                currentStreet = game.currentStreetName,
                hasRoute = route != null,
                originName = route?.originName.orEmpty(),
                destName = route?.destName.orEmpty(),
                nextInstruction = step?.instruction.orEmpty(),
                remainingMeters = game.remainingRouteMeters(),
                totalMeters = route?.totalMeters ?: 0f,
                autoWalk = game.autoWalkEnabled,
                arrived = game.routeArrived,
                mode = route?.mode ?: if (game.onFoot) TravelMode.WALKING else TravelMode.DRIVING,
                routeSource = route?.sourceLabel.orEmpty()
            )
        )
    }

    private fun readAssetOrNull(path: String): ByteArray? = try {
        context.assets.open(path).use { it.readBytes() }
    } catch (_: Exception) {
        null
    }

    /** Optional ESA Sentinel-2 land-cover texture baked by tools/fetch_sentinel2.py; absent file = procedural ground only. */
    private fun loadSentinelLandCover() {
        sentTex = 0
        sentVegGrid = null
        sentBuiltGrid = null
        try {
            val meta = readAssetOrNull("tex/sentinel_landcover.json") ?: return
            val m = com.phnompenh.drive.engine.MiniJson.parse(String(meta, Charsets.UTF_8)) as? Map<*, *> ?: return
            val minX = (m["minX"] as? Number)?.toFloat() ?: return
            val maxX = (m["maxX"] as? Number)?.toFloat() ?: return
            val minZ = (m["minZ"] as? Number)?.toFloat() ?: return
            val maxZ = (m["maxZ"] as? Number)?.toFloat() ?: return
            if (maxX <= minX || maxZ <= minZ) return
            val pngBytes = readAssetOrNull("tex/sentinel_landcover.png") ?: return
            val tex = TextureLoader.loadTextureFromBytes(pngBytes, false)
            if (tex == 0) {
                Log.w(TAG, "Sentinel-2: tex/sentinel_landcover.png could not be decoded, using procedural ground")
                return
            }
            sentTex = tex
            sentRect = floatArrayOf(minX, minZ, 1f / (maxX - minX), 1f / (maxZ - minZ))
            sentMinX = minX; sentMaxX = maxX; sentMinZ = minZ; sentMaxZ = maxZ

            val opts = android.graphics.BitmapFactory.Options().apply {
                inPreferredConfig = android.graphics.Bitmap.Config.ARGB_8888
            }
            val bmp = android.graphics.BitmapFactory.decodeByteArray(pngBytes, 0, pngBytes.size, opts)
            if (bmp != null) {
                val w = bmp.width
                val h = bmp.height
                val px = IntArray(w * h)
                bmp.getPixels(px, 0, w, 0, 0, w, h)
                bmp.recycle()
                val veg = ByteArray(w * h)
                val built = ByteArray(w * h)
                for (i in px.indices) {
                    val c = px[i]
                    veg[i] = ((c ushr 16) and 0xFF).toByte()
                    built[i] = ((c ushr 8) and 0xFF).toByte()
                }
                sentGridW = w
                sentGridH = h
                sentVegGrid = veg
                sentBuiltGrid = built
            }
            Log.i(TAG, "Sentinel-2 land cover loaded: x $minX..$maxX, z $minZ..$maxZ, grid=${sentGridW}x${sentGridH}")
        } catch (t: Throwable) {
            sentTex = 0
            sentVegGrid = null
            sentBuiltGrid = null
            Log.w(TAG, "Sentinel-2 land cover skipped: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun sampleSentinelVeg(x: Float, z: Float): Float {
        val veg = sentVegGrid ?: return -1f
        val w = sentGridW; val h = sentGridH
        if (w <= 0 || h <= 0) return -1f
        val u = (x - sentRect[0]) * sentRect[2]
        val v = (z - sentRect[1]) * sentRect[3]
        if (u < 0f || u > 1f || v < 0f || v > 1f) return 0f
        val ix = min(w - 1, max(0, (u * w).toInt()))
        val iz = min(h - 1, max(0, (v * h).toInt()))
        return (veg[iz * w + ix].toInt() and 0xFF) / 255f
    }

    private fun sampleSentinelBuilt(x: Float, z: Float): Float {
        val built = sentBuiltGrid ?: return 0f
        val w = sentGridW; val h = sentGridH
        if (w <= 0 || h <= 0) return 0f
        val u = (x - sentRect[0]) * sentRect[2]
        val v = (z - sentRect[1]) * sentRect[3]
        if (u < 0f || u > 1f || v < 0f || v > 1f) return 0f
        val ix = min(w - 1, max(0, (u * w).toInt()))
        val iz = min(h - 1, max(0, (v * h).toInt()))
        return (built[iz * w + ix].toInt() and 0xFF) / 255f
    }

    private fun loadTextureAsset(path: String, repeat: Boolean = false): Int {
        val bytes = readAssetOrNull(path) ?: return 0
        return TextureLoader.loadTextureFromBytes(bytes, repeat)
    }

    private fun deleteGpuMesh(m: GpuMesh) {
        val ids = IntArray(1)
        if (m.vbo != 0) {
            ids[0] = m.vbo
            GLES30.glDeleteBuffers(1, ids, 0)
            m.vbo = 0
        }
        if (m.ibo != 0) {
            ids[0] = m.ibo
            GLES30.glDeleteBuffers(1, ids, 0)
            m.ibo = 0
        }
        m.indexCount = 0
    }

    private fun uploadGpuMesh(src: MeshData, out: GpuMesh) {
        deleteGpuMesh(out)
        if (src.empty()) return
        val ids = IntArray(2)
        GLES30.glGenBuffers(2, ids, 0)
        out.vbo = ids[0]
        out.ibo = ids[1]
        if (out.vbo == 0 || out.ibo == 0) {
            deleteGpuMesh(out)
            return
        }

        val vFloatCount = src.vertCount * 15
        upload.uploadExistingVbo(out.vbo, src.verts, vFloatCount, GLES30.GL_STATIC_DRAW)
        upload.uploadExistingIbo(out.ibo, src.indices, src.idxCount, GLES30.GL_STATIC_DRAW)
        out.indexCount = src.idxCount
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        ready = false
        failed = false
        initStep = 0
        shadowFbo = 0
        shadowDepthTex = 0
        roadVbo = 0
        waterVbo = 0
        groundVbo = 0
        fullVbo = 0
        hudVbo = 0
        minimapVbo = 0
        routeVbo = 0
        glbAnimVbo = 0
        glbAnimIbo = 0
        roadVerts = 0
        waterVerts = 0
        minimapVerts = 0
        routeVerts = 0
        builtRouteRev = -1
        chunks.clear()
        envPopulated = false
        propInstances.clear()
        vehGpu.clear()
        glbPeople.clear(); glbPeopleSrc.clear(); glbPolicePeople.clear(); glbPolicePeopleSrc.clear(); glbPoliceCar = null; glbTrees.clear(); glbPalms.clear(); glbBenches.clear(); glbLamps.clear(); glbParkProps.clear(); glbShrubs.clear(); glbGrass.clear(); glbFlowers.clear(); glbRocks.clear(); glbFences.clear(); glbStalls.clear(); glbSigns.clear(); glbTrafficLights.clear(); glbBoats.clear(); glbModWalls.clear(); glbModWindows.clear(); glbModRoofs.clear(); glbModDoors.clear(); glbModDetails.clear(); chunkModBuildings.clear()
        glbBuildings.clear(); glbHouseIds.clear(); glbShopIds.clear(); glbTowerIds.clear(); glbBuildingPlacements.clear()
        for (l in glbVehicles) l.clear()
        glbVehicleTotal = 0
        landmarkGpu.clear()
        cambodianFlagClothGpu.vbo = 0; cambodianFlagClothGpu.ibo = 0; cambodianFlagClothGpu.indexCount = 0
        smallPoleFlagGpu.vbo = 0; smallPoleFlagGpu.ibo = 0; smallPoleFlagGpu.indexCount = 0
        powerLinesGpu.vbo = 0; powerLinesGpu.ibo = 0; powerLinesGpu.indexCount = 0
        bridgesGpu.vbo = 0; bridgesGpu.ibo = 0; bridgesGpu.indexCount = 0
        for (p in propGpu.indices) {
            for (l in propGpu[p].indices) {
                propGpu[p][l].vbo = 0; propGpu[p][l].ibo = 0; propGpu[p][l].indexCount = 0
            }
        }
        for (l in airplaneGpu.indices) {
            airplaneGpu[l].vbo = 0; airplaneGpu[l].ibo = 0; airplaneGpu[l].indexCount = 0
        }
        GLES30.glClearColor(0.08f, 0.11f, 0.16f, 1f)
    }

    private fun initGameAndGl(): Boolean {
        val mapBytes = readAssetOrNull("map.ppmap")
        if (mapBytes == null) {
            onReadyChanged(false, "Cannot read assets/map.ppmap")
            return false
        }
        if (!game.init(mapBytes)) {
            onReadyChanged(false, "Map load failed: ${game.map.lastError}")
            return false
        }
        game.map.loadOsmRoofs(readAssetOrNull("osm_roofs.json"))
        removeLandmarkOverlappingBuildings(game, game.map)
        val spawnRoad = FloatArray(3)
        val hasRoad = game.map.nearestRoadPoint(15f, 88f, 40f, spawnRoad)
        val sx = if (hasRoad) spawnRoad[0] else 16f
        val sz = if (hasRoad) spawnRoad[1] else 88f
        val lookMon = kotlin.math.atan2(-sx, -sz)
        val fwdX = sin(lookMon); val fwdZ = cos(lookMon)
        val rightX = -cos(lookMon); val rightZ = sin(lookMon)
        game.resetPlayer(sx, sz, lookMon)
        game.model = VehicleModel.SEDAN
        game.onFoot = true
        // Place hero slightly left on Norodom Blvd and Tuk-Tuk parked neatly on the right curb facing the Monument
        game.px = sx - rightX * 1.15f
        game.pz = sz - rightZ * 1.15f
        game.carX = game.px + rightX * 2.15f + fwdX * 3.60f
        game.carZ = game.pz + rightZ * 2.15f + fwdZ * 3.60f
        game.carHeading = lookMon
        game.camYaw = lookMon
        game.camX = game.px - fwdX * 3.85f + rightX * 0.48f
        game.camZ = game.pz - fwdZ * 3.85f + rightZ * 0.48f
        game.camY = 1.92f
        game.camFov = 0.82f
        game.traffic.removeAll {
            hypot(it.x - game.px, it.z - game.pz) < 12f || hypot(it.x - game.carX, it.z - game.carZ) < 10f
        }
        // Spawn a Khmer Moto (Honda Dream) & Tuk-Tuk nearby along the curb so they are visible right at start
        game.traffic.add(
            com.phnompenh.drive.engine.TrafficCar(
                road = 0, s = 0f, dir = 1f, speed = 0f,
                model = VehicleModel.MOTO, variant = 65,
                x = game.px - rightX * 2.35f + fwdX * 5.20f,
                z = game.pz - rightZ * 2.35f + fwdZ * 5.20f,
                heading = lookMon
            )
        )
        game.traffic.add(
            com.phnompenh.drive.engine.TrafficCar(
                road = 0, s = 0f, dir = 1f, speed = 0f,
                model = VehicleModel.TUKTUK, variant = 5,
                x = game.px + rightX * 2.40f + fwdX * 11.50f,
                z = game.pz + rightZ * 2.40f + fwdZ * 11.50f,
                heading = lookMon
            )
        )

        inputController.mapMinX = game.map.minX
        inputController.mapMaxX = game.map.maxX
        inputController.mapMinZ = game.map.minZ
        inputController.mapMaxZ = game.map.maxZ

        texProg = Shaders.linkStandardProgram(Shaders.TEX_VS, Shaders.TEX_FS)
        groundProg = Shaders.linkStandardProgram(Shaders.GROUND_VS, Shaders.GROUND_FS)
        waterProg = Shaders.linkStandardProgram(Shaders.WATER_VS, Shaders.WATER_FS)
        hudProg = Shaders.linkStandardProgram(Shaders.HUD_VS, Shaders.HUD_FS)
        skyProg = Shaders.linkStandardProgram(Shaders.SKY_VS, Shaders.SKY_FS)
        pbrProg = Shaders.linkPbrProgram()
        shadowProg = Shaders.linkStandardProgram(Shaders.SHADOW_VS, Shaders.SHADOW_FS)
        if (texProg == 0 || groundProg == 0 || waterProg == 0 || hudProg == 0 || skyProg == 0 || pbrProg == 0 || shadowProg == 0) {
            onReadyChanged(false, "OpenGL ES 3 shader initialization failed")
            return false
        }

        uTexMvp = GLES30.glGetUniformLocation(texProg, "uMVP")
        uTexTex = GLES30.glGetUniformLocation(texProg, "uTex")
        uTexCam = GLES30.glGetUniformLocation(texProg, "uCam")
        uTexFog = GLES30.glGetUniformLocation(texProg, "uFog")
        uTexFogColor = GLES30.glGetUniformLocation(texProg, "uFogColor")
        uTexAlpha = GLES30.glGetUniformLocation(texProg, "uAlphaTest")
        uTexDay = GLES30.glGetUniformLocation(texProg, "uDayColor")
        uTexNight = GLES30.glGetUniformLocation(texProg, "uNight")
        uTexLightVP = GLES30.glGetUniformLocation(texProg, "uLightVP")
        uTexShadowTex = GLES30.glGetUniformLocation(texProg, "uShadowTex")
        uTexShadowParams = GLES30.glGetUniformLocation(texProg, "uShadowParams")
        uTexAsphalt = GLES30.glGetUniformLocation(texProg, "uAsphaltTex")
        uTexAsphaltNorm = GLES30.glGetUniformLocation(texProg, "uAsphaltNorm")
        uTexSurfTex = GLES30.glGetUniformLocation(texProg, "uSurfTex")
        uTexBuildingPbr = GLES30.glGetUniformLocation(texProg, "uBuildingPbrTex")

        uGroundMvp = GLES30.glGetUniformLocation(groundProg, "uMVP")
        uGroundGrass = GLES30.glGetUniformLocation(groundProg, "uGrassTex")
        uGroundCam = GLES30.glGetUniformLocation(groundProg, "uCam")
        uGroundFog = GLES30.glGetUniformLocation(groundProg, "uFog")
        uGroundFogColor = GLES30.glGetUniformLocation(groundProg, "uFogColor")
        uGroundSentTex = GLES30.glGetUniformLocation(groundProg, "uSentTex")
        uGroundSentRect = GLES30.glGetUniformLocation(groundProg, "uSentRect")
        uGroundHasSent = GLES30.glGetUniformLocation(groundProg, "uHasSent")

        uWaterMvp = GLES30.glGetUniformLocation(waterProg, "uMVP")
        uWaterCam = GLES30.glGetUniformLocation(waterProg, "uCam")
        uWaterTime = GLES30.glGetUniformLocation(waterProg, "uTime")
        uWaterFog = GLES30.glGetUniformLocation(waterProg, "uFog")
        uWaterFogColor = GLES30.glGetUniformLocation(waterProg, "uFogColor")
        uWaterPlayer = GLES30.glGetUniformLocation(waterProg, "uPlayer")
        uWaterSun = GLES30.glGetUniformLocation(waterProg, "uSun")

        uHudMvp = GLES30.glGetUniformLocation(hudProg, "uMVP")
        uHudClip = GLES30.glGetUniformLocation(hudProg, "uClip")
        uSkySun = GLES30.glGetUniformLocation(skyProg, "uSunDir")
        uSkyAspect = GLES30.glGetUniformLocation(skyProg, "uAspect")
        uSkyNight = GLES30.glGetUniformLocation(skyProg, "uNight")
        uSkyTime = GLES30.glGetUniformLocation(skyProg, "uTime")
        uSkyCamFwd = GLES30.glGetUniformLocation(skyProg, "uCamFwd")
        uSkyCamRight = GLES30.glGetUniformLocation(skyProg, "uCamRight")
        uSkyCamUp = GLES30.glGetUniformLocation(skyProg, "uCamUp")
        uSkyTanHalfFov = GLES30.glGetUniformLocation(skyProg, "uTanHalfFov")
        uSkyTex = GLES30.glGetUniformLocation(skyProg, "uSkyTex")
        uSkyHasTex = GLES30.glGetUniformLocation(skyProg, "uHasSkyTex")
        uSkyFog = GLES30.glGetUniformLocation(skyProg, "uFogColor")

        uPbrMvp = GLES30.glGetUniformLocation(pbrProg, "uMVP")
        uPbrModel = GLES30.glGetUniformLocation(pbrProg, "uModel")
        uPbrCam = GLES30.glGetUniformLocation(pbrProg, "uCam")
        uPbrSun = GLES30.glGetUniformLocation(pbrProg, "uSunDir")
        uPbrDay = GLES30.glGetUniformLocation(pbrProg, "uDayColor")
        uPbrFogColor = GLES30.glGetUniformLocation(pbrProg, "uFogColor")
        uPbrFog = GLES30.glGetUniformLocation(pbrProg, "uFog")
        uPbrNight = GLES30.glGetUniformLocation(pbrProg, "uNight")
        uPbrLightVP = GLES30.glGetUniformLocation(pbrProg, "uLightVP")
        uPbrNormTex = GLES30.glGetUniformLocation(pbrProg, "uNormTex")
        uPbrSurfTex = GLES30.glGetUniformLocation(pbrProg, "uSurfTex")
        uPbrShadowTex = GLES30.glGetUniformLocation(pbrProg, "uShadowTex")
        uPbrShadowParams = GLES30.glGetUniformLocation(pbrProg, "uShadowParams")
        uPbrPaint = GLES30.glGetUniformLocation(pbrProg, "uPaint")
        uPbrUsePaint = GLES30.glGetUniformLocation(pbrProg, "uUsePaint")
        uPbrAlbedoTex = GLES30.glGetUniformLocation(pbrProg, "uAlbedoTex")
        uPbrAlbedoMode = GLES30.glGetUniformLocation(pbrProg, "uAlbedoMode")
        uPbrGlbNormTex = GLES30.glGetUniformLocation(pbrProg, "uGlbNormTex")
        uPbrGlbMrTex = GLES30.glGetUniformLocation(pbrProg, "uGlbMrTex")
        uPbrGlbMaps = GLES30.glGetUniformLocation(pbrProg, "uGlbMaps")
        uPbrWindTime = GLES30.glGetUniformLocation(pbrProg, "uWindTime")
        uPbrWindAmp = GLES30.glGetUniformLocation(pbrProg, "uWindAmp")
        uShadMvp = GLES30.glGetUniformLocation(shadowProg, "uMVP")

        facadeTex = loadTextureAsset("tex/facade_atlas.pptex")
        if (facadeTex == 0) {
            onReadyChanged(false, "Missing required facade atlas texture")
            return false
        }

        asphaltTex = loadTextureAsset("tex/asphalt_albedo.png", true)
        asphaltNormTex = loadTextureAsset("tex/asphalt_normal.png", true)
        grassTex = loadTextureAsset("tex/grass_albedo.png", true)
        foliageTex = loadTextureAsset("tex/foliage_albedo.png", true)
        monumentTex = loadTextureAsset("tex/monument_stone_albedo.png", true)
        cambodianFlagTex = loadTextureAsset("tex/cambodian_flag.png", true)
        glassFacadeTex = loadTextureAsset("tex/glass_facade_albedo.png", true)
        buildingPbrTex = loadTextureAsset("tex/pbr_building_atlas.png", true)
        skyboxTex = loadTextureAsset("tex/skybox_panorama.jpg", true)
        loadSentinelLandCover()
        val bufs = IntArray(6)
        GLES30.glGenBuffers(6, bufs, 0)
        groundVbo = bufs[0]
        fullVbo = bufs[1]
        hudVbo = bufs[2]
        minimapVbo = bufs[3]
        glbAnimVbo = bufs[4]
        glbAnimIbo = bufs[5]

        val pbrMaps = generateProceduralPbrMaps(256)
        pbrNormTex = TextureLoader.uploadRgbaBytes(pbrMaps.normalRGBA, pbrMaps.size, pbrMaps.size, true)
        pbrSurfTex = TextureLoader.uploadRgbaBytes(pbrMaps.surfaceRGBA, pbrMaps.size, pbrMaps.size, true)
        val pbrSurfOverride = loadTextureAsset("tex/pbr_surface.png", true)
        if (pbrSurfOverride != 0) pbrSurfTex = pbrSurfOverride

        setupShadowFbo()

        vehLib.buildAll()
        envLib.buildAll()
        uploadPbrLibraries()
        try {
            loadGlbModels()
            if (glbVehicleTotal > 0) {
                game.model = VehicleModel.SEDAN
            }
        } catch (t: Throwable) {
            Log.e(TAG, "GLB loading failed, falling back to built-in models", t)
        }

        val gN = 140
        val gSpan = 9000f
        val gHalf = gSpan * 0.5f
        val gStep = gSpan / gN
        val gArr = FloatArray(gN * gN * 6 * 4)
        var gi = 0
        for (gz in 0 until gN) {
            val z0 = -gHalf + gz * gStep
            val z1 = z0 + gStep
            for (gx in 0 until gN) {
                val x0 = -gHalf + gx * gStep
                val x1 = x0 + gStep
                val y00 = game.map.terrainY(x0, z0); val l00 = game.map.landWeightAt(x0, z0)
                val y10 = game.map.terrainY(x1, z0); val l10 = game.map.landWeightAt(x1, z0)
                val y01 = game.map.terrainY(x0, z1); val l01 = game.map.landWeightAt(x0, z1)
                val y11 = game.map.terrainY(x1, z1); val l11 = game.map.landWeightAt(x1, z1)
                gArr[gi++] = x0; gArr[gi++] = y00; gArr[gi++] = z0; gArr[gi++] = l00
                gArr[gi++] = x1; gArr[gi++] = y10; gArr[gi++] = z0; gArr[gi++] = l10
                gArr[gi++] = x1; gArr[gi++] = y11; gArr[gi++] = z1; gArr[gi++] = l11
                gArr[gi++] = x0; gArr[gi++] = y00; gArr[gi++] = z0; gArr[gi++] = l00
                gArr[gi++] = x1; gArr[gi++] = y11; gArr[gi++] = z1; gArr[gi++] = l11
                gArr[gi++] = x0; gArr[gi++] = y01; gArr[gi++] = z1; gArr[gi++] = l01
            }
        }
        groundVertCount = gN * gN * 6
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, groundVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, gArr.size * 4, upload.asFloatBuffer(gArr, gArr.size), GLES30.GL_STATIC_DRAW)

        val fullQuad = floatArrayOf(-1f, -1f, 1f, -1f, 1f, 1f, -1f, 1f)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, fullVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, fullQuad.size * 4, upload.asFloatBuffer(fullQuad, fullQuad.size), GLES30.GL_STATIC_DRAW)

        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        return true
    }

    private fun setupShadowFbo() {
        val texIds = IntArray(1)
        GLES30.glGenTextures(1, texIds, 0)
        shadowDepthTex = texIds[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowDepthTex)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, shadowMapSize, shadowMapSize, 0,
            GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)

        val fboIds = IntArray(1)
        GLES30.glGenFramebuffers(1, fboIds, 0)
        shadowFbo = fboIds[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, shadowDepthTex, 0)
        val none = intArrayOf(GLES30.GL_NONE)
        GLES30.glDrawBuffers(1, none, 0)
        GLES30.glReadBuffer(GLES30.GL_NONE)
        if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
            GLES30.glDeleteFramebuffers(1, fboIds, 0)
            shadowFbo = 0
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
    }

    private fun uploadPbrLibraries() {
        for (i in 0 until vehLib.count()) {
            val gpu = VehicleGpuLODs()
            if (i == VehicleBodyArch.BOAT) {
                val a = vehLib.getByArch(i)
                for (l in 0 until MeshLODLevel.LOD_COUNT) {
                    uploadGpuMesh(a.body.lods[l], gpu.body[l])
                    uploadGpuMesh(a.wheel.lods[l], gpu.wheel[l])
                }
            }
            vehGpu.add(gpu)
        }
        for (p in 0 until PropKind.COUNT) {
            for (l in 0 until MeshLODLevel.LOD_COUNT) {
                uploadGpuMesh(envLib.getProp(p).lods[l], propGpu[p][l])
            }
        }
        for (l in 0 until MeshLODLevel.LOD_COUNT) {
            uploadGpuMesh(envLib.airplane.lods[l], airplaneGpu[l])
        }
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = max(1, w)
        height = max(1, h)
        inputController.viewWidth = width
        inputController.viewHeight = height
        GLES30.glViewport(0, 0, width, height)
    }

    /**
     * PUBG-style dense ground grass around the camera: deterministic world-grid patches using
     * yard_grass.glb / grass GLBs, placed directly on real vegetated / off-road ground (never on
     * asphalt, water, beaches, or inside buildings), with smooth distance fade and wind sway.
     */
    /**
     * Assembles 3D modular building parts (walls, windows, doors/shopfronts, balconies, and Khmer/modern roofs)
     * directly onto real OSM building footprints & heights, guided by Sentinel-2 satellite built-up/greenery data.
     */
    private fun buildChunkModularBuildings(map: MapData, cxCell: Int, czCell: Int): List<ModPiece> {
        if (glbModWalls.isEmpty() || glbModWindows.isEmpty() || glbModRoofs.isEmpty() || glbModDoors.isEmpty()) {
            return emptyList()
        }
        val pieces = ArrayList<ModPiece>(64)
        map.grid.forEachInCell(cxCell, czCell) { bi ->
            val b = map.buildings[bi]
            val n = b.ptCount
            if (n < 3) return@forEachInCell

            var cx = 0f; var cz = 0f
            var minX = Float.POSITIVE_INFINITY; var maxX = Float.NEGATIVE_INFINITY
            var minZ = Float.POSITIVE_INFINITY; var maxZ = Float.NEGATIVE_INFINITY
            for (k in 0 until n) {
                val x = map.buildPtsX[b.firstPt + k]
                val z = map.buildPtsZ[b.firstPt + k]
                cx += x; cz += z
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
            }
            cx /= n; cz /= n
            if (map.isOnRoad(cx, cz, 0.8f)) return@forEachInCell

            val spanX = maxX - minX
            val spanZ = maxZ - minZ
            if (spanX < 3.2f || spanZ < 3.2f) return@forEachInCell

            var area2 = 0f
            var longestLen = 0f
            var longestIdx = 0
            var fAx = 0f; var fAz = 0f; var fBx = 0f; var fBz = 0f
            for (k in 0 until n) {
                val i0 = b.firstPt + k
                val i1 = b.firstPt + ((k + 1) % n)
                val ax = map.buildPtsX[i0]; val az = map.buildPtsZ[i0]
                val bx = map.buildPtsX[i1]; val bz = map.buildPtsZ[i1]
                area2 += ax * bz - bx * az
                val el = hypot(bx - ax, bz - az)
                if (el > longestLen) {
                    longestLen = el
                    longestIdx = k
                    fAx = ax; fAz = az; fBx = bx; fBz = bz
                }
            }
            if (kotlin.math.abs(area2) < 10f) return@forEachInCell
            val ccw = area2 > 0f
            val fEx = fBx - fAx; val fEz = fBz - fAz
            val fLen = max(1e-4f, longestLen)
            val frontNx = if (ccw) fEz / fLen else -fEz / fLen
            val frontNz = if (ccw) -fEx / fLen else fEx / fLen
            val frontYaw = kotlin.math.atan2(frontNx, frontNz)
            val ux = frontNz; val uz = -frontNx
            var uMin = Float.POSITIVE_INFINITY; var uMax = Float.NEGATIVE_INFINITY
            var vMin = Float.POSITIVE_INFINITY; var vMax = Float.NEGATIVE_INFINITY
            for (k in 0 until n) {
                val x = map.buildPtsX[b.firstPt + k] - cx
                val z = map.buildPtsZ[b.firstPt + k] - cz
                val u = x * ux + z * uz
                val v = x * frontNx + z * frontNz
                if (u < uMin) uMin = u; if (u > uMax) uMax = u
                if (v < vMin) vMin = v; if (v > vMax) vMax = v
            }
            val uSpan = max(3.4f, uMax - uMin)
            val vSpan = max(3.4f, vMax - vMin)

            val satVeg = if (sentVegGrid != null) sampleSentinelVeg(cx, cz) else 0.25f
            val satBuilt = if (sentBuiltGrid != null) sampleSentinelBuilt(cx, cz) else 0.45f
            val isTower = b.height >= 15.5f || (b.kind == com.phnompenh.drive.engine.BuildingKind.HOTEL && satBuilt >= 0.48f && b.height >= 10f)
            val isShophouse = !isTower && (b.height >= 6.8f || b.kind == com.phnompenh.drive.engine.BuildingKind.APARTMENT || b.kind == com.phnompenh.drive.engine.BuildingKind.SHOP)
            val isVilla = !isTower && !isShophouse

            val floors = kotlin.math.round(b.height / 3.2f).toInt().coerceIn(1, 10)
            val floorScaleY = (b.height / floors) / 3.2f
            val baseTy = map.terrainY(cx, cz)

            var h = bi * 73856093 xor 19349663
            h = (h xor (h ushr 13)) * 1274126177
            val wallStyle = when {
                isTower -> intArrayOf(2, 5, 9)[(h and 0x7FFF) % 3]
                isShophouse -> intArrayOf(0, 1, 6)[(h and 0x7FFF) % 3]
                else -> intArrayOf(0, 3, 4, 6, 7)[(h and 0x7FFF) % 5]
            } % glbModWalls.size
            val winStyle = when {
                isTower -> intArrayOf(0, 3, 4, 5, 8, 9)[((h ushr 4) and 0x7FFF) % 6]
                isShophouse -> intArrayOf(3, 4, 8, 9)[((h ushr 4) and 0x7FFF) % 4]
                else -> intArrayOf(3, 5, 8)[((h ushr 4) and 0x7FFF) % 3]
            } % glbModWindows.size
            val doorStyle = when {
                isTower -> intArrayOf(0, 2, 5, 7)[((h ushr 8) and 0x7FFF) % 4]
                isShophouse -> intArrayOf(2, 3, 7, 8)[((h ushr 8) and 0x7FFF) % 4]
                else -> intArrayOf(1, 4, 6)[((h ushr 8) and 0x7FFF) % 3]
            } % glbModDoors.size
            val roofStyle = when {
                isTower -> intArrayOf(2, 7, 9)[((h ushr 12) and 0x7FFF) % 3]
                isShophouse -> intArrayOf(3, 4, 8)[((h ushr 12) and 0x7FFF) % 3]
                else -> intArrayOf(0, 1, 5, 6)[((h ushr 12) and 0x7FFF) % 4]
            } % glbModRoofs.size

            for (k in 0 until n) {
                val i0 = b.firstPt + k
                val i1 = b.firstPt + ((k + 1) % n)
                val ax = map.buildPtsX[i0]; val az = map.buildPtsZ[i0]
                val bx = map.buildPtsX[i1]; val bz = map.buildPtsZ[i1]
                val ex = bx - ax; val ez = bz - az
                val edgeLen = hypot(ex, ez)
                if (edgeLen < 2.2f) continue

                val nx = if (ccw) ez / edgeLen else -ez / edgeLen
                val nz = if (ccw) -ex / edgeLen else ex / edgeLen
                val yaw = kotlin.math.atan2(nx, nz)
                val bays = kotlin.math.round(edgeLen / 4.2f).toInt().coerceIn(1, 6)
                val bayScaleX = (edgeLen / (bays * 4.0f)) * 1.02f
                val isFront = (k == longestIdx)

                for (fl in 0 until floors) {
                    val fy = baseTy + fl * 3.2f * floorScaleY
                    for (by in 0 until bays) {
                        val t = (by + 0.5f) / bays
                        val px = ax + (bx - ax) * t
                        val pz = az + (bz - az) * t
                        val isDoorBay = (fl == 0 && isFront && by == bays / 2)
                        val isWinBay = !isDoorBay && ((fl > 0 && ((by + fl) % 2 == 0 || isTower)) || (fl == 0 && bays >= 2 && by != 0))
                        val model = when {
                            isDoorBay -> glbModDoors[doorStyle]
                            isWinBay -> glbModWindows[winStyle]
                            else -> glbModWalls[wallStyle]
                        }
                        val mm = M4.translate(V3(px, fy, pz)) * (M4.rotY(yaw) * M4.scale(bayScaleX, floorScaleY, 1f))
                        pieces.add(ModPiece(model, mm, false))

                        if (isShophouse && fl > 0 && isFront && isWinBay && glbModDetails.isNotEmpty()) {
                            val balcIdx = intArrayOf(0, 4, 8)[fl % 3] % glbModDetails.size
                            val bxPos = px + nx * 0.65f
                            val bzPos = pz + nz * 0.65f
                            val bm = M4.translate(V3(bxPos, fy, bzPos)) * (M4.rotY(yaw) * M4.scale(bayScaleX * 0.92f, 1f, 0.9f))
                            pieces.add(ModPiece(glbModDetails[balcIdx], bm, true))
                        }
                    }
                }
            }

            val roofModel = glbModRoofs[roofStyle]
            val rx = (uSpan / 4.0f).coerceIn(0.85f, 8.0f)
            val rz = (vSpan / 4.0f).coerceIn(0.85f, 8.0f)
            val ry = if (isVilla) 1.15f else 0.9f
            val rOffU = (uMin + uMax) * 0.5f
            val rOffV = (vMin + vMax) * 0.5f
            val roofX = cx + ux * rOffU + frontNx * rOffV
            val roofZ = cz + uz * rOffU + frontNz * rOffV
            val rm = M4.translate(V3(roofX, baseTy + b.height - 0.04f, roofZ)) * (M4.rotY(frontYaw) * M4.scale(rx, ry, rz))
            pieces.add(ModPiece(roofModel, rm, false))
        }
        return pieces
    }

    private fun drawModularBuildings(vp: M4, camFx: Float, camFz: Float) {
        if (chunkModBuildings.isEmpty()) return
        val map = game.map
        if (map.grid.empty) return
        val cell = map.grid.cellSize
        val viewDist = effectiveViewDistance()
        map.grid.cellRange(game.camX, game.camZ, viewDist, cellRangeTmp)
        val x0 = cellRangeTmp[0]; val z0 = cellRangeTmp[1]
        val x1 = cellRangeTmp[2]; val z1 = cellRangeTmp[3]
        if (x1 < x0 || z1 < z0) return

        GLES30.glUniform1f(uPbrWindAmp, 0f)
        GLES30.glUniform1f(uPbrUsePaint, 0f)
        for (cz in z0..z1) {
            for (cx in x0..x1) {
                val wx = map.grid.originX + (cx + 0.5f) * cell
                val wz = map.grid.originZ + (cz + 0.5f) * cell
                val dx = wx - game.camX; val dz = wz - game.camZ
                val dist = hypot(dx, dz)
                if (dist > viewDist) continue
                if (dist > cell * 2.0f && (dx * camFx + dz * camFz) < -cell * 2.2f) continue
                val key = (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)
                val pieces = chunkModBuildings[key] ?: continue
                val skipDetails = dist > 62f
                for (pi in pieces.indices) {
                    val p = pieces[pi]
                    if (skipDetails && p.isDetail) continue
                    drawGlbModel(p.model, p.mat, vp)
                }
            }
        }
    }
    private fun drawDynamicPubgGrass(vp: M4, camFx: Float, camFz: Float) {
        drawModularBuildings(vp, camFx, camFz)
        val gfx = graphicsSettings
        val step = when (gfx.grassDensity) {
            0 -> 5.2f
            1 -> 3.8f
            else -> 2.9f
        }
        val maxDist = when (gfx.grassDensity) {
            0 -> 34f
            1 -> 44f
            else -> 54f
        }
        val maxDist2 = maxDist * maxDist
        val hasGlb = glbGrass.isNotEmpty()
        val lodGroup = if (!hasGlb) envLib.getProp(PropKind.GRASS_TUFT) else null

        val minCx = kotlin.math.floor((game.camX - maxDist) / step).toInt()
        val maxCx = kotlin.math.floor((game.camX + maxDist) / step).toInt()
        val minCz = kotlin.math.floor((game.camZ - maxDist) / step).toInt()
        val maxCz = kotlin.math.floor((game.camZ + maxDist) / step).toInt()

        GLES30.glUniform1f(uPbrWindAmp, 0.055f)
        val hasSent = sentVegGrid != null
        for (cz in minCz..maxCz) {
            for (cx in minCx..maxCx) {
                var h = cx * 374761393 + cz * 668265263
                h = (h xor (h ushr 13)) * 1274126177
                val r0 = ((h ushr 0) and 0xFFFF) / 65535f
                val r1 = ((h ushr 16) and 0xFFFF) / 65535f
                val h2 = (h xor 0x5bd1e995) * 0x27d4eb2d
                val r2 = ((h2 ushr 0) and 0xFFFF) / 65535f
                val r3 = ((h2 ushr 16) and 0xFFFF) / 65535f

                val gx = (cx + 0.15f + r0 * 0.70f) * step
                val gz = (cz + 0.15f + r1 * 0.70f) * step
                val dx = gx - game.camX
                val dz = gz - game.camZ
                val dist2 = dx * dx + dz * dz
                if (dist2 > maxDist2) continue
                if (dist2 > 16f && (dx * camFx + dz * camFz) < -2.5f) continue

                if (game.map.coastSignedDist(gx, gz) >= -3.5f) continue
                if (game.map.inWater(gx, gz)) continue
                if (game.map.isOnRoad(gx, gz, 1.45f)) continue
                if (envLib.isInsideBuilding(game.map, gx, gz, 1.1f, grassTmp)) continue

                var vegBoost = 0.45f
                if (hasSent) {
                    val veg = sampleSentinelVeg(gx, gz)
                    val built = sampleSentinelBuilt(gx, gz)
                    if (veg < 0.18f && !(built < 0.42f && r2 > 0.34f)) continue
                    vegBoost = max(0.35f, veg)
                } else if (r2 < 0.22f) {
                    continue
                }

                val dist = sqrt(dist2)
                val fade = ((maxDist - dist) / 12f).coerceIn(0.15f, 1f)
                val gy = game.map.terrainY(gx, gz)
                val baseScale = (0.72f + r3 * 0.86f) * (0.85f + vegBoost * 0.35f) * fade
                val yaw = r0 * 6.283185f
                val gm = M4.translate(V3(gx, gy, gz)) * (M4.rotY(yaw) * M4.scale(baseScale, baseScale, baseScale))
                if (hasGlb) {
                    val gg = glbGrass[((h ushr 4) and 0x7FFFFFFF) % glbGrass.size]
                    drawGlbModel(gg, gm, vp)
                } else if (lodGroup != null) {
                    val lodIdx = if (dist2 < 18f * 18f) 0 else if (dist2 < 34f * 34f) 1 else 2
                    val gpu = propGpu[PropKind.GRASS_TUFT][lodIdx]
                    if (gpu.indexCount > 0) {
                        GLES30.glUniform1f(uPbrAlbedoMode, 0f)
                        GLES30.glUniform1f(uPbrUsePaint, 0f)
                        drawGpuMesh(gpu, gm, vp)
                    }
                }
            }
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        if (failed) return
        when (initStep) {
            0 -> {
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
                initStep = 1
                return
            }
            1 -> {
                val ok = try {
                    initGameAndGl()
                } catch (t: Throwable) {
                    Log.e(TAG, "initGameAndGl failed", t)
                    onReadyChanged(false, t.message ?: "Initialization failed")
                    false
                }
                if (!ok) {
                    failed = true
                    initStep = -1
                    return
                }
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
                initStep = 2
                return
            }
            2 -> {
                try {
                    System.gc()
                    if (roadVbo == 0) {
                        val sb = WorldGeometryBuilder.buildStaticGeometry(game, upload, minimapVbo)
                        roadVbo = sb.roadVbo
                        roadVerts = sb.roadVerts
                        waterVbo = sb.waterVbo
                        waterVerts = sb.waterVerts
                        minimapVbo = sb.minimapVbo
                        minimapVerts = sb.minimapVerts
                    }
                    ensureEnvironmentBuilt()
                    initStep = 3
                    ready = true
                    startNs = System.nanoTime()
                    lastNs = startNs
                    onReadyChanged(true, null)
                } catch (t: Throwable) {
                    Log.e(TAG, "Static world build failed", t)
                    failed = true
                    initStep = -1
                    onReadyChanged(false, t.message ?: "World build failed")
                }
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
                return
            }
        }
        if (!ready) return
        val nowNs = System.nanoTime()
        var dt = ((nowNs - lastNs) / 1e9).toFloat()
        lastNs = nowNs
        if (dt > 0.1f) dt = 0.1f
        if (dt < 0f) dt = 0f

        inputController.consumeInto(inputState, hudState)
        game.update(dt, inputState)
        hudState.steer = game.steerSmooth
        hudState.throttle = inputState.throttle
        hudState.brake = inputState.brake

        inputController.simOnFoot = game.onFoot
        inputController.simNearVehicle = game.nearVehicle(6f)
        inputController.simPx = game.px
        inputController.simPz = game.pz

        var nearCarGain = 0f
        var nearMotoGain = 0f
        for (ti in game.traffic.indices) {
            val tc = game.traffic[ti]
            val tdx = tc.x - game.px
            val tdz = tc.z - game.pz
            val d2 = tdx * tdx + tdz * tdz
            if (d2 < 52f * 52f) {
                val g = 1f - (sqrt(d2) / 52f)
                if (tc.model == VehicleModel.MOTO || tc.model == VehicleModel.TUKTUK) {
                    if (g > nearMotoGain) nearMotoGain = g
                } else {
                    if (g > nearCarGain) nearCarGain = g
                }
            }
        }
        CityAudioEngine.updateState(
            onFoot = game.onFoot,
            model = game.model,
            speed = game.speed,
            throttle = inputState.throttle,
            brake = inputState.brake,
            nearCarGain = nearCarGain,
            nearMotoGain = nearMotoGain
        )
        if (radioActive) {
            radioActive = false
            onRadioChanged(false)
        }

        emitNavSnapshot(force = false)
        maybeStreamLiveOsm()
        val timeSeconds = ((nowNs - startNs) / 1e9).toFloat()
        drawScene(timeSeconds)
    }

    private fun drawScene(timeSeconds: Float) {
        if (width <= 0 || height <= 0) return
        frame++

        if (roadVbo == 0) {
            val sb = WorldGeometryBuilder.buildStaticGeometry(game, upload, minimapVbo)
            roadVbo = sb.roadVbo
            roadVerts = sb.roadVerts
            waterVbo = sb.waterVbo
            waterVerts = sb.waterVerts
            minimapVbo = sb.minimapVbo
            minimapVerts = sb.minimapVerts
        }

        GLES30.glViewport(0, 0, width, height)

        val tod = game.timeOfDay
        val sunAngle = (tod - 6f) / 12f * PI.toFloat()
        val sunH = sin(sunAngle)
        val day = clampf(sunH * 1.8f + 0.18f, 0f, 1f)
        val night = 1f - day
        val sunDir = V3(cos(sunAngle) * 0.75f, clampf(sunH, -1f, 1f), 0.35f)
        val dayColor = V3(0.10f + 0.98f * day, 0.12f + 0.94f * day, 0.22f + 0.66f * day)
        val fogColor = V3(0.07f + 0.55f * day, 0.09f + 0.72f * day, 0.17f + 0.83f * day)

        GLES30.glClearColor(fogColor.x, fogColor.y, fogColor.z, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        val ax = aspect()
        val proj = M4.perspective(game.camFov, ax, 0.4f, 1200f)
        val eye = V3(game.camX, game.camY, game.camZ)
        val surfY = game.map.roadSurfaceY(game.px, game.pz)
        val pivotY = if (game.onFoot) max(surfY, game.py) + 1.38f else surfY + 1.25f
        val cosP = cos(game.camPitch)
        val at = V3(
            game.px + sin(game.camYaw) * cosP * 9f,
            pivotY + sin(game.camPitch) * 9f,
            game.pz + cos(game.camYaw) * cosP * 9f
        )
        val view = M4.lookAt(eye, at, V3(0f, 1f, 0f))
        val vp = proj * view
        if (pendingShadowResize && shadowDepthTex != 0) {
            pendingShadowResize = false
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowDepthTex)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_DEPTH_COMPONENT24, shadowMapSize, shadowMapSize, 0,
                GLES30.GL_DEPTH_COMPONENT, GLES30.GL_UNSIGNED_INT, null
            )
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }
        val shadowHalf = 32f
        val texelWorld = (shadowHalf * 2f) / max(1, shadowMapSize)
        val snapX = kotlin.math.floor(game.px / texelWorld) * texelWorld
        val snapZ = kotlin.math.floor(game.pz / texelWorld) * texelWorld
        val sunPos = v3(snapX, 0f, snapZ) + normalize(v3(sunDir.x, max(0.35f, sunDir.y), sunDir.z)) * 120f
        val lightView = M4.lookAt(sunPos, v3(snapX, 0f, snapZ), v3(0f, 1f, 0f))
        val lightProj = M4.ortho(-shadowHalf, shadowHalf, -shadowHalf, shadowHalf, 10f, 200f)
        val lightVP = lightProj * lightView

        ensureEnvironmentBuilt()
        renderShadowPass(lightVP)

        // Sky (360° skybox panorama + animated moving 3D clouds)
        val camFwd = normalize(at - eye)
        val camRight = normalize(cross(camFwd, V3(0f, 1f, 0f)))
        val camUp = cross(camRight, camFwd)
        val tanHalfFov = kotlin.math.tan(Math.toRadians(game.camFov.toDouble()) * 0.5).toFloat()
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(skyProg)
        GLES30.glUniform3f(uSkySun, sunDir.x, sunDir.y, sunDir.z)
        GLES30.glUniform1f(uSkyNight, night)
        GLES30.glUniform1f(uSkyAspect, ax)
        GLES30.glUniform1f(uSkyTime, timeSeconds)
        GLES30.glUniform3f(uSkyCamFwd, camFwd.x, camFwd.y, camFwd.z)
        GLES30.glUniform3f(uSkyCamRight, camRight.x, camRight.y, camRight.z)
        GLES30.glUniform3f(uSkyCamUp, camUp.x, camUp.y, camUp.z)
        GLES30.glUniform1f(uSkyTanHalfFov, tanHalfFov)
        GLES30.glUniform3f(uSkyFog, fogColor.x, fogColor.y, fogColor.z)
        if (skyboxTex != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, skyboxTex)
            GLES30.glUniform1i(uSkyTex, 0)
            GLES30.glUniform1f(uSkyHasTex, 1f)
        } else {
            GLES30.glUniform1f(uSkyHasTex, 0f)
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, fullVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_FAN, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)

        // Ground
        GLES30.glUseProgram(groundProg)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (grassTex != 0) grassTex else facadeTex)
        GLES30.glUniform1i(uGroundGrass, 0)
        if (sentTex != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE7)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, sentTex)
            GLES30.glUniform1i(uGroundSentTex, 7)
            GLES30.glUniform4f(uGroundSentRect, sentRect[0], sentRect[1], sentRect[2], sentRect[3])
            GLES30.glUniform1f(uGroundHasSent, 1f)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        } else {
            GLES30.glUniform1f(uGroundHasSent, 0f)
        }
        GLES30.glUniformMatrix4fv(uGroundMvp, 1, false, vp.m, 0)
        GLES30.glUniform3f(uGroundCam, eye.x, eye.y, eye.z)
        GLES30.glUniform3f(uGroundFogColor, fogColor.x, fogColor.y, fogColor.z)
        GLES30.glUniform1f(uGroundFog, FOG_DENSITY)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, groundVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 4, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, groundVertCount)
        GLES30.glDisableVertexAttribArray(0)

        // Water
        if (waterVerts > 0) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glUseProgram(waterProg)
            GLES30.glUniformMatrix4fv(uWaterMvp, 1, false, vp.m, 0)
            GLES30.glUniform3f(uWaterCam, eye.x, eye.y, eye.z)
            GLES30.glUniform3f(uWaterFogColor, fogColor.x, fogColor.y, fogColor.z)
            GLES30.glUniform1f(uWaterFog, FOG_DENSITY)
            GLES30.glUniform1f(uWaterTime, timeSeconds)
            GLES30.glUniform3f(uWaterSun, sunDir.x, sunDir.y, sunDir.z)
            GLES30.glUniform4f(uWaterPlayer, game.px, game.pz, game.speed, if (game.swimming) 1f else 0f)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, waterVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 32, 0)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, waterVerts)
            GLES30.glDisableVertexAttribArray(0)
            GLES30.glDisable(GLES30.GL_BLEND)
        }

        // Roads & streamed building chunks
        GLES30.glUseProgram(texProg)
        GLES30.glUniformMatrix4fv(uTexMvp, 1, false, vp.m, 0)
        GLES30.glUniform3f(uTexCam, eye.x, eye.y, eye.z)
        GLES30.glUniform3f(uTexFogColor, fogColor.x, fogColor.y, fogColor.z)
        GLES30.glUniform1f(uTexFog, FOG_DENSITY)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glUniform1i(uTexTex, 0)
        GLES30.glUniform3f(uTexDay, dayColor.x, dayColor.y, dayColor.z)
        GLES30.glUniform1f(uTexNight, night)
        GLES30.glUniformMatrix4fv(uTexLightVP, 1, false, lightVP.m, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowDepthTex)
        GLES30.glUniform1i(uTexShadowTex, 2)
        GLES30.glUniform2f(
            uTexShadowParams,
            if (graphicsSettings.shadowQuality > 0) 1f else 0f,
            1f / max(1, shadowMapSize)
        )
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (asphaltTex != 0) asphaltTex else facadeTex)
        GLES30.glUniform1i(uTexAsphalt, 3)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (asphaltNormTex != 0) asphaltNormTex else pbrNormTex)
        GLES30.glUniform1i(uTexAsphaltNorm, 4)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE5)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pbrSurfTex)
        GLES30.glUniform1i(uTexSurfTex, 5)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE6)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (buildingPbrTex != 0) buildingPbrTex else pbrSurfTex)
        GLES30.glUniform1i(uTexBuildingPbr, 6)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)

        GLES30.glUniform1f(uTexAlpha, 0f)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, facadeTex)
        if (roadVerts > 0) {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, roadVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 32, 0)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 32, 12)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, 32, 20)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, roadVerts)
        }
        drawChunks()
        drawActiveRoute3D()
        GLES30.glUniform1f(uTexNight, 0f)
        GLES30.glUniform1f(uTexAlpha, 0f)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(2)

        // PBR 3D scene pass
        drawPbrScene(vp, lightVP, night, sunDir, dayColor, fogColor, timeSeconds)

        // Fullscreen interactive city map
        if (hudState.fullMap && minimapVerts > 0) {
            GLES30.glViewport(0, 0, width, height)
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glUseProgram(hudProg)
            GLES30.glUniform4f(uHudClip, 0f, 0f, 0f, 0f)
            val ident = M4.identity()
        GLES30.glUniform1f(uPbrUsePaint, 0f)
            GLES30.glUniformMatrix4fv(uHudMvp, 1, false, ident.m, 0)

            bgQuadBuf.clear()
            val bgFb = bgQuadBuf.asFloatBuffer()
            val bgCoords = floatArrayOf(
                -1f, -1f, 0.07f, 0.09f, 0.12f, 0.96f,
                1f, -1f, 0.07f, 0.09f, 0.12f, 0.96f,
                1f, 1f, 0.07f, 0.09f, 0.12f, 0.96f,
                -1f, -1f, 0.07f, 0.09f, 0.12f, 0.96f,
                1f, 1f, 0.07f, 0.09f, 0.12f, 0.96f,
                -1f, 1f, 0.07f, 0.09f, 0.12f, 0.96f
            )
            bgFb.put(bgCoords)
            bgQuadBuf.position(0)

            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, bgCoords.size * 4, bgQuadBuf, GLES30.GL_DYNAMIC_DRAW)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 24, 0)
            GLES30.glEnableVertexAttribArray(3)
            GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, 24, 8)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 6)

            val rx = hudState.fullMapRange * ax
            val rz = hudState.fullMapRange
            val mm = M4.ortho(
                hudState.fullMapCenterX - rx, hudState.fullMapCenterX + rx,
                hudState.fullMapCenterZ + rz, hudState.fullMapCenterZ - rz,
                -100f, 100f
            )
            GLES30.glUniformMatrix4fv(uHudMvp, 1, false, mm.m, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, minimapVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 24, 0)
            GLES30.glEnableVertexAttribArray(3)
            GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, 24, 8)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, minimapVerts)
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glDisableVertexAttribArray(3)
            GLES30.glDisableVertexAttribArray(0)
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        }

        // Circular minimap content
        val mmPixels = (min(width, height) * 0.28f).toInt()
        val mmLeft = (0.035f * width).toInt()
        val mmBottom = height - mmPixels - (0.045f * height).toInt()
        if (!hudState.fullMap && minimapVerts > 0) {
            GLES30.glViewport(mmLeft, mmBottom, mmPixels, mmPixels)
            GLES30.glDisable(GLES30.GL_DEPTH_TEST)
            GLES30.glUseProgram(hudProg)
            GLES30.glUniform4f(uHudClip, 0f, 0f, 0.96f, 0.96f)
            val ident = M4.identity()
            GLES30.glUniformMatrix4fv(uHudMvp, 1, false, ident.m, 0)

            bgDiscBuf.clear()
            val dfb = bgDiscBuf.asFloatBuffer()
            val bgRad = 0.96f
            for (i in 0 until 36) {
                val a0 = 6.2831853f * i / 36f
                val a1 = 6.2831853f * (i + 1) / 36f
                dfb.put(0f).put(0f).put(0.11f).put(0.14f).put(0.16f).put(0.88f)
                dfb.put(cos(a0) * bgRad).put(sin(a0) * bgRad).put(0.11f).put(0.14f).put(0.16f).put(0.88f)
                dfb.put(cos(a1) * bgRad).put(sin(a1) * bgRad).put(0.11f).put(0.14f).put(0.16f).put(0.88f)
            }
            bgDiscBuf.position(0)

            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 36 * 3 * 6 * 4, bgDiscBuf, GLES30.GL_DYNAMIC_DRAW)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 24, 0)
            GLES30.glEnableVertexAttribArray(3)
            GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, 24, 8)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 36 * 3)

            val r = hudState.minimapRange
            val mm = M4.ortho(game.px - r, game.px + r, game.pz + r, game.pz - r, -100f, 100f)
            GLES30.glUniformMatrix4fv(uHudMvp, 1, false, mm.m, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, minimapVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 24, 0)
            GLES30.glEnableVertexAttribArray(3)
            GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, 24, 8)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, minimapVerts)
            GLES30.glDisable(GLES30.GL_BLEND)
            GLES30.glDisableVertexAttribArray(3)
            GLES30.glDisableVertexAttribArray(0)
            GLES30.glUniform4f(uHudClip, 0f, 0f, 0f, 0f)
            GLES30.glEnable(GLES30.GL_DEPTH_TEST)
            GLES30.glViewport(0, 0, width, height)
        }

        // HUD overlay
        HudAndMapBuilder.buildHud(game, hudState, ax, width, height, hudVerts, tmpXZ)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(hudProg)
        GLES30.glUniform4f(uHudClip, 0f, 0f, 0f, 0f)
        val identity = M4.identity()
        GLES30.glUniformMatrix4fv(uHudMvp, 1, false, identity.m, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, hudVbo)
        if (hudVerts.size > 0) {
            upload.uploadExistingVbo(hudVbo, hudVerts.data, hudVerts.size, GLES30.GL_DYNAMIC_DRAW)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 24, 0)
            GLES30.glEnableVertexAttribArray(3)
            GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, 24, 8)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, hudVerts.vertCount6)
            GLES30.glDisableVertexAttribArray(3)
            GLES30.glDisableVertexAttribArray(0)
        }
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun drawActiveRoute3D() {
        val rev = game.routeRevision
        val route = game.activeRoute
        if (builtRouteRev != rev) {
            builtRouteRev = rev
            if (route == null || route.waypointsX.size < 2) {
                routeVerts = 0
            } else {
                val vec = FloatVec(max(512, route.waypointsX.size * 48))
                val xs = route.waypointsX
                val zs = route.waypointsZ
                val halfW = if (route.mode == TravelMode.WALKING) 0.72f else 1.15f
                val edgeW = halfW + 0.22f
                var chevronAcc = 0f

                for (i in 0 until xs.size - 1) {
                    val ax = xs[i]; val az = zs[i]
                    val bx = xs[i + 1]; val bz = zs[i + 1]
                    var dx = bx - ax; var dz = bz - az
                    val segLen = hypot(dx, dz)
                    if (segLen < 0.25f) continue
                    dx /= segLen; dz /= segLen
                    val nx = -dz; val nz = dx
                    val yA = game.map.roadSurfaceY(ax, az) + 0.14f
                    val yB = game.map.roadSurfaceY(bx, bz) + 0.14f

                    // Outer bright cyan halo strip
                    vec.tri8(
                        ax + nx * edgeW, yA - 0.01f, az + nz * edgeW, -1f, -0.82f,
                        ax - nx * edgeW, yA - 0.01f, az - nz * edgeW, -1f, -0.82f,
                        bx - nx * edgeW, yB - 0.01f, bz - nz * edgeW, -1f, -0.82f,
                        0.42f, 0.84f, 1.00f
                    )
                    vec.tri8(
                        ax + nx * edgeW, yA - 0.01f, az + nz * edgeW, -1f, -0.82f,
                        bx - nx * edgeW, yB - 0.01f, bz - nz * edgeW, -1f, -0.82f,
                        bx + nx * edgeW, yB - 0.01f, bz + nz * edgeW, -1f, -0.82f,
                        0.42f, 0.84f, 1.00f
                    )

                    // Inner vibrant Google Maps Blue core strip (#1A73E8)
                    vec.tri8(
                        ax + nx * halfW, yA, az + nz * halfW, -1f, -0.94f,
                        ax - nx * halfW, yA, az - nz * halfW, -1f, -0.94f,
                        bx - nx * halfW, yB, bz - nz * halfW, -1f, -0.94f,
                        0.10f, 0.45f, 0.96f
                    )
                    vec.tri8(
                        ax + nx * halfW, yA, az + nz * halfW, -1f, -0.94f,
                        bx - nx * halfW, yB, bz - nz * halfW, -1f, -0.94f,
                        bx + nx * halfW, yB, bz + nz * halfW, -1f, -0.94f,
                        0.10f, 0.45f, 0.96f
                    )

                    // White forward arrow chevrons spaced every ~14m
                    chevronAcc += segLen
                    if (chevronAcc >= 14f) {
                        chevronAcc = 0f
                        val mx = (ax + bx) * 0.5f
                        val mz = (az + bz) * 0.5f
                        val my = (yA + yB) * 0.5f + 0.02f
                        val aw = halfW * 0.72f
                        val al = halfW * 1.10f
                        vec.tri8(
                            mx + dx * al, my, mz + dz * al, -1f, -0.95f,
                            mx - dx * al * 0.35f + nx * aw, my, mz - dz * al * 0.35f + nz * aw, -1f, -0.95f,
                            mx - dx * al * 0.35f - nx * aw, my, mz - dz * al * 0.35f - nz * aw, -1f, -0.95f,
                            0.98f, 0.99f, 1.00f
                        )
                    }
                }

                // Destination beacon ring + glowing vertical sky pillar
                val destX = xs.last()
                val destZ = zs.last()
                val destY = game.map.roadSurfaceY(destX, destZ) + 0.14f
                val ringR = 2.6f
                val colR = 0.75f
                val segs = 16
                for (s in 0 until segs) {
                    val a0 = 6.2831853f * s / segs
                    val a1 = 6.2831853f * (s + 1) / segs
                    val c0 = cos(a0); val s0 = sin(a0)
                    val c1 = cos(a1); val s1 = sin(a1)
                    vec.tri8(
                        destX, destY, destZ, -1f, -0.55f,
                        destX + c0 * ringR, destY, destZ + s0 * ringR, -1f, -0.55f,
                        destX + c1 * ringR, destY, destZ + s1 * ringR, -1f, -0.55f,
                        0.96f, 0.30f, 0.24f
                    )
                    vec.tri8(
                        destX + c0 * colR, destY, destZ + s0 * colR, -1f, -0.45f,
                        destX + c1 * colR, destY, destZ + s1 * colR, -1f, -0.45f,
                        destX + c1 * colR * 0.35f, destY + 26f, destZ + s1 * colR * 0.35f, -1f, -0.15f,
                        0.22f, 0.76f, 1.00f
                    )
                    vec.tri8(
                        destX + c0 * colR, destY, destZ + s0 * colR, -1f, -0.45f,
                        destX + c1 * colR * 0.35f, destY + 26f, destZ + s1 * colR * 0.35f, -1f, -0.15f,
                        destX + c0 * colR * 0.35f, destY + 26f, destZ + s0 * colR * 0.35f, -1f, -0.15f,
                        0.22f, 0.76f, 1.00f
                    )
                }

                routeVerts = vec.vertCount8
                if (routeVbo == 0) {
                    routeVbo = upload.uploadNewVbo(vec.data, vec.size, GLES30.GL_DYNAMIC_DRAW)
                } else {
                    upload.uploadExistingVbo(routeVbo, vec.data, vec.size, GLES30.GL_DYNAMIC_DRAW)
                }
                vec.clearAndRelease()
            }
        }
        if (routeVerts <= 0 || routeVbo == 0) return

        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, routeVbo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 32, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 32, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, 32, 20)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, routeVerts)
        GLES30.glDisable(GLES30.GL_BLEND)
    }

    private fun drawChunks() {
        val map = game.map
        if (map.grid.empty) return
        val cell = map.grid.cellSize
        val viewDist = effectiveViewDistance()
        map.grid.cellRange(game.camX, game.camZ, viewDist, cellRangeTmp)
        val x0 = cellRangeTmp[0]; val z0 = cellRangeTmp[1]
        val x1 = cellRangeTmp[2]; val z1 = cellRangeTmp[3]
        if (x1 < x0 || z1 < z0) return

        val fx = sin(game.camYaw); val fz = cos(game.camYaw)
        var builtThisFrame = 0

        for (cz in z0..z1) {
            for (cx in x0..x1) {
                val wx = map.grid.originX + (cx + 0.5f) * cell
                val wz = map.grid.originZ + (cz + 0.5f) * cell
                val dx = wx - game.camX; val dz = wz - game.camZ
                val dist = hypot(dx, dz)
                if (dist > viewDist) continue
                if (dist > cell * 2.0f && (dx * fx + dz * fz) < -cell * 2.2f) continue

                val key = (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)
                var c = chunks[key]
                if (c == null) {
                    if (builtThisFrame >= 1 && dist > 65f) continue
                    if (builtThisFrame >= 2) continue
                    c = WorldGeometryBuilder.buildChunk(map, cx, cz, upload, glbBuildings.isNotEmpty() || glbModWalls.isNotEmpty())
                    chunks[key] = c
                    if (glbModWalls.isNotEmpty()) {
                        chunkModBuildings[key] = buildChunkModularBuildings(map, cx, cz)
                    }
                    builtThisFrame++
                }
                c.lastSeen = frame
                if (c.vbo == 0 || c.vertices <= 0) continue

                GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, c.vbo)
                GLES30.glEnableVertexAttribArray(0)
                GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 32, 0)
                GLES30.glEnableVertexAttribArray(1)
                GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 32, 12)
                GLES30.glEnableVertexAttribArray(2)
                GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, 32, 20)
                GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, c.vertices)
            }
        }

        if (chunks.size > 420) {
            val delIds = IntArray(1)
            val iter = chunks.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next()
                if (frame - entry.value.lastSeen > 180L) {
                    if (entry.value.vbo != 0) {
                        delIds[0] = entry.value.vbo
                        GLES30.glDeleteBuffers(1, delIds, 0)
                    }
                    chunkModBuildings.remove(entry.key)
                    iter.remove()
                }
            }
        }
    }

    private fun drawGpuMesh(m: GpuMesh, model: M4, vp: M4) {
        if (m.indexCount <= 0 || m.vbo == 0 || m.ibo == 0) return
        GLES30.glUniformMatrix4fv(uPbrMvp, 1, false, vp.m, 0)
        GLES30.glUniformMatrix4fv(uPbrModel, 1, false, model.m, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, m.vbo)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.ibo)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, VERTEX_PBR_BYTES, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, VERTEX_PBR_BYTES, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, VERTEX_PBR_BYTES, 24)
        GLES30.glEnableVertexAttribArray(3)
        GLES30.glVertexAttribPointer(3, 3, GLES30.GL_FLOAT, false, VERTEX_PBR_BYTES, 32)
        GLES30.glEnableVertexAttribArray(4)
        GLES30.glVertexAttribPointer(4, 4, GLES30.GL_FLOAT, false, VERTEX_PBR_BYTES, 44)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.indexCount, GLES30.GL_UNSIGNED_INT, 0)
    }

    private fun loadGlbModels() {
        val manifest = readAssetOrNull("models/mint/manifest.json")
        if (manifest == null) {
            Log.w(TAG, "GLB: assets/models/mint/manifest.json is missing, no GLB models loaded")
            return
        }
        var uploadedCount = 0
        val plantsKitManifest = readAssetOrNull("models/plants_kit/manifest.json")
        val customManifest = readAssetOrNull("models/custom/manifest.json")
        val log = GlbLibraryBuilder.stream(String(manifest, Charsets.UTF_8), { path -> readAssetOrNull(path) }) { m ->
            try {
                // Fences/barriers and market stalls are drawn procedurally (EnvironmentMeshLibrary), never from GLB
                if (m.kind == GlbKind.FENCE || m.kind == GlbKind.STALL) return@stream
                if (plantsKitManifest != null && (m.kind == GlbKind.TREE || m.kind == GlbKind.SHRUB || m.kind == GlbKind.GRASS || m.kind == GlbKind.FLOWER)) {
                    return@stream
                }
                if (customManifest != null && (m.kind == GlbKind.PERSON || m.kind == VehicleModel.SEDAN || m.kind == VehicleModel.MOTO)) {
                    return@stream
                }
                val gpu = uploadGlbModel(m)
                when {
                    m.kind == GlbKind.PERSON -> {
                        glbPeople.add(gpu)
                        // Textures are already uploaded to GL; drop raw image byte arrays from CPU heap to prevent OOM
                        glbPeopleSrc.add(GlbBuiltModel(m.kind, m.file, m.name, m.parts, emptyList(), m.width, m.height, m.length))
                    }
                    m.kind == GlbKind.TREE -> glbTrees.add(gpu)
                    m.kind == GlbKind.PALM -> glbPalms.add(gpu)
                    m.kind == GlbKind.BENCH -> glbBenches.add(gpu)
                    m.kind == GlbKind.LAMP -> glbLamps.add(gpu)
                    m.kind == GlbKind.SHRUB -> glbShrubs.add(gpu)
                    m.kind == GlbKind.GRASS -> glbGrass.add(gpu)
                    m.kind == GlbKind.FLOWER -> glbFlowers.add(gpu)
                    m.kind == GlbKind.ROCK -> glbRocks.add(gpu)
                    m.kind == GlbKind.SIGN -> glbSigns.add(gpu)
                    m.kind == GlbKind.TRAFFIC_LIGHT -> glbTrafficLights.add(gpu)
                    m.kind == GlbKind.PARK_PROP -> glbParkProps.add(gpu)
                    m.kind == GlbKind.BOAT -> glbBoats.add(gpu)
                    GlbKind.isBuilding(m.kind) -> {
                        // Keep exact 1:1 OSM polygon footprints & roofs for all buildings
                    }
                    m.kind in 0 until VehicleModel.COUNT -> {
                        glbVehicles[m.kind].add(gpu)
                        glbVehicleTotal++
                        if (m.name.lowercase().contains("police") && glbPoliceCar == null) {
                            glbPoliceCar = gpu
                        }
                    }
                }
                uploadedCount++
                if (uploadedCount % 20 == 0) GLES30.glFlush()
            } catch (t: Throwable) {
                Log.w(TAG, "GLB upload skipped for ${m.file}: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
        if (plantsKitManifest != null) {
            glbTrees.clear()
            glbShrubs.clear()
            glbGrass.clear()
            glbFlowers.clear()
            val pkLog = GlbLibraryBuilder.stream(String(plantsKitManifest, Charsets.UTF_8), { path -> readAssetOrNull(path) }) { m ->
                try {
                    val gpu = uploadGlbModel(m)
                    when (m.kind) {
                        GlbKind.TREE -> glbTrees.add(gpu)
                        GlbKind.SHRUB -> glbShrubs.add(gpu)
                        GlbKind.GRASS -> glbGrass.add(gpu)
                        GlbKind.FLOWER -> glbFlowers.add(gpu)
                    }
                    uploadedCount++
                    if (uploadedCount % 15 == 0) GLES30.glFlush()
                } catch (t: Throwable) {
                    Log.w(TAG, "PlantsKit GLB upload skipped for ${m.file}: ${t.message}")
                }
            }
            for (line in pkLog) Log.i(TAG, "PlantsKit GLB: $line")
        }
        if (customManifest != null) {
            glbPeople.clear()
            glbPeopleSrc.clear()
            glbVehicles[VehicleModel.SEDAN].clear()
            glbVehicles[VehicleModel.MOTO].clear()
            glbBuildings.clear()
            glbHouseIds.clear()
            glbShopIds.clear()
            glbTowerIds.clear()
            val ckLog = GlbLibraryBuilder.stream(String(customManifest, Charsets.UTF_8), { path -> readAssetOrNull(path) }) { m ->
                try {
                    val gpu = uploadGlbModel(m)
                    when {
                        m.kind == GlbKind.PERSON -> {
                            glbPeople.add(gpu)
                            glbPeopleSrc.add(GlbBuiltModel(m.kind, m.file, m.name, m.parts, emptyList(), m.width, m.height, m.length))
                        }
                        m.kind == GlbKind.POLICE_PERSON -> {
                            glbPolicePeople.add(gpu)
                            glbPolicePeopleSrc.add(GlbBuiltModel(m.kind, m.file, m.name, m.parts, emptyList(), m.width, m.height, m.length))
                        }
                        m.kind == GlbKind.POLICE_SUV -> {
                            glbPoliceCar = gpu
                        }
                        GlbKind.isBuilding(m.kind) -> {
                            val bIdx = glbBuildings.size
                            glbBuildings.add(gpu)
                            when (m.kind) {
                                GlbKind.TOWER -> glbTowerIds.add(bIdx)
                                GlbKind.SHOP -> glbShopIds.add(bIdx)
                                GlbKind.HOUSE -> glbHouseIds.add(bIdx)
                                else -> {
                                    glbHouseIds.add(bIdx)
                                    glbShopIds.add(bIdx)
                                    glbTowerIds.add(bIdx)
                                }
                            }
                        }
                        m.kind in 0 until VehicleModel.COUNT -> {
                            glbVehicles[m.kind].add(gpu)
                            glbVehicleTotal++
                        }
                    }
                    uploadedCount++
                } catch (t: Throwable) {
                    Log.w(TAG, "Custom GLB upload skipped for ${m.file}: ${t.message}")
                }
            }
            for (line in ckLog) Log.i(TAG, "Custom GLB: $line")
        }
        val roadKitManifest = readAssetOrNull("models/road_kit/manifest.json")
        if (roadKitManifest != null) {
            val rkLog = GlbLibraryBuilder.stream(String(roadKitManifest, Charsets.UTF_8), { path -> readAssetOrNull(path) }) { m ->
                try {
                    if (m.kind == GlbKind.FENCE || m.kind == GlbKind.STALL) return@stream
                    val gpu = uploadGlbModel(m)
                    when (m.kind) {
                        GlbKind.LAMP -> glbLamps.add(gpu)
                        GlbKind.SIGN -> glbSigns.add(gpu)
                        GlbKind.TRAFFIC_LIGHT -> glbTrafficLights.add(gpu)
                        GlbKind.PARK_PROP -> glbParkProps.add(gpu)
                    }
                    uploadedCount++
                } catch (t: Throwable) {
                    Log.w(TAG, "RoadKit GLB upload skipped for ${m.file}: ${t.message}")
                }
            }
            for (line in rkLog) Log.i(TAG, "RoadKit GLB: $line")
        }
        val modKitManifest = readAssetOrNull("models/modular_kit/manifest.json")
        if (modKitManifest != null) {
            val mkLog = GlbLibraryBuilder.stream(String(modKitManifest, Charsets.UTF_8), { path -> readAssetOrNull(path) }) { m ->
                try {
                    val gpu = uploadGlbModel(m)
                    when (m.kind) {
                        GlbKind.MOD_WALL -> glbModWalls.add(gpu)
                        GlbKind.MOD_WINDOW -> glbModWindows.add(gpu)
                        GlbKind.MOD_ROOF -> glbModRoofs.add(gpu)
                        GlbKind.MOD_DOOR -> glbModDoors.add(gpu)
                        GlbKind.MOD_DETAIL -> glbModDetails.add(gpu)
                    }
                    uploadedCount++
                } catch (t: Throwable) {
                    Log.w(TAG, "ModularKit GLB upload skipped for ${m.file}: ${t.message}")
                }
            }
            for (line in mkLog) Log.i(TAG, "ModularKit GLB: $line")
        }
        for (k in 0 until VehicleModel.COUNT) {
            if (glbVehicles[k].size > 1) {
                glbVehicles[k].sortByDescending { g ->
                    val n = g.name.lowercase()
                    var score = if (n.startsWith("mint ")) 500 else 0
                    for (kw in listOf("sport", "super", "gt", "modern", "suv", "hatchback", "pickup", "taxi", "police", "moto", "bmw", "audi", "toyota", "honda", "porsche", "ferrari", "lamborghini", "nissan", "tesla", "civic", "camry", "corolla", "kawasaki", "yamaha", "ducati", "lexus", "mazda", "hyundai", "kia", "mercedes", "benz")) {
                        if (n.contains(kw)) score += 10
                    }
                    for (pen in listOf("black", "old", "retro", "classic", "vintage", "cruiser", "195", "194", "193")) {
                        if (n.contains(pen)) score -= 20
                    }
                    score
                }
            }
        }
        for (line in log) Log.i(TAG, "GLB: $line")
        Log.i(
            TAG,
            "GLB loaded: people=${glbPeople.size} trees=${glbTrees.size} palms=${glbPalms.size} buildings=${glbBuildings.size} vehicles=$glbVehicleTotal"
        )
    }

    private fun uploadGlbModel(src: GlbBuiltModel): GlbGpuModel {
        val out = GlbGpuModel(src.kind, src.file, src.name, src.width, src.length, src.height)
        val maxDim = GlbConfig.maxTextureDimFor(src.kind)
        val texCache = HashMap<Long, Int>()
        fun uploadImg(idx: Int, srgb: Boolean): Int {
            if (idx < 0) return 0
            val key = (idx.toLong() shl 1) or (if (srgb) 1L else 0L)
            texCache[key]?.let { return it }
            val bytes = src.images.getOrNull(idx)
            val t = if (bytes != null) {
                try {
                    TextureLoader.loadTextureFromBytes(bytes, srgb, maxDim)
                } catch (_: Throwable) {
                    0
                }
            } else 0
            texCache[key] = t
            return t
        }
        for (p in src.parts) {
            val gp = GlbGpuPart()
            gp.cutout = p.cutout
            gp.tex = uploadImg(p.imageIndex, true)
            gp.normalTex = uploadImg(p.normalImageIndex, false)
            gp.mrTex = uploadImg(p.mrImageIndex, false)
            gp.albedoMode = if (gp.tex != 0) (if (p.cutout) 5f else 4f) else 0f
            uploadGpuMesh(p.mesh, gp.mesh)
            out.parts.add(gp)
        }
        return out
    }

    private fun pickGlb(list: List<GlbGpuModel>, variant: Int): GlbGpuModel? {
        if (list.isEmpty()) return null
        return list[((variant % list.size) + list.size) % list.size]
    }

    private fun pickGlbVehicle(vehModel: Int, variant: Int): GlbGpuModel? {
        if (isWatercraft(vehModel) || vehModel == VehicleModel.TUKTUK) return null
        if (vehModel == VehicleModel.MOTO) return pickGlb(glbVehicles[VehicleModel.MOTO], variant)
        if (vehModel in 0 until VehicleModel.COUNT) {
            val direct = pickGlb(glbVehicles[vehModel], variant)
            if (direct != null) return direct
        }
        // The catalog had no model of this class: stand in with the closest available class.
        val order = intArrayOf(
            VehicleModel.SEDAN, VehicleModel.SUV, VehicleModel.PICKUP, VehicleModel.TRUCK,
            VehicleModel.BUS, VehicleModel.TUKTUK, VehicleModel.MOTO
        )
        for (k in order) {
            val alt = pickGlb(glbVehicles[k], variant)
            if (alt != null) return alt
        }
        return null
    }

    /** Scale that makes a stand-in model match the simulated size of the class it replaces. */
    private fun glbFit(g: GlbGpuModel, vehModel: Int): Float =
        if (g.kind == vehModel || g.length < 0.01f) 1f else vehicleDims(vehModel).length / g.length

    private fun glbPersonMatrix(
        x: Float, y: Float, z: Float, heading: Float, phase: Float,
        moving: Boolean, running: Boolean, variant: Int
    ): M4 {
        var bob = 0f
        var roll = 0f
        if (moving) {
            val amp = if (running) 1.6f else 1f
            bob = abs(sin(phase)) * 0.035f * amp
            roll = sin(phase) * 0.045f * amp
        }
        val s = 0.95f + (((variant % 5) + 5) % 5) * 0.025f
        return M4.translate(x, y + bob, z) * (M4.rotY(heading) * (M4.rotZ(roll) * M4.scale(s, s, s)))
    }

    private fun bindGlbPbrMaps(normTex: Int, mrTex: Int) {
        if (normTex != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, normTex)
            GLES30.glUniform1i(uPbrGlbNormTex, 4)
        }
        if (mrTex != 0) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE5)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mrTex)
            GLES30.glUniform1i(uPbrGlbMrTex, 5)
        }
        GLES30.glUniform2f(uPbrGlbMaps, if (normTex != 0) 1f else 0f, if (mrTex != 0) 1f else 0f)
    }

    private fun drawGlbModel(g: GlbGpuModel, model: M4, vp: M4) {
        for (part in g.parts) {
            if (part.mesh.indexCount <= 0) continue
            if (part.albedoMode > 0.5f && part.tex != 0) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, part.tex)
                GLES30.glUniform1i(uPbrAlbedoTex, 3)
            }
            bindGlbPbrMaps(part.normalTex, part.mrTex)
            GLES30.glUniform1f(uPbrAlbedoMode, part.albedoMode)
            drawGpuMesh(part.mesh, model, vp)
        }
        GLES30.glUniform2f(uPbrGlbMaps, 0f, 0f)
        GLES30.glUniform1f(uPbrAlbedoMode, 0f)
    }

    private fun drawAnimatedGlbPerson(
        src: GlbBuiltModel,
        gpu: GlbGpuModel,
        rootMat: M4,
        state: CharAnimState,
        phase: Float,
        vp: M4,
        speed: Float = 2.0f
    ) {
        if (glbAnimVbo == 0 || glbAnimIbo == 0) {
            drawGlbModel(gpu, rootMat, vp)
            return
        }
        val ident = M4.identity()
        val count = min(src.parts.size, gpu.parts.size)
        for (pi in 0 until count) {
            val sPart = src.parts[pi]
            val gPart = gpu.parts[pi]
            if (sPart.mesh.empty()) continue
            glbAnimMesh.clear()
            emitAnimatedGlbPart(sPart.mesh, glbAnimMesh, rootMat, state, phase, speed)
            if (glbAnimMesh.empty()) continue
            upload.uploadExistingVbo(glbAnimVbo, glbAnimMesh.verts, glbAnimMesh.vertCount * 15, GLES30.GL_DYNAMIC_DRAW)
            upload.uploadExistingIbo(glbAnimIbo, glbAnimMesh.indices, glbAnimMesh.idxCount, GLES30.GL_DYNAMIC_DRAW)
            if (gPart.albedoMode > 0.5f && gPart.tex != 0) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, gPart.tex)
                GLES30.glUniform1i(uPbrAlbedoTex, 3)
            }
            bindGlbPbrMaps(gPart.normalTex, gPart.mrTex)
            GLES30.glUniform1f(uPbrAlbedoMode, gPart.albedoMode)
            GLES30.glUniformMatrix4fv(uPbrMvp, 1, false, vp.m, 0)
            GLES30.glUniformMatrix4fv(uPbrModel, 1, false, ident.m, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, glbAnimVbo)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, glbAnimIbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, VERTEX_PBR_BYTES, 0)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, VERTEX_PBR_BYTES, 12)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, VERTEX_PBR_BYTES, 24)
            GLES30.glEnableVertexAttribArray(3)
            GLES30.glVertexAttribPointer(3, 3, GLES30.GL_FLOAT, false, VERTEX_PBR_BYTES, 32)
            GLES30.glEnableVertexAttribArray(4)
            GLES30.glVertexAttribPointer(4, 4, GLES30.GL_FLOAT, false, VERTEX_PBR_BYTES, 44)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, glbAnimMesh.idxCount, GLES30.GL_UNSIGNED_INT, 0)
        }
        GLES30.glUniform2f(uPbrGlbMaps, 0f, 0f)
        GLES30.glUniform1f(uPbrAlbedoMode, 0f)
    }

    private fun drawGlbPeople(vp: M4) {
        if (glbPeople.isEmpty()) return
        if (game.onFoot) {
            val idx = ((game.playerVariant % glbPeople.size) + glbPeople.size) % glbPeople.size
            val gpu = glbPeople[idx]
            val src = glbPeopleSrc.getOrNull(idx)
            val pState = when {
                game.swimming -> CharAnimState.SWIM
                game.py > game.map.roadSurfaceY(game.px, game.pz) + 0.12f -> CharAnimState.JUMP
                abs(game.speed) > 4.2f -> CharAnimState.RUN
                abs(game.speed) > 0.25f -> CharAnimState.WALK
                else -> CharAnimState.IDLE
            }
            val rootMat = M4.translate(game.px, game.py, game.pz) * M4.rotY(game.heading)
            if (src != null) {
                drawAnimatedGlbPerson(src, gpu, rootMat, pState, game.walkPhase, vp, game.speed)
            } else {
                drawGlbModel(gpu, rootMat, vp)
            }
            if (game.activeWeapon > 0 && !game.swimming) {
                val gunLen = when (game.activeWeapon) { 1 -> 0.34f; 3 -> 0.72f; else -> 0.64f }
                val gunMat = rootMat * M4.translate(0.24f, 1.18f, 0.34f)
                GLES30.glUniform1f(uPbrAlbedoMode, 0f)
                GLES30.glUniform1f(uPbrUsePaint, 2f)
                GLES30.glUniform3f(uPbrPaint, 0.10f, 0.11f, 0.13f)
                drawGpuMesh(unitBoxGpu, gunMat * M4.scale(0.07f, 0.11f, gunLen), vp)
                drawGpuMesh(unitBoxGpu, gunMat * M4.translate(0f, -0.09f, -0.06f) * M4.scale(0.06f, 0.16f, 0.08f), vp)
                if (game.muzzleFlashTimer > 0f) {
                    GLES30.glUniform3f(uPbrPaint, 1.0f, 0.72f, 0.18f)
                    drawGpuMesh(unitBoxGpu, gunMat * M4.translate(0f, 0.02f, gunLen * 0.5f + 0.10f) * M4.scale(0.18f, 0.18f, 0.22f), vp)
                }
                GLES30.glUniform1f(uPbrUsePaint, 0f)
            }
        } else if (isWatercraft(game.model) || ((game.model == VehicleModel.TUKTUK || game.model == VehicleModel.MOTO) && (glbVehicles[game.model].isNotEmpty() || glbVehicleTotal == 0))) {
            val idx = ((game.playerVariant % glbPeople.size) + glbPeople.size) % glbPeople.size
            val gpu = glbPeople[idx]
            val src = glbPeopleSrc.getOrNull(idx)
            val s = sin(game.heading); val c = cos(game.heading)
            val fwdOff = when (game.model) {
                VehicleModel.TUKTUK -> 0.35f
                VehicleModel.MOTO -> -0.22f
                VehicleModel.BOAT -> 0.15f
                else -> -0.35f
            }
            val sideOff = if (game.model == VehicleModel.BOAT) -0.45f else 0f
            val baseY = if (isWatercraft(game.model)) {
                0.02f + sin(game.elapsed * 2.3f) * 0.05f + (if (game.model == VehicleModel.BOAT) 0.52f else 0.30f)
            } else {
                game.map.roadSurfaceY(game.px, game.pz) + (if (game.model == VehicleModel.MOTO) 0.48f else 0.54f)
            }
            val dx = game.px + s * fwdOff - c * sideOff
            val dz = game.pz + c * fwdOff + s * sideOff
            val riderRoll = if (game.model == VehicleModel.MOTO) {
                -hudState.steer * clampf(abs(game.speed) / 10f, 0f, 1f) * 0.26f
            } else 0f
            val riderPitch = if (game.model == VehicleModel.MOTO) 0.18f else 0f
            val rootMat = M4.translate(dx, baseY, dz) * (M4.rotY(game.heading) * (M4.rotZ(riderRoll) * M4.rotX(riderPitch)))
            if (src != null) {
                drawAnimatedGlbPerson(src, gpu, rootMat, CharAnimState.DRIVE, game.elapsed, vp)
            }
        }
        var trafficRiders = 0
        for (ti in game.traffic.indices) {
            if (trafficRiders >= 16) break
            val c = game.traffic[ti]
            if (c.model != VehicleModel.MOTO && c.model != VehicleModel.TUKTUK) continue
            val tdx = c.x - game.camX; val tdz = c.z - game.camZ
            val td2 = tdx * tdx + tdz * tdz
            if (td2 > 260f * 260f) continue
            val idx = (((c.variant + 3) % glbPeople.size) + glbPeople.size) % glbPeople.size
            val gpu = glbPeople[idx]
            val src = glbPeopleSrc.getOrNull(idx)
            val s = sin(c.heading); val cs = cos(c.heading)
            val fwdOff = if (c.model == VehicleModel.TUKTUK) 0.28f else -0.14f
            val baseY = game.map.roadSurfaceY(c.x, c.z) + if (c.model == VehicleModel.TUKTUK) 0.50f else 0.56f
            val rx = c.x + s * fwdOff
            val rz = c.z + cs * fwdOff
            val rootMat = M4.translate(rx, baseY, rz) * M4.rotY(c.heading)
            trafficRiders++
            if (src != null && td2 < 75f * 75f) {
                drawAnimatedGlbPerson(src, gpu, rootMat, CharAnimState.DRIVE, game.elapsed + ti * 0.4f, vp)
            }
        }
        var rendered = 0
        var animPeds = 0
        for (i in game.peds.indices) {
            if (rendered >= 32) break
            val p = game.peds[i]
            val dx = p.x - game.camX; val dz = p.z - game.camZ
            val d2 = dx * dx + dz * dz
            if (d2 > 260f * 260f) continue
            val usePoliceGlb = p.isPolice && glbPolicePeople.isNotEmpty()
            val pList = if (usePoliceGlb) glbPolicePeople else glbPeople
            val pSrcList = if (usePoliceGlb) glbPolicePeopleSrc else glbPeopleSrc
            val idx = ((p.variant % pList.size) + pList.size) % pList.size
            val gpu = pList[idx]
            val src = pSrcList.getOrNull(idx)
            rendered++
            val gy = game.map.roadSurfaceY(p.x, p.z)
            if (src != null && d2 < 32f * 32f && animPeds < 10) {
                animPeds++
                val st = if (p.running || p.speed > 2.4f) CharAnimState.RUN else CharAnimState.WALK
                val rootMat = if (p.downed) {
                    M4.translate(p.x, gy + 0.18f, p.z) * (M4.rotY(p.heading) * M4.rotX(1.52f))
                } else {
                    M4.translate(p.x, gy, p.z) * M4.rotY(p.heading)
                }
                drawAnimatedGlbPerson(src, gpu, rootMat, st, p.phase, vp)
                if (p.isPolice && !p.downed && glbPolicePeople.isEmpty()) {
                    GLES30.glUniform1f(uPbrAlbedoMode, 0f)
                    GLES30.glUniform1f(uPbrUsePaint, 2f)
                    // Tactical dark-navy police vest, cap, badge & pistol
                    GLES30.glUniform3f(uPbrPaint, 0.07f, 0.10f, 0.18f)
                    drawGpuMesh(unitBoxGpu, rootMat * M4.translate(0f, 1.15f, 0f) * M4.scale(0.38f, 0.44f, 0.27f), vp)
                    drawGpuMesh(unitBoxGpu, rootMat * M4.translate(0f, 1.72f, 0.02f) * M4.scale(0.24f, 0.10f, 0.26f), vp)
                    GLES30.glUniform3f(uPbrPaint, 0.92f, 0.82f, 0.28f)
                    drawGpuMesh(unitBoxGpu, rootMat * M4.translate(0.10f, 1.24f, 0.14f) * M4.scale(0.08f, 0.08f, 0.03f), vp)
                    GLES30.glUniform3f(uPbrPaint, 0.12f, 0.12f, 0.14f)
                    drawGpuMesh(unitBoxGpu, rootMat * M4.translate(0.22f, 1.16f, 0.30f) * M4.scale(0.06f, 0.10f, 0.30f), vp)
                    GLES30.glUniform1f(uPbrUsePaint, 0f)
                }
            } else {
                val mm = glbPersonMatrix(
                    p.x, gy, p.z, p.heading, p.phase, true, p.running || p.speed > 2.4f, p.variant
                )
                drawGlbModel(gpu, mm, vp)
            }
        }
    }

    private fun ensureEnvironmentBuilt() {
        if (envPopulated) return
        landmarkLib.buildAll(game)
        for (lm in landmarkLib.instances) {
            val arr = Array(MeshLODLevel.LOD_COUNT) { GpuMesh() }
            for (l in 0 until MeshLODLevel.LOD_COUNT) {
                uploadGpuMesh(lm.lodGroup.lods[l], arr[l])
            }
            landmarkGpu.add(arr)
        }
        run {
            val fb = MeshData()
            val cols = 10
            val flagW = 2.85f
            val yBot = 8.85f
            val yTop = 10.65f
            val xStart = 0.07f
            for (c in 0..cols) {
                val u = c.toFloat() / cols
                val x = xStart + u * flagW
                val wave = sin(u * PI.toFloat() * 2.2f) * 0.14f * u
                val dWave = cos(u * PI.toFloat() * 2.2f) * 0.14f * PI.toFloat() * 2.2f * u / flagW
                val nLen = sqrt(dWave * dWave + 1f)
                val nx = -dWave / nLen
                val nz = 1f / nLen
                fb.addVertex(x, yBot, wave, nx, 0f, nz, u, 1f, 1f, 1f, 1f, 0.72f, 0.0f, 1.0f, 0.0f)
                fb.addVertex(x, yTop, wave, nx, 0f, nz, u, 0f, 1f, 1f, 1f, 0.72f, 0.0f, 1.0f, 0.0f)
            }
            for (c in 0 until cols) {
                val i0 = c * 2
                val i1 = i0 + 1
                val i2 = i0 + 2
                val i3 = i0 + 3
                // Front & back faces so the flag is crisp from both sides
                fb.addTriIndices(i0, i2, i3)
                fb.addTriIndices(i0, i3, i1)
                fb.addTriIndices(i0, i3, i2)
                fb.addTriIndices(i0, i1, i3)
            }
            fb.computeBounds()
            uploadGpuMesh(fb, cambodianFlagClothGpu)
        }
        run {
            val sf = MeshData()
            val cols = 6
            val flagW = 0.84f
            val yBot = 3.52f
            val yTop = 4.06f
            val xStart = 0.06f
            for (c in 0..cols) {
                val u = c.toFloat() / cols
                val x = xStart + u * flagW
                val wave = sin(u * PI.toFloat() * 1.8f) * 0.045f * u
                sf.addVertex(x, yBot, wave, 0f, 0f, 1f, u, 1f, 1f, 1f, 1f, 0.72f, 0.0f, 1.0f, 0.0f)
                sf.addVertex(x, yTop, wave, 0f, 0f, 1f, u, 0f, 1f, 1f, 1f, 0.72f, 0.0f, 1.0f, 0.0f)
            }
            for (c in 0 until cols) {
                val i0 = c * 2; val i1 = i0 + 1; val i2 = i0 + 2; val i3 = i0 + 3
                sf.addTriIndices(i0, i2, i3)
                sf.addTriIndices(i0, i3, i1)
                sf.addTriIndices(i0, i3, i2)
                sf.addTriIndices(i0, i1, i3)
            }
            sf.computeBounds()
            uploadGpuMesh(sf, smallPoleFlagGpu)
        }
        val powerLines = MeshData()
        val bridges = MeshData()
        envLib.populateFromMap(game.map, propInstances, powerLines, bridges)
        applyBakedOsmProps(readAssetOrNull("osm_props.json"))
        if (sentVegGrid != null) {
            val beforeProps = propInstances.size
            envLib.populateSentinelVegetation(
                game.map, propInstances, sentMinX, sentMaxX, sentMinZ, sentMaxZ,
                ::sampleSentinelVeg, ::sampleSentinelBuilt
            )
            Log.i(TAG, "Sentinel-2 auto-placed ${propInstances.size - beforeProps} real vegetation trees/shrubs")
        }
        envLib.buildPowerLinesFromProps(propInstances, powerLines, game.map)
        uploadGpuMesh(powerLines, powerLinesGpu)
        uploadGpuMesh(bridges, bridgesGpu)
        val ubData = MeshData()
        val ubMb = MeshBuilder(ubData)
        ubMb.setMaterial(Materials.concrete(V3(1f, 1f, 1f)))
        ubMb.addBox(V3(), V3(1f, 1f, 1f))
        uploadGpuMesh(ubData, unitBoxGpu)
        rebuildGlbBuildingPlacements()
        game.staticObstacles.clear()
        for (lm in landmarkLib.instances) {
            val nm = lm.lodGroup.name
            if (nm == "WatPhnom" || nm == "CambodianFlag" || nm == "ForestMountain" ||
                nm == "PhnomPenhAirport" || nm == "WatPhnomClock" || nm == "RiversidePier" ||
                nm == "HunSenParkPromenade"
            ) continue
            val r = min(lm.clearHalfX, lm.clearHalfZ) * 0.55f
            if (r > 1.0f) {
                if (nm == "IndependenceMonument") {
                    game.staticObstacles.add(com.phnompenh.drive.engine.StaticObstacle(lm.worldPos.x, lm.worldPos.z, 6.2f, 18f, false))
                } else {
                    game.staticObstacles.add(com.phnompenh.drive.engine.StaticObstacle(lm.worldPos.x, lm.worldPos.z, min(r, 18f), 14f, false))
                }
            }
        }
        for (p in propInstances) {
            when (p.kind) {
                PropKind.TREE, PropKind.PALM_TREE -> {
                    game.staticObstacles.add(com.phnompenh.drive.engine.StaticObstacle(p.pos.x, p.pos.z, 0.45f * p.scale, 8f, false))
                }
                PropKind.STREET_LAMP -> {
                    game.staticObstacles.add(com.phnompenh.drive.engine.StaticObstacle(p.pos.x, p.pos.z, 0.28f, 6f, false))
                }
                PropKind.BENCH -> {
                    game.staticObstacles.add(com.phnompenh.drive.engine.StaticObstacle(p.pos.x, p.pos.z, 0.78f, p.pos.y + 0.62f, true))
                }
                PropKind.KHMER_STALL -> {
                    game.staticObstacles.add(com.phnompenh.drive.engine.StaticObstacle(p.pos.x, p.pos.z, 1.05f, p.pos.y + 2.4f, false))
                }
            }
        }
        game.rebuildObstacleGrid()
        envPopulated = true
    }

    private fun renderShadowPass(lightVP: M4) {
        if (graphicsSettings.shadowQuality == 0 || shadowFbo == 0 || !envPopulated) return
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glViewport(0, 0, shadowMapSize, shadowMapSize)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(1.5f, 2.5f)
        GLES30.glUseProgram(shadowProg)
        GLES30.glEnableVertexAttribArray(0)

        fun drawDepth(m: GpuMesh, model: M4) {
            if (m.indexCount <= 0 || m.vbo == 0 || m.ibo == 0) return
            val mvp = lightVP * model
            GLES30.glUniformMatrix4fv(uShadMvp, 1, false, mvp.m, 0)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, m.vbo)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, m.ibo)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, VERTEX_PBR_BYTES, 0)
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.indexCount, GLES30.GL_UNSIGNED_INT, 0)
        }

        // Cast shadows from already-streamed nearby city building chunks
        val map = game.map
        if (!map.grid.empty) {
            GLES30.glUniformMatrix4fv(uShadMvp, 1, false, lightVP.m, 0)
            map.grid.cellRange(game.px, game.pz, 56f, cellRangeTmp)
            val x0 = cellRangeTmp[0]; val z0 = cellRangeTmp[1]
            val x1 = cellRangeTmp[2]; val z1 = cellRangeTmp[3]
            if (x1 >= x0 && z1 >= z0) {
                for (cz in z0..z1) {
                    for (cx in x0..x1) {
                        val key = (cx.toLong() shl 32) or (cz.toLong() and 0xFFFFFFFFL)
                        val c = chunks[key] ?: continue
                        c.lastSeen = frame
                        if (c.vbo == 0 || c.vertices <= 0) continue
                        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, c.vbo)
                        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 32, 0)
                        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, c.vertices)
                    }
                }
            }
        }

        val lmList = landmarkLib.instances
        for (i in lmList.indices) {
            val lm = lmList[i]
            val dx = lm.worldPos.x - game.px; val dz = lm.worldPos.z - game.pz
            if (dx * dx + dz * dz > 115f * 115f) continue
            drawDepth(landmarkGpu[i][MeshLODLevel.LOD1], M4.translate(lm.worldPos) * M4.rotY(lm.yaw))
        }
        if (glbBuildings.isNotEmpty() && glbBuildingPlacements.isNotEmpty()) {
            var shadBld = 0
            for (i in glbBuildingPlacements.indices) {
                if (shadBld >= 48) break
                val bp = glbBuildingPlacements[i]
                val dx = bp.x - game.px; val dz = bp.z - game.pz
                if (dx * dx + dz * dz > 65f * 65f) continue
                val bm = M4.translate(bp.x, game.map.terrainY(bp.x, bp.z), bp.z) * (M4.rotY(bp.yaw) * M4.scale(bp.sx, bp.sy, bp.sz))
                for (part in glbBuildings[bp.modelIdx].parts) {
                    if (!part.cutout) drawDepth(part.mesh, bm)
                }
                shadBld++
            }
        }
        for (i in propInstances.indices) {
            val p = propInstances[i]
            if (p.kind == PropKind.GRASS_TUFT || p.kind == PropKind.SHRUB) continue
            val dx = p.pos.x - game.px; val dz = p.pos.z - game.pz
            if (dx * dx + dz * dz > 38f * 38f) continue
            if (p.kind == PropKind.TREE || p.kind == PropKind.PALM_TREE) {
                val tg = if (p.kind == PropKind.TREE) pickGlb(glbTrees, i) else pickGlb(glbPalms, i)
                if (tg != null) {
                    val tm = M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale))
                    for (part in tg.parts) if (!part.cutout) drawDepth(part.mesh, tm)
                }
                continue
            }
            val shadGlb = when (p.kind) {
                PropKind.KHMER_STALL -> if (glbStalls.isNotEmpty()) pickGlb(glbStalls, i) else null
                PropKind.FENCE, PropKind.BARRIER -> if (glbFences.isNotEmpty()) pickGlb(glbFences, i) else null
                else -> null
            }
            if (shadGlb != null) {
                val gm = M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale))
                for (part in shadGlb.parts) if (!part.cutout) drawDepth(part.mesh, gm)
            } else {
                drawDepth(propGpu[p.kind][MeshLODLevel.LOD1], M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale)))
            }
        }

        fun drawVehDepth(arch: Int, packVariant: Int, x: Float, z: Float, heading: Float, steerAng: Float, spinAng: Float, vehModel: Int) {
            val dx = x - game.px; val dz = z - game.pz
            if (dx * dx + dz * dz > 36f * 36f) return
            if (!isWatercraft(vehModel)) {
                val vg = pickGlbVehicle(vehModel, packVariant)
                if (vg != null) {
                    val fit = glbFit(vg, vehModel)
                    val gm = M4.translate(x, game.map.roadSurfaceY(x, z), z) * (M4.rotY(heading) * M4.scale(fit, fit, fit))
                    for (part in vg.parts) if (!part.cutout) drawDepth(part.mesh, gm)
                    return
                }
            }
            val vy = if (isWatercraft(vehModel)) 0.02f else game.map.roadSurfaceY(x, z)
            val m = M4.translate(x, vy, z) * M4.rotY(heading)
            val mIdx = if (arch in vehGpu.indices) arch else VehicleBodyArch.BOAT
            drawDepth(vehGpu[mIdx].body[MeshLODLevel.LOD1], m)
        }

        val playerArch = vehLib.archForModel(game.model)
        val pSpin = game.distanceDriven / 0.39f
        if (game.onFoot) drawVehDepth(playerArch, game.playerVariant, game.carX, game.carZ, game.carHeading, 0f, pSpin, game.model)
        else drawVehDepth(playerArch, game.playerVariant, game.px, game.pz, game.heading, hudState.steer * 0.45f, pSpin, game.model)

        for (i in game.traffic.indices) {
            val c = game.traffic[i]
            drawVehDepth(getVehicleVariant(c.variant).arch, c.variant, c.x, c.z, c.heading, 0f, (c.s * c.dir) / 0.35f, c.model)
        }
        if (glbPeople.isNotEmpty()) {
            if (game.onFoot) {
                val pg = pickGlb(glbPeople, game.playerVariant)
                if (pg != null) {
                    val pm = glbPersonMatrix(
                        game.px, game.py, game.pz, game.heading, game.walkPhase,
                        abs(game.speed) > 0.25f, abs(game.speed) > 4.2f, game.playerVariant
                    )
                    for (part in pg.parts) if (!part.cutout) drawDepth(part.mesh, pm)
                }
            }
            var shadowPeds = 0
            for (pi in game.peds.indices) {
                if (shadowPeds >= 8) break
                val pp = game.peds[pi]
                val pdx = pp.x - game.px; val pdz = pp.z - game.pz
                if (pdx * pdx + pdz * pdz > 34f * 34f) continue
                val pg = pickGlb(glbPeople, pp.variant) ?: continue
                shadowPeds++
                val pm = glbPersonMatrix(
                    pp.x, game.map.roadSurfaceY(pp.x, pp.z), pp.z, pp.heading, pp.phase,
                    true, pp.running || pp.speed > 2.4f, pp.variant
                )
                for (part in pg.parts) if (!part.cutout) drawDepth(part.mesh, pm)
            }
        }

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
    }

    private fun drawPbrScene(
        vp: M4, lightVP: M4, night: Float, sunDir: V3,
        dayColor: V3, fogColor: V3, timeSeconds: Float
    ) {
        GLES30.glUseProgram(pbrProg)
        GLES30.glUniformMatrix4fv(uPbrLightVP, 1, false, lightVP.m, 0)
        GLES30.glUniform1f(uPbrUsePaint, 0f)
        GLES30.glUniform3f(uPbrPaint, 1f, 1f, 1f)
        GLES30.glUniform3f(uPbrCam, game.camX, game.camY, game.camZ)
        GLES30.glUniform3f(uPbrSun, sunDir.x, sunDir.y, sunDir.z)
        GLES30.glUniform3f(uPbrDay, dayColor.x, dayColor.y, dayColor.z)
        GLES30.glUniform3f(uPbrFogColor, fogColor.x, fogColor.y, fogColor.z)
        GLES30.glUniform1f(uPbrFog, FOG_DENSITY)
        GLES30.glUniform1f(uPbrNight, night)
        GLES30.glUniform1f(uPbrWindTime, timeSeconds)
        GLES30.glUniform1f(uPbrWindAmp, 0f)

        GLES30.glUniform2f(uPbrGlbMaps, 0f, 0f)
        GLES30.glUniform1f(uPbrAlbedoMode, 0f)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (asphaltNormTex != 0) asphaltNormTex else pbrNormTex)
        GLES30.glUniform1i(uPbrNormTex, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, pbrSurfTex)
        GLES30.glUniform1i(uPbrSurfTex, 1)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowDepthTex)
        GLES30.glUniform1i(uPbrShadowTex, 2)
        GLES30.glUniform2f(
            uPbrShadowParams,
            if (graphicsSettings.shadowQuality > 0) 1f else 0f,
            1f / max(1, shadowMapSize)
        )

        val ident = M4.identity()
        drawGpuMesh(bridgesGpu, ident, vp)
        drawGpuMesh(powerLinesGpu, ident, vp)

        for (i in landmarkLib.instances.indices) {
            val lm = landmarkLib.instances[i]
            val dx = lm.worldPos.x - game.camX; val dz = lm.worldPos.z - game.camZ
            val dist = sqrt(dx * dx + dz * dz)
            if (dist > 1400f) continue
            val lod = lm.lodGroup.selectLOD(dist)
            val model = M4.translate(lm.worldPos) * M4.rotY(lm.yaw)
            if (monumentTex != 0) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, monumentTex)
                GLES30.glUniform1i(uPbrAlbedoTex, 3)
                GLES30.glUniform1f(uPbrAlbedoMode, 1f)
            }
            drawGpuMesh(landmarkGpu[i][lod], model, vp)
            if (lm.lodGroup.name == "CambodianFlag" && cambodianFlagTex != 0 && cambodianFlagClothGpu.indexCount > 0 && dist < 480f) {
                val flagYaw = lm.yaw + sin(timeSeconds * 2.1f + i * 1.3f) * 0.09f
                val flagModel = M4.translate(lm.worldPos) * M4.rotY(flagYaw)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cambodianFlagTex)
                GLES30.glUniform1i(uPbrAlbedoTex, 3)
                GLES30.glUniform1f(uPbrAlbedoMode, 4f)
                GLES30.glUniform1f(uPbrUsePaint, 0f)
                drawGpuMesh(cambodianFlagClothGpu, flagModel, vp)
            }
        }
        GLES30.glUniform1f(uPbrAlbedoMode, 0f)

        val camFx = sin(game.camYaw); val camFz = cos(game.camYaw)
        if (glbBuildings.isNotEmpty() && glbBuildingPlacements.isNotEmpty()) {
            GLES30.glUniform1f(uPbrWindAmp, 0f)
            GLES30.glUniform1f(uPbrUsePaint, -1f)
            var drawnBld = 0
            for (i in glbBuildingPlacements.indices) {
                if (drawnBld >= 180) break
                val bp = glbBuildingPlacements[i]
                val dx = bp.x - game.camX; val dz = bp.z - game.camZ
                val dist2 = dx * dx + dz * dz
                if (dist2 > 300f * 300f) continue
                if (dist2 > 48f * 48f && (dx * camFx + dz * camFz) < -32f) continue
                val bm = M4.translate(bp.x, game.map.terrainY(bp.x, bp.z), bp.z) * (M4.rotY(bp.yaw) * M4.scale(bp.sx, bp.sy, bp.sz))
                val bg = glbBuildings[bp.modelIdx]
                if (bg.parts.none { it.tex != 0 }) {
                    val bPal = arrayOf(
                        V3(0.86f, 0.72f, 0.54f), V3(0.58f, 0.72f, 0.84f), V3(0.82f, 0.58f, 0.46f),
                        V3(0.64f, 0.76f, 0.64f), V3(0.78f, 0.72f, 0.62f), V3(0.52f, 0.60f, 0.70f),
                        V3(0.84f, 0.78f, 0.52f), V3(0.72f, 0.62f, 0.68f)
                    )
                    val bc = bPal[i % bPal.size]
                    GLES30.glUniform1f(uPbrUsePaint, 2f)
                    GLES30.glUniform3f(uPbrPaint, bc.x, bc.y, bc.z)
                } else {
                    GLES30.glUniform1f(uPbrUsePaint, -1f)
                }
                drawGlbModel(bg, bm, vp)
                drawnBld++
            }
            GLES30.glUniform1f(uPbrUsePaint, 0f)
        }
        val gfx = graphicsSettings
        val propMaxDist = when (gfx.viewDistance) { 0 -> 220f; 2 -> 460f; else -> 340f }
        val propMaxDist2 = propMaxDist * propMaxDist
        val grassMaxDist = when (gfx.grassDensity) { 0 -> 55f; 1 -> 75f; else -> 95f }
        val grassMaxDist2 = grassMaxDist * grassMaxDist
        for (i in propInstances.indices) {
            val p = propInstances[i]
            if (p.kind == PropKind.GRASS_TUFT) continue
            val dx = p.pos.x - game.camX; val dz = p.pos.z - game.camZ
            val dist2 = dx * dx + dz * dz
            if (dist2 > propMaxDist2) continue
            if (dist2 > 32f * 32f && (dx * camFx + dz * camFz) < -18f) continue
            if (p.kind == PropKind.GRASS_TUFT && dist2 > grassMaxDist2) continue
            if (p.kind == PropKind.SHRUB && dist2 > 170f * 170f) continue
            val dist = sqrt(dist2)
            val windAmp = when (p.kind) {
                PropKind.TREE, PropKind.PALM_TREE -> if (dist2 < 120f * 120f) 0.075f else 0f
                PropKind.SHRUB, PropKind.GRASS_TUFT -> if (dist2 < 75f * 75f) 0.045f else 0f
                else -> 0f
            }
            GLES30.glUniform1f(uPbrWindAmp, windAmp)
            if (p.kind == PropKind.TREE || p.kind == PropKind.PALM_TREE) {
                val tg = if (p.kind == PropKind.TREE) {
                    pickGlb(glbTrees, i)
                } else {
                    pickGlb(glbPalms, i) ?: pickGlb(glbTrees, i)
                }
                if (tg != null) {
                    if (dist2 <= GLB_TREE_DRAW_DISTANCE * GLB_TREE_DRAW_DISTANCE) {
                        val tm = M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale))
                        drawGlbModel(tg, tm, vp)
                    }
                    continue
                }
            }
            if (p.kind == PropKind.BENCH && glbBenches.isNotEmpty()) {
                val bg = pickGlb(glbBenches, i)
                if (bg != null) {
                    if (dist2 <= 450f * 450f) {
                        val bm = M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale))
                        drawGlbModel(bg, bm, vp)
                    }
                    continue
                }
            }
            if (p.kind == PropKind.STREET_LAMP && glbLamps.isNotEmpty() && dist2 <= 480f * 480f) {
                val lg = pickGlb(glbLamps, i)
                if (lg != null) {
                    val lm = M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale))
                    drawGlbModel(lg, lm, vp)
                    GLES30.glUniform1f(uPbrAlbedoMode, 0f)
                    GLES30.glUniform1f(uPbrUsePaint, 2f)
                    GLES30.glUniform3f(uPbrPaint, 1.0f, 0.88f, 0.52f)
                    drawGpuMesh(unitBoxGpu, lm * M4.translate(0f, 4.35f, 0f) * M4.scale(0.22f, 0.24f, 0.22f), vp)
                    GLES30.glUniform1f(uPbrUsePaint, 0f)
                    continue
                }
            }
            if (p.kind == PropKind.SHRUB) {
                val sg = when {
                    i % 9 == 0 && glbRocks.isNotEmpty() -> pickGlb(glbRocks, i)
                    glbShrubs.isNotEmpty() -> pickGlb(glbShrubs, i)
                    glbGrass.isNotEmpty() -> pickGlb(glbGrass, i)
                    glbParkProps.isNotEmpty() -> pickGlb(glbParkProps, i)
                    else -> null
                }
                if (sg != null) {
                    if (dist2 <= 400f * 400f) {
                        val sm = M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale))
                        drawGlbModel(sg, sm, vp)
                    }
                    continue
                }
            }
            if (p.kind == PropKind.GRASS_TUFT) {
                val gg = when {
                    glbGrass.isNotEmpty() -> pickGlb(glbGrass, i)
                    glbRocks.isNotEmpty() -> pickGlb(glbRocks, i)
                    glbShrubs.isNotEmpty() -> pickGlb(glbShrubs, i)
                    glbParkProps.isNotEmpty() -> pickGlb(glbParkProps, i)
                    else -> null
                }
                if (gg != null) {
                    if (dist2 <= 280f * 280f) {
                        val gm = M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale))
                        drawGlbModel(gg, gm, vp)
                    }
                    continue
                }
            }
            if (p.kind == PropKind.ROAD_SIGN && glbSigns.isNotEmpty()) {
                val sg = pickGlb(glbSigns, i)
                if (sg != null) {
                    if (dist2 <= 450f * 450f) {
                        val sm = M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale))
                        drawGlbModel(sg, sm, vp)
                    }
                    continue
                }
            }
            if (p.kind == PropKind.TRAFFIC_LIGHT && glbTrafficLights.isNotEmpty()) {
                val tg = pickGlb(glbTrafficLights, i)
                if (tg != null) {
                    if (dist2 <= 450f * 450f) {
                        val tm = M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale))
                        drawGlbModel(tg, tm, vp)
                    }
                    continue
                }
            }
            if (p.kind == PropKind.KHMER_STALL && glbStalls.isNotEmpty()) {
                val sg = pickGlb(glbStalls, i)
                if (sg != null) {
                    if (dist2 <= 420f * 420f) {
                        val sm = M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale))
                        drawGlbModel(sg, sm, vp)
                    }
                    continue
                }
            }
            if ((p.kind == PropKind.FENCE || p.kind == PropKind.BARRIER) && glbFences.isNotEmpty()) {
                val fg = pickGlb(glbFences, i)
                if (fg != null) {
                    if (dist2 <= 420f * 420f) {
                        val fm = M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale))
                        drawGlbModel(fg, fm, vp)
                    }
                    continue
                }
            }
            if (p.kind == PropKind.SHOP_SIGN && glbParkProps.isNotEmpty()) {
                val pg = pickGlb(glbParkProps, i)
                if (pg != null) {
                    if (dist2 <= 450f * 450f) {
                        val pm = M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale))
                        drawGlbModel(pg, pm, vp)
                    }
                    continue
                }
            }

            val lod = envLib.getProp(p.kind).selectLOD(dist)
            val model = M4.translate(p.pos) * (M4.rotY(p.yaw) * M4.scale(p.scale, p.scale, p.scale))
            if (p.kind == PropKind.TREE && foliageTex != 0) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, foliageTex)
                GLES30.glUniform1i(uPbrAlbedoTex, 3)
                GLES30.glUniform1f(uPbrAlbedoMode, 2f)
            } else {
                GLES30.glUniform1f(uPbrAlbedoMode, 0f)
            }
            drawGpuMesh(propGpu[p.kind][lod], model, vp)
            if (p.kind == PropKind.STREET_LAMP && cambodianFlagTex != 0 && smallPoleFlagGpu.indexCount > 0 && dist2 < 110f * 110f) {
                GLES30.glUniform1f(uPbrWindAmp, 0f)
                GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, cambodianFlagTex)
                GLES30.glUniform1i(uPbrAlbedoTex, 3)
                GLES30.glUniform1f(uPbrAlbedoMode, 4f)
                GLES30.glUniform1f(uPbrUsePaint, 0f)
                drawGpuMesh(smallPoleFlagGpu, model, vp)
                GLES30.glUniform1f(uPbrAlbedoMode, 0f)
            }
        }
        drawDynamicPubgGrass(vp, camFx, camFz)
        GLES30.glUniform1f(uPbrWindAmp, 0f)
        GLES30.glUniform1f(uPbrAlbedoMode, 0f)

        fun drawVehicle(
            arch: Int, packVariant: Int, x: Float, z: Float, heading: Float,
            steerAng: Float, spinAng: Float, vehModel: Int,
            bodyRoll: Float = 0f, bodyPitch: Float = 0f, bodyBob: Float = 0f
        ) {
            val dx = x - game.camX; val dz = z - game.camZ
            val dist = sqrt(dx * dx + dz * dz)
            if (dist > 450f) return
            val dynRot = M4.rotY(heading) * (M4.rotZ(bodyRoll) * M4.rotX(bodyPitch))
            if (!isWatercraft(vehModel)) {
                val vg = pickGlbVehicle(vehModel, packVariant)
                if (vg != null) {
                    val fit = glbFit(vg, vehModel)
                    val baseY = game.map.roadSurfaceY(x, z) + bodyBob
                    val gm = M4.translate(x, baseY, z) * (dynRot * M4.scale(fit, fit, fit))
                    drawGlbModel(vg, gm, vp)
                    return
                }
            }
            val mIdx = if (arch in vehGpu.indices) arch else VehicleBodyArch.BOAT
            val va = vehLib.getByArch(mIdx)
            val lod = va.body.selectLOD(dist)
            val vy = if (isWatercraft(vehModel)) {
                0.02f + sin(timeSeconds * 2.3f) * 0.05f
            } else {
                game.map.roadSurfaceY(x, z) + bodyBob
            }
            val carMat = M4.translate(x, vy, z) * dynRot
            drawGpuMesh(vehGpu[mIdx].body[lod], carMat, vp)
            val wheelMesh = vehGpu[mIdx].wheel[lod]
            if (wheelMesh.indexCount > 0 && va.wheels.isNotEmpty()) {
                val savedPaint = if (vehModel == VehicleModel.SEDAN || vehModel == VehicleModel.SUV || vehModel == VehicleModel.PICKUP) 2f else 0f
                GLES30.glUniform1f(uPbrUsePaint, 0f)
                for (w in va.wheels) {
                    val steerM = if (w.steerable) M4.rotY(steerAng) else M4.identity()
                    val wm = carMat * (M4.translate(w.offset.x, w.offset.y, w.offset.z) * (steerM * M4.rotX(spinAng)))
                    drawGpuMesh(wheelMesh, wm, vp)
                }
                GLES30.glUniform1f(uPbrUsePaint, savedPaint)
            }
        }

        val playerSpin = game.distanceDriven / 0.39f
        val pArch = vehLib.archForModel(game.model)
        fun shouldPaintVehicle(vehModel: Int, variant: Int): Boolean {
            if (vehModel != VehicleModel.SEDAN && vehModel != VehicleModel.SUV && vehModel != VehicleModel.PICKUP && vehModel != VehicleModel.MOTO) return false
            // Never tint GLB vehicles (they already have black tires, dark windows, and real car colors)
            val vg = pickGlbVehicle(vehModel, variant)
            return vg == null
        }
        val pUsePaint = if (shouldPaintVehicle(game.model, game.playerVariant)) 2f else 0.25f
        val pColor = if (game.playerVariant > 0) getVehicleVariant(game.playerVariant).paintColor else V3(0.72f, 0.10f, 0.12f)
        GLES30.glUniform1f(uPbrUsePaint, pUsePaint)
        GLES30.glUniform3f(uPbrPaint, pColor.x, pColor.y, pColor.z)
        if (game.onFoot) {
            drawVehicle(pArch, game.playerVariant, game.carX, game.carZ, game.carHeading, 0f, playerSpin, game.model)
        } else {
            val sh = sin(game.heading)
            val ch = cos(game.heading)
            val yAhead = game.map.roadSurfaceY(game.px + sh * 1.4f, game.pz + ch * 1.4f) +
                game.map.groundBumpY(game.px + sh * 1.4f, game.pz + ch * 1.4f)
            val yBehind = game.map.roadSurfaceY(game.px - sh * 1.4f, game.pz - ch * 1.4f) +
                game.map.groundBumpY(game.px - sh * 1.4f, game.pz - ch * 1.4f)
            val yLeft = game.map.roadSurfaceY(game.px - ch * 0.9f, game.pz + sh * 0.9f) +
                game.map.groundBumpY(game.px - ch * 0.9f, game.pz + sh * 0.9f)
            val yRight = game.map.roadSurfaceY(game.px + ch * 0.9f, game.pz - sh * 0.9f) +
                game.map.groundBumpY(game.px + ch * 0.9f, game.pz - sh * 0.9f)
            val slopePitch = if (isWatercraft(game.model)) 0f else clampf((yBehind - yAhead) / 2.8f, -0.35f, 0.35f)
            val terrainRoll = if (isWatercraft(game.model)) 0f else clampf((yLeft - yRight) / 1.8f, -0.22f, 0.22f)
            val pRoll: Float
            val pPitch: Float
            if (NativeEngine.available && !isWatercraft(game.model)) {
                NativeEngine.computeVehicleDynamicsNative(
                    game.speed, hudState.steer, hudState.throttle, hudState.brake,
                    timeSeconds, game.model == VehicleModel.MOTO, slopePitch, vehDynTmp
                )
                pRoll = vehDynTmp[0] + terrainRoll; pPitch = vehDynTmp[1]
            } else {
                val spdNorm = clampf(abs(game.speed) / 12f, 0f, 1f)
                pRoll = (if (game.model == VehicleModel.MOTO) -hudState.steer * spdNorm * 0.26f else hudState.steer * spdNorm * 0.045f) + terrainRoll
                pPitch = slopePitch - clampf(hudState.throttle - hudState.brake, -1f, 1f) * 0.028f
            }
            drawVehicle(pArch, game.playerVariant, game.px, game.pz, game.heading, hudState.steer * 0.45f, playerSpin, game.model, pRoll, pPitch, 0f)
        }
        for (i in game.traffic.indices) {
            val c = game.traffic[i]
            val vv = getVehicleVariant(c.variant)
            val cSpin = (c.s * c.dir) / 0.35f
            val tdx = c.x - game.camX; val tdz = c.z - game.camZ
            val cPitch = if (tdx * tdx + tdz * tdz < 140f * 140f && !isWatercraft(c.model)) {
                val tyA = game.map.roadSurfaceY(c.x + sin(c.heading) * 1.4f, c.z + cos(c.heading) * 1.4f)
                val tyB = game.map.roadSurfaceY(c.x - sin(c.heading) * 1.4f, c.z - cos(c.heading) * 1.4f)
                clampf((tyB - tyA) / 2.8f, -0.35f, 0.35f)
            } else 0f
            if (c.isPolice && glbPoliceCar != null) {
                val pg = glbPoliceCar!!
                val yP = game.map.roadSurfaceY(c.x, c.z)
                val pMat = M4.translate(c.x, yP, c.z) * (M4.rotY(c.heading) * M4.rotX(cPitch))
                GLES30.glUniform1f(uPbrUsePaint, 0.25f)
                drawGlbModel(pg, pMat, vp)
                val flash = ((game.elapsed * 9f).toInt() % 2 == 0)
                GLES30.glUniform1f(uPbrAlbedoMode, 0f)
                GLES30.glUniform1f(uPbrUsePaint, 2f)
                GLES30.glUniform3f(uPbrPaint, if (flash) 1f else 0.10f, 0.12f, if (flash) 0.12f else 1f)
                drawGpuMesh(unitBoxGpu, pMat * M4.translate(-0.24f, pg.height + 0.04f, -0.05f) * M4.scale(0.36f, 0.11f, 0.22f), vp)
                GLES30.glUniform3f(uPbrPaint, if (flash) 0.10f else 1f, 0.12f, if (flash) 1f else 0.12f)
                drawGpuMesh(unitBoxGpu, pMat * M4.translate(0.24f, pg.height + 0.04f, -0.05f) * M4.scale(0.36f, 0.11f, 0.22f), vp)
                GLES30.glUniform1f(uPbrUsePaint, 0f)
            } else if (c.isPolice) {
                // Dedicated Black & White Police Cruiser (matches reference police sedan)
                val distP = sqrt(tdx * tdx + tdz * tdz)
                val lodP = vehLib.getByArch(VehicleBodyArch.SEDAN).body.selectLOD(distP)
                val yP = game.map.roadSurfaceY(c.x, c.z)
                val pMat = M4.translate(c.x, yP, c.z) * (M4.rotY(c.heading) * M4.rotX(cPitch))
                GLES30.glUniform1f(uPbrAlbedoMode, 0f)
                GLES30.glUniform1f(uPbrUsePaint, 2f)
                GLES30.glUniform3f(uPbrPaint, 0.08f, 0.09f, 0.12f)
                drawGpuMesh(vehGpu[VehicleBodyArch.SEDAN].body[lodP], pMat, vp)
                for (wm in vehLib.getByArch(VehicleBodyArch.SEDAN).wheels) {
                    val wMat = pMat * (M4.translate(wm.offset) * M4.rotX(cSpin))
                    drawGpuMesh(vehGpu[VehicleBodyArch.SEDAN].wheel[lodP], wMat, vp)
                }
                // Crisp white police doors & roof stripe + flashing red/blue lightbar
                GLES30.glUniform3f(uPbrPaint, 0.94f, 0.95f, 0.97f)
                drawGpuMesh(unitBoxGpu, pMat * M4.translate(0f, 0.72f, 0.05f) * M4.scale(1.88f, 0.42f, 1.55f), vp)
                val flash = ((game.elapsed * 9f).toInt() % 2 == 0)
                GLES30.glUniform3f(uPbrPaint, if (flash) 1f else 0.10f, 0.12f, if (flash) 0.12f else 1f)
                drawGpuMesh(unitBoxGpu, pMat * M4.translate(-0.26f, 1.52f, -0.05f) * M4.scale(0.40f, 0.13f, 0.24f), vp)
                GLES30.glUniform3f(uPbrPaint, if (flash) 0.10f else 1f, 0.12f, if (flash) 1f else 0.12f)
                drawGpuMesh(unitBoxGpu, pMat * M4.translate(0.26f, 1.52f, -0.05f) * M4.scale(0.40f, 0.13f, 0.24f), vp)
                GLES30.glUniform1f(uPbrUsePaint, 0f)
            } else {
                val cUsePaint = if (shouldPaintVehicle(c.model, c.variant)) 2f else 0.25f
                GLES30.glUniform1f(uPbrUsePaint, cUsePaint)
                GLES30.glUniform3f(uPbrPaint, vv.paintColor.x, vv.paintColor.y, vv.paintColor.z)
                drawVehicle(vv.arch, c.variant, c.x, c.z, c.heading, 0f, cSpin, c.model, 0f, cPitch, 0f)
            }
        }
        if (game.tracers.isNotEmpty()) {
            GLES30.glUniform1f(uPbrAlbedoMode, 0f)
            GLES30.glUniform1f(uPbrUsePaint, 2f)
            GLES30.glUniform3f(uPbrPaint, 1.0f, 0.85f, 0.25f)
            for (tr in game.tracers) {
                val dx = tr.x1 - tr.x0; val dy = tr.y1 - tr.y0; val dz = tr.z1 - tr.z0
                val len = sqrt(dx * dx + dy * dy + dz * dz)
                if (len > 0.1f) {
                    val yaw = atan2(dx, dz)
                    val mid = M4.translate((tr.x0 + tr.x1) * 0.5f, (tr.y0 + tr.y1) * 0.5f, (tr.z0 + tr.z1) * 0.5f) * M4.rotY(yaw)
                    drawGpuMesh(unitBoxGpu, mid * M4.scale(0.055f, 0.055f, len), vp)
                }
            }
            GLES30.glUniform1f(uPbrUsePaint, 0f)
        }
        GLES30.glUniform1f(uPbrUsePaint, 0f)

        for (bi in game.boats.indices) {
            val b = game.boats[bi]
            val dx = b.x - game.camX; val dz = b.z - game.camZ
            val dist = sqrt(dx * dx + dz * dz)
            if (dist > 450f) continue
            val bArch = vehLib.archForModel(b.model)
            val lod = vehLib.getByArch(bArch).body.selectLOD(dist)
            val by = 0.02f + sin(b.bobPhase) * 0.055f
            val roll = cos(b.bobPhase * 0.8f) * 0.035f
            val pitch = sin(b.bobPhase * 1.15f) * 0.025f
            val bMat = M4.translate(b.x, by, b.z) * (M4.rotY(b.heading) * (M4.rotZ(roll) * M4.rotX(pitch)))
            val glbBoat = pickGlb(glbBoats, bi)
            if (glbBoat != null) {
                drawGlbModel(glbBoat, bMat, vp)
            } else {
                drawGpuMesh(vehGpu[bArch].body[lod], bMat, vp)
            }
        }

        for (a in game.planes) {
            val dx = a.x - game.camX; val dz = a.z - game.camZ
            val dist = sqrt(dx * dx + dz * dz)
            if (dist > 1400f) continue
            val lod = envLib.airplane.selectLOD(dist * 0.18f)
            val planeMat = M4.translate(a.x, a.y, a.z) * (M4.rotY(a.heading) * M4.rotZ(a.bank))
            drawGpuMesh(airplaneGpu[lod], planeMat, vp)
        }

        drawGlbPeople(vp)


        GLES30.glDisableVertexAttribArray(4)
        GLES30.glDisableVertexAttribArray(3)
        GLES30.glDisableVertexAttribArray(2)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }
}
