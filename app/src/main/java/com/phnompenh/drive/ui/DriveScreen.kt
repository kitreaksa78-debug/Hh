package com.phnompenh.drive.ui

import android.content.Context
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.phnompenh.drive.R
import com.phnompenh.drive.gl.DriveInputController
import com.phnompenh.drive.gl.NavSnapshot
import com.phnompenh.drive.engine.VehicleModel
import com.phnompenh.drive.gl.PhnomPenhRenderer
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay

private class DriveEglConfigChooser : GLSurfaceView.EGLConfigChooser {
    companion object {
        private const val EGL_OPENGL_ES3_BIT = 0x0040
    }

    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        val depthOptions = intArrayOf(24, 16, 0)
        val sampleOptions = intArrayOf(0)
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfig = IntArray(1)
        val value = IntArray(1)

        for (samples in sampleOptions) {
            for (depth in depthOptions) {
                val attrs = intArrayOf(
                    EGL10.EGL_SURFACE_TYPE, EGL10.EGL_WINDOW_BIT,
                    EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                    EGL10.EGL_RED_SIZE, 8,
                    EGL10.EGL_GREEN_SIZE, 8,
                    EGL10.EGL_BLUE_SIZE, 8,
                    EGL10.EGL_DEPTH_SIZE, depth,
                    EGL10.EGL_SAMPLE_BUFFERS, if (samples > 0) 1 else 0,
                    EGL10.EGL_SAMPLES, samples,
                    EGL10.EGL_NONE
                )
                if (egl.eglChooseConfig(display, attrs, configs, 1, numConfig) && numConfig[0] > 0) {
                    val candidate = configs[0] ?: continue
                    egl.eglGetConfigAttrib(display, candidate, EGL10.EGL_DEPTH_SIZE, value)
                    if (value[0] >= depth) {
                        return candidate
                    }
                }
            }
        }

        val fallback = intArrayOf(
            EGL10.EGL_SURFACE_TYPE, EGL10.EGL_WINDOW_BIT,
            EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
            EGL10.EGL_RED_SIZE, 8,
            EGL10.EGL_GREEN_SIZE, 8,
            EGL10.EGL_BLUE_SIZE, 8,
            EGL10.EGL_DEPTH_SIZE, 16,
            EGL10.EGL_NONE
        )
        egl.eglChooseConfig(display, fallback, configs, 1, numConfig)
        return configs[0] ?: throw IllegalStateException("No OpenGL ES 3 EGLConfig available")
    }
}

private class DriveGLSurfaceView(
    context: Context,
    private val inputController: DriveInputController,
    renderer: PhnomPenhRenderer
) : GLSurfaceView(context) {
    init {
        setEGLContextClientVersion(3)
        setEGLConfigChooser(DriveEglConfigChooser())
        preserveEGLContextOnPause = true
        setRenderer(renderer)
        renderMode = RENDERMODE_CONTINUOUSLY
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            performClick()
        }
        return inputController.handleTouchEvent(event)
    }
}

@Composable
fun DriveScreen(
    onRadioChanged: (Boolean) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isReady by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var showMapSheet by remember { mutableStateOf(false) }
    var navSnapshot by remember { mutableStateOf(NavSnapshot()) }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    val inputController = remember {
        DriveInputController().apply {
            onFullMapChanged = { open ->
                mainHandler.post {
                    if (open) onLostFocus()
                    showMapSheet = open
                }
            }
        }
    }
    BackHandler(enabled = showMapSheet) {
        showMapSheet = false
        inputController.closeFullMap()
    }

    val renderer = remember(context) {
        PhnomPenhRenderer(
            context = context.applicationContext,
            inputController = inputController,
            onReadyChanged = { ready, err ->
                mainHandler.post {
                    isReady = ready
                    errorMessage = err
                }
            },
            onRadioChanged = onRadioChanged,
            onNavSnapshot = { snap ->
                mainHandler.post { navSnapshot = snap }
            }
        )
    }
    val glView = remember(context, renderer) {
        DriveGLSurfaceView(context, inputController, renderer)
    }

    DisposableEffect(lifecycleOwner, glView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> glView.onResume()
                Lifecycle.Event.ON_PAUSE -> {
                    inputController.onLostFocus()
                    glView.onPause()
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            AndroidView(
                factory = { glView },
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("drive_gl_surface")
            )

            if (isReady && errorMessage == null && !showMapSheet) {
                var selectedVeh by remember { mutableStateOf(VehicleModel.SEDAN) }
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xAA0C1118))
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val choices = listOf(
                        Triple(VehicleModel.SEDAN, "ឡាន", 0),
                        Triple(VehicleModel.MOTO, "ម៉ូតូ", 65),
                        Triple(VehicleModel.TUKTUK, "កង់បី", 5)
                    )
                    for ((mdl, label, variant) in choices) {
                        val active = selectedVeh == mdl
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(if (active) Color(0xFFFFC107) else Color.Transparent)
                                .clickable {
                                    selectedVeh = mdl
                                    renderer.switchPlayerVehicle(mdl, variant)
                                }
                                .padding(horizontal = 12.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = label,
                                color = if (active) Color(0xFF11161E) else Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                }
            }

            if (isReady && errorMessage == null && showMapSheet) {
                GoogleMapRouteSheet(
                    navSnapshot = navSnapshot,
                    mapData = renderer.getMapDataOrNull(),
                    placesCatalog = remember(isReady) { renderer.getPlacesCatalog() },
                    initialRoute = renderer.getCurrentRoute(),
                    computeOfflineRoute = renderer::findOfflineRoute,
                    onInjectLiveBuildings = renderer::injectLiveBuildings,
                    onStartRoute = { route, teleportToStart, autoWalk ->
                        renderer.applyRoute(route, teleportToStart, autoWalk)
                        showMapSheet = false
                        inputController.closeFullMap()
                    },
                    onTeleportTo = { lat, lon, walk ->
                        renderer.teleportTo(lat, lon, walk)
                        showMapSheet = false
                        inputController.closeFullMap()
                    },
                    onClearRoute = {
                        renderer.clearRoute()
                    },
                    onClose = {
                        showMapSheet = false
                        inputController.closeFullMap()
                    }
                )
            }

            if (!isReady && errorMessage == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .testTag("loading_overlay")
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.loading_screen),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alpha = 0.35f,
                        modifier = Modifier.fillMaxSize()
                    )
                    Image(
                        painter = painterResource(id = R.drawable.loading_screen),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colors = listOf(
                                        Color.Transparent,
                                        Color.Transparent,
                                        Color.Black.copy(alpha = 0.65f)
                                    )
                                )
                            )
                    )
                    CircularProgressIndicator(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 24.dp, bottom = 20.dp)
                            .size(26.dp),
                        strokeWidth = 3.0.dp,
                        color = Color(0xFFFFD54F)
                    )
                }
            }

            errorMessage?.let { msg ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.background)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Card(
                        modifier = Modifier
                            .widthIn(max = 520.dp)
                            .testTag("error_card"),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        )
                    ) {
                        Column(modifier = Modifier.padding(20.dp)) {
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }
    }
}
