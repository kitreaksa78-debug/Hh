package com.phnompenh.drive.gl

import android.graphics.Bitmap
import android.util.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Small in-app HTTP server to watch the running game from a browser on the same Wi-Fi/LAN.
 *
 *   GET /             live viewer page (MJPEG stream + telemetry panel)
 *   GET /stream.mjpg  live MJPEG stream of the game screen
 *   GET /frame.jpg    latest JPEG snapshot
 *   GET /api/status   JSON telemetry (position, heading, speed, camera, time of day, fps, frame)
 *
 * The GL thread calls [hasClients] cheaply and hands raw RGBA frames to [pushFrame] only while
 * someone is watching; a background thread downscales and JPEG-encodes them.
 */
class LiveViewServer(
    val port: Int = 8099,
    private val statusJson: () -> String
) {
    companion object {
        private const val TAG = "PPDriveLiveView"
        const val STREAM_WIDTH = 640

        /** IP address of the Wi-Fi / hotspot interface, or 127.0.0.1 when offline. */
        fun localIpAddress(): String {
            try {
                val ifs = NetworkInterface.getNetworkInterfaces() ?: return "127.0.0.1"
                var fallback = "127.0.0.1"
                for (ni in ifs) {
                    if (!ni.isUp || ni.isLoopback) continue
                    val name = ni.name ?: ""
                    for (addr in ni.inetAddresses) {
                        val host = addr.hostAddress ?: continue
                        if (host.contains(':')) continue
                        if (name.startsWith("wlan") || name.startsWith("ap") || name.startsWith("eth")) return host
                        if (fallback == "127.0.0.1" && !addr.isLoopbackAddress) fallback = host
                    }
                }
                return fallback
            } catch (_: Throwable) {
                return "127.0.0.1"
            }
        }
    }

    @Volatile private var latestJpeg: ByteArray? = null
    @Volatile private var latestFrameId: Long = 0L
    @Volatile private var lastClientMs: Long = 0L
    @Volatile private var running = false
    @Volatile private var encodeWorkerActive = false
    private val streamClients = AtomicInteger(0)
    private val lock = Object()
    private val pendingLock = Object()
    private var pendingRgba: ByteArray? = null
    private var pendingW = 0
    private var pendingH = 0
    private var server: ServerSocket? = null

    /** True while a viewer is connected or recently polled (keeps the GL readback cost at zero otherwise). */
    fun hasClients(): Boolean {
        if (streamClients.get() > 0) return true
        return System.currentTimeMillis() - lastClientMs < 2500
    }

    fun start() {
        if (running) return
        running = true
        thread(name = "LiveViewServer", isDaemon = true) {
            try {
                val ss = ServerSocket(port)
                server = ss
                Log.i(TAG, "Live view server listening on port $port")
                while (running) {
                    val sock = try {
                        ss.accept()
                    } catch (_: Exception) {
                        if (!running) break else continue
                    }
                    thread(name = "LiveViewConn", isDaemon = true) { handle(sock) }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Live view server unavailable: ${t.message}")
            }
        }
    }

    fun stop() {
        running = false
        try { server?.close() } catch (_: Exception) {}
        server = null
    }

    /** Called from the GL thread with a fresh RGBA buffer (GL origin = bottom-left). */
    fun pushFrame(rgba: ByteArray, w: Int, h: Int) {
        if (w < 8 || h < 8) return
        synchronized(pendingLock) {
            pendingRgba = rgba
            pendingW = w
            pendingH = h
            if (encodeWorkerActive) return
            encodeWorkerActive = true
        }
        thread(name = "LiveViewEncode", isDaemon = true) {
            while (true) {
                val data: ByteArray
                val ww: Int
                val hh: Int
                synchronized(pendingLock) {
                    val r = pendingRgba
                    if (r == null) {
                        encodeWorkerActive = false
                        return@thread
                    }
                    data = r
                    ww = pendingW
                    hh = pendingH
                    pendingRgba = null
                }
                try {
                    encode(data, ww, hh)
                } catch (t: Throwable) {
                    Log.w(TAG, "frame encode failed: ${t.message}")
                }
            }
        }
    }

    private fun encode(rgba: ByteArray, w: Int, h: Int) {
        val outW = minOf(STREAM_WIDTH, w)
        val scale = w.toFloat() / outW
        val outH = (h / scale).toInt().coerceAtLeast(1)
        val pixels = IntArray(outW * outH)
        for (y in 0 until outH) {
            val sy = (h - 1 - ((y + 0.5f) * scale).toInt()).coerceIn(0, h - 1)
            val rowBase = sy * w * 4
            val o = y * outW
            for (x in 0 until outW) {
                val sx = ((x + 0.5f) * scale).toInt().coerceIn(0, w - 1)
                val i = rowBase + sx * 4
                val r = rgba[i].toInt() and 255
                val g = rgba[i + 1].toInt() and 255
                val b = rgba[i + 2].toInt() and 255
                pixels[o + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        val bmp = Bitmap.createBitmap(pixels, outW, outH, Bitmap.Config.ARGB_8888)
        val bos = ByteArrayOutputStream(96 * 1024)
        bmp.compress(Bitmap.CompressFormat.JPEG, 74, bos)
        bmp.recycle()
        latestJpeg = bos.toByteArray()
        synchronized(lock) {
            latestFrameId++
            lock.notifyAll()
        }
    }

    private fun handle(sock: Socket) {
        try {
            sock.use { s ->
                s.soTimeout = 5000
                val input = BufferedInputStream(s.getInputStream())
                val reqLine = readLine(input) ?: return
                while (true) {
                    val l = readLine(input) ?: break
                    if (l.isEmpty()) break
                }
                lastClientMs = System.currentTimeMillis()
                val parts = reqLine.split(" ")
                val path = if (parts.size >= 2) parts[1].substringBefore('?') else "/"
                val out = s.getOutputStream()
                when (path) {
                    "/", "/index.html" -> sendText(out, "text/html; charset=utf-8", INDEX_HTML)
                    "/api/status", "/api/live" -> sendText(out, "application/json; charset=utf-8", statusJson())
                    "/frame.jpg" -> {
                        val jpg = awaitJpeg(2500)
                        if (jpg == null) sendText(out, "text/plain; charset=utf-8", "no frame yet") else sendJpeg(out, jpg)
                    }
                    "/stream.mjpg" -> streamMjpeg(s, out)
                    else -> sendText(out, "text/plain; charset=utf-8", "not found")
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun streamMjpeg(sock: Socket, out: OutputStream) {
        out.write(("HTTP/1.1 200 OK\r\n" +
            "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n" +
            "Cache-Control: no-store, no-cache, must-revalidate\r\n" +
            "Pragma: no-cache\r\n" +
            "Connection: close\r\n\r\n").toByteArray())
        out.flush()
        streamClients.incrementAndGet()
        try {
            var lastId = -1L
            while (running && !sock.isClosed) {
                var jpg: ByteArray? = null
                var id = lastId
                synchronized(lock) {
                    if (latestFrameId == lastId) lock.wait(700)
                    jpg = latestJpeg
                    id = latestFrameId
                }
                val frame = jpg
                if (frame == null || id == lastId) continue
                lastId = id
                out.write("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ${frame.size}\r\n\r\n".toByteArray())
                out.write(frame)
                out.write("\r\n".toByteArray())
                out.flush()
                lastClientMs = System.currentTimeMillis()
            }
        } catch (_: Throwable) {
        } finally {
            streamClients.decrementAndGet()
        }
    }

    private fun awaitJpeg(timeoutMs: Long): ByteArray? {
        val deadline = System.currentTimeMillis() + timeoutMs
        synchronized(lock) {
            while (latestJpeg == null) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                lock.wait(left)
            }
            return latestJpeg
        }
    }

    private fun sendText(out: OutputStream, contentType: String, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: $contentType\r\nContent-Length: ${bytes.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(bytes)
        out.flush()
    }

    private fun sendJpeg(out: OutputStream, jpg: ByteArray) {
        out.write(("HTTP/1.1 200 OK\r\nContent-Type: image/jpeg\r\nContent-Length: ${jpg.size}\r\n" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n").toByteArray())
        out.write(jpg)
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length < 2048) sb.append(c.toChar())
        }
    }

    private val INDEX_HTML = """<!doctype html>
<html lang="km"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Phnom Penh Drive - Live</title>
<style>
body{margin:0;background:#0c1016;color:#e6edf3;font-family:system-ui,sans-serif}
header{padding:10px 16px;background:#111827;display:flex;gap:12px;align-items:center;flex-wrap:wrap}
header b{color:#4dd0e1;letter-spacing:.5px}
#st{font-size:13px;color:#9fb3c8}
#wrap{padding:10px 16px}
img{max-width:100%;border:1px solid #263241;border-radius:8px;background:#000;display:block}
small{color:#708090}
</style></head><body>
<header><b>PHNOM PENH DRIVE - LIVE</b><span id="st">connecting...</span></header>
<div id="wrap"><img id="v" src="/stream.mjpg" alt="live game stream"><br><small>MJPEG stream: /stream.mjpg &nbsp;|&nbsp; snapshot: /frame.jpg &nbsp;|&nbsp; telemetry: /api/status</small></div>
<script>
const img=document.getElementById('v'), st=document.getElementById('st');
let fallback=false;
img.onerror=function(){ if(!fallback){ fallback=true; setInterval(function(){ img.src='/frame.jpg?t='+Date.now(); }, 500); } };
async function tick(){
  try{
    const r=await fetch('/api/status',{cache:'no-store'}); const j=await r.json();
    st.textContent='pos '+j.x.toFixed(0)+','+j.z.toFixed(0)+'  heading '+j.heading.toFixed(0)+'deg  speed '+(j.speed*3.6).toFixed(0)+' km/h  '+(j.onFoot?'on foot':'driving')+'  time '+j.timeOfDay.toFixed(1)+'h  fps '+j.fps+'  frame '+j.frame;
  }catch(e){ st.textContent='waiting for game...'; }
  setTimeout(tick, 1000);
}
tick();
</script></body></html>"""
}
