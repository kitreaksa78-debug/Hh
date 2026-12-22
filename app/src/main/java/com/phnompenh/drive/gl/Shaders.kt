package com.phnompenh.drive.gl

import android.opengl.GLES30
import android.util.Log

internal object Shaders {
    private const val TAG = "PPDriveShaders"

    const val TEX_VS = """#version 300 es
in vec3 aPos; in vec2 aUV; in vec3 aTint;
uniform mat4 uMVP;
uniform mat4 uLightVP;
out vec2 vUV; out vec3 vTint; out vec3 vWorld; out vec4 vShadowCoord;
void main() {
  vUV = aUV;
  vTint = aTint;
  vWorld = aPos;
  vShadowCoord = uLightVP * vec4(aPos, 1.0);
  gl_Position = uMVP * vec4(aPos, 1.0);
}"""

    const val TEX_FS = """#version 300 es
precision highp float;
in vec2 vUV; in vec3 vTint; in vec3 vWorld; in vec4 vShadowCoord;
uniform sampler2D uTex;
uniform sampler2D uShadowTex;
uniform sampler2D uAsphaltTex;
uniform sampler2D uAsphaltNorm;
uniform sampler2D uSurfTex;
uniform sampler2D uBuildingPbrTex;
uniform vec3 uCam; uniform vec3 uFogColor; uniform float uFog;
uniform float uAlphaTest;
uniform vec3 uDayColor;
uniform float uNight;
uniform vec2 uShadowParams;
out vec4 o;
float sampleBilinearDepth(vec2 uv, float refZ, float invTex, float texSize) {
  vec2 texPos = uv * texSize - 0.5;
  vec2 f = fract(texPos);
  vec2 base = (floor(texPos) + 0.5) * invTex;
  float s00 = (refZ <= texture(uShadowTex, base).r) ? 1.0 : 0.0;
  float s10 = (refZ <= texture(uShadowTex, base + vec2(invTex, 0.0)).r) ? 1.0 : 0.0;
  float s01 = (refZ <= texture(uShadowTex, base + vec2(0.0, invTex)).r) ? 1.0 : 0.0;
  float s11 = (refZ <= texture(uShadowTex, base + vec2(invTex, invTex)).r) ? 1.0 : 0.0;
  return mix(mix(s00, s10, f.x), mix(s01, s11, f.x), f.y);
}
float sampleTexShadow(vec4 sc) {
  if (uShadowParams.x < 0.5) return 1.0;
  vec3 proj = sc.xyz / sc.w;
  proj = proj * 0.5 + 0.5;
  if (proj.x < 0.01 || proj.x > 0.99 || proj.y < 0.01 || proj.y > 0.99 || proj.z > 1.0)
    return 1.0;
  float invTex = max(uShadowParams.y, 1.0 / 2048.0);
  float texSize = 1.0 / invTex;
  float refZ = proj.z - 0.00055;
  // Two diagonal bilinear taps: 8 depth reads instead of 36 for smoother frame time.
  float sh = 0.5 * (
    sampleBilinearDepth(proj.xy + vec2(-0.55, -0.55) * invTex, refZ, invTex, texSize) +
    sampleBilinearDepth(proj.xy + vec2(0.55, 0.55) * invTex, refZ, invTex, texSize)
  );
  return mix(0.26, 1.0, sh);
}
void main() {
  vec3 dpdx = dFdx(vWorld);
  vec3 dpdy = dFdy(vWorld);
  vec3 N = cross(dpdx, dpdy);
  float nLen = length(N);
  N = (nLen > 1e-6) ? (N / nLen) : vec3(0.0, 1.0, 0.0);
  if (N.y < 0.0 && vWorld.y < 0.3) N = -N;
  vec3 L = normalize(vec3(0.44, 0.62, 0.35));
  vec3 V = normalize(uCam - vWorld);

  vec3 c;
  float flatAlpha = 1.0;
  float winMask = 0.0;
  float wallRough = 0.72;
  bool isRoadSurface = false;
  if (vUV.x < 0.0) {
    c = vTint;
    flatAlpha = clamp(-vUV.y, 0.0, 1.0);
    if (flatAlpha > 0.98 && vWorld.y < 0.12 && vTint.r < 0.34 && vTint.b < 0.36) {
      isRoadSurface = true;
      vec3 aspNear = texture(uAsphaltTex, vWorld.xz * 0.38).rgb;
      vec3 aspFar = texture(uAsphaltTex, vWorld.xz * 0.11).rgb;
      vec3 aspMacro = texture(uSurfTex, vWorld.xz * 0.045).rgb;
      vec3 kitAsp = mix(aspNear, aspFar, 0.38);
      float wear = 0.92 + 0.11 * aspMacro.g + 0.04 * sin(vWorld.x * 0.11 + vWorld.z * 0.09);
      vec3 tintedAsp = mix(kitAsp * 0.72, kitAsp * (c * 3.1 + vec3(0.18)), 0.38);
      c = tintedAsp * wear;
    } else if (flatAlpha > 0.98 && vWorld.y >= 0.04 && vWorld.y < 0.35) {
      if (abs(N.y) > 0.72 && (vWorld.y >= 0.14 || vTint.r >= 0.34)) {
        // Staggered running-bond stone/brick pavers for sidewalks & riverfront promenade
        vec2 pCoord = vWorld.xz * 2.6;
        float row = floor(pCoord.y);
        pCoord.x += mod(row, 2.0) * 0.5;
        vec2 pv = fract(pCoord);
        vec2 pid = floor(pCoord);
        float seam = smoothstep(0.0, 0.065, pv.x) * smoothstep(0.0, 0.065, pv.y);
        float tone = fract(sin(dot(pid, vec2(12.9898, 78.233))) * 43758.5453);
        vec3 stoneTex = texture(uSurfTex, vWorld.xz * 0.55).rgb;
        c *= mix(0.70, 1.0, seam) * mix(0.90, 1.08, tone) * mix(0.92, 1.08, stoneTex.g);
        vec3 pNm = texture(uAsphaltNorm, vWorld.xz * 0.45).xyz * 2.0 - 1.0;
        N = normalize(N + vec3(pNm.x * 0.12, 0.0, pNm.y * 0.12));
      } else if (abs(N.y) <= 0.72) {
        // Vertical granite curbstone joints & subtle asphalt-edge contact shadow
        float joint = smoothstep(0.0, 0.045, fract((vWorld.x + vWorld.z) * 0.95));
        float curbAO = smoothstep(0.04, 0.14, vWorld.y);
        vec3 stoneTex = texture(uSurfTex, vec2(vWorld.x + vWorld.z, vWorld.y) * 0.6).rgb;
        c *= mix(0.68, 1.0, joint) * mix(0.78, 1.0, curbAO) * mix(0.90, 1.06, stoneTex.r);
      }
    }
  } else {
    vec4 t = texture(uTex, vUV);
    if (t.a < uAlphaTest) discard;
    if (vUV.y > 0.3333) {
      // Photo facade bay (middle & bottom atlas rows): the tile already shows wall, frames, glazing and doors.
      // Alpha marks the glass so it still gets sky reflection and night window glow.
      vec3 photoCol = t.rgb * vTint * 1.0;
      vec3 photoGlass = mix(photoCol, vec3(0.05, 0.09, 0.14), 0.30);
      c = mix(photoCol, photoGlass, smoothstep(0.30, 0.80, t.a) * 0.65);
      winMask = t.a * 0.62;
    } else {
      vec3 wallCol = mix(t.rgb * vTint, vTint * 0.94 + vec3(0.06), 0.22);
      vec3 glassCol = mix(vec3(0.03, 0.06, 0.11), t.rgb * mix(vec3(1.0), vTint, 0.12), 0.36);
      winMask = t.a;
      float frameEdge = smoothstep(0.14, 0.24, winMask) * (1.0 - smoothstep(0.28, 0.42, winMask));
      c = mix(wallCol, glassCol, smoothstep(0.24, 0.74, winMask));
      c = mix(c, mix(vec3(0.92, 0.94, 0.97), vTint * 1.10, 0.25), frameEdge * 0.72);
    }
  }

  if (!isRoadSurface && vUV.x >= 0.0) {
    if (vUV.y <= 0.3333) {
    vec2 detailCoord = (abs(N.y) > 0.60) ? vWorld.xz * 0.28 : vec2(vWorld.x + vWorld.z, vWorld.y) * 0.30;
    vec3 surf = texture(uSurfTex, detailCoord + vUV * 1.8).rgb;
    vec3 macroSurf = texture(uSurfTex, vWorld.xz * 0.042 + vec2(vWorld.y * 0.06)).rgb;
    wallRough = mix(0.32, 0.72, surf.r) * (1.0 - winMask * 0.85);
    c *= mix(0.96, 1.04, surf.g) * mix(vec3(0.97), vec3(1.04), macroSurf);

    // Real CC0 PBR Building Material Atlas (Plaster, Brick, Concrete, Roof Tiles)
    if (vWorld.y > 0.35) {
      vec2 qOff = vec2(0.0, 0.0);
      float pbrBlend = 0.0;
      vec2 pbrCoord = detailCoord;
      if (abs(N.y) > 0.22 && abs(N.y) < 0.96 && vWorld.y > 2.4) {
        // Sloped / pitched Khmer roofs -> Roof Tiles quadrant (0.5, 0.5)
        qOff = vec2(0.5, 0.5);
        pbrCoord = vWorld.xz * 0.34;
        pbrBlend = 0.74;
      } else if (abs(N.y) >= 0.96 && vWorld.y > 2.4) {
        // Flat rooftop concrete slab -> Concrete quadrant (0.0, 0.5)
        qOff = vec2(0.0, 0.5);
        pbrCoord = vWorld.xz * 0.24;
        pbrBlend = 0.66;
      } else if (abs(N.y) <= 0.60) {
        // Building walls: choose Plaster (0,0), Brick (0.5,0), or Concrete (0,0.5)
        float wallOnlyMat = 1.0 - smoothstep(0.20, 0.45, winMask);
        float matPick = fract(sin(dot(floor(vTint * 19.0), vec3(12.9898, 78.233, 37.719))) * 43758.5453);
        qOff = (matPick < 0.48) ? vec2(0.0, 0.0) : ((matPick < 0.78) ? vec2(0.5, 0.0) : vec2(0.0, 0.5));
        pbrCoord = vec2(vWorld.x + vWorld.z, vWorld.y) * 0.28;
        pbrBlend = 0.64 * wallOnlyMat;
      }
      if (pbrBlend > 0.01) {
        vec2 qUV = qOff + 0.015 + fract(pbrCoord) * 0.47;
        vec3 pbrTexCol = texture(uBuildingPbrTex, qUV).rgb;
        float pbrLum = dot(pbrTexCol, vec3(0.299, 0.587, 0.114));
        vec3 pbrMod = pbrTexCol * mix(1.12, 1.32, clamp(1.0 - pbrLum, 0.0, 1.0));
        c = mix(c, c * pbrMod, pbrBlend);
        wallRough = mix(wallRough, clamp(1.15 - pbrLum * 0.75, 0.28, 0.92), pbrBlend);
      }
    }

    // Architectural floor trim bands, under-ledge AO, and vertical pilasters on building walls
    if (abs(N.y) <= 0.60 && vWorld.y > 0.35) {
      float fy = fract(vWorld.y / 3.4);
      float slabBand = max(1.0 - smoothstep(0.05, 0.10, fy), smoothstep(0.91, 0.96, fy));
      float underLedgeAO = mix(0.84, 1.0, smoothstep(0.74, 0.91, fy));
      float colU = abs(fract((vWorld.x + vWorld.z) / 5.2) - 0.5);
      float pilaster = 1.0 - smoothstep(0.43, 0.465, colU);
      float pilasterShadow = smoothstep(0.39, 0.43, colU) * (1.0 - pilaster);
      vec3 trimCol = mix(vec3(0.91, 0.93, 0.96), vTint * 1.12, 0.22);
      float wallOnly = 1.0 - smoothstep(0.22, 0.45, winMask);
      c = mix(c, trimCol, slabBand * 0.72 * wallOnly);
      c = mix(c, trimCol, pilaster * 0.48 * wallOnly);
      c *= mix(1.0, underLedgeAO, wallOnly) * (1.0 - pilasterShadow * 0.10 * wallOnly);
    }
    }
  }

  if (isRoadSurface) {
    vec4 nm = texture(uAsphaltNorm, vWorld.xz * 0.16);
    vec3 aspN = normalize(vec3((nm.x * 2.0 - 1.0) * 0.38, 1.0, (nm.y * 2.0 - 1.0) * 0.38));
    N = normalize(mix(N, aspN, 0.75));
    wallRough = clamp(nm.a, 0.22, 0.92);
  } else if (vUV.x >= 0.0) {
    vec2 bNormUV = (abs(N.y) > 0.60) ? vWorld.xz * 0.42 : vec2(vWorld.x + vWorld.z, vWorld.y) * 0.38;
    vec3 wNm = texture(uAsphaltNorm, bNormUV).xyz * 2.0 - 1.0;
    float normStrength = (abs(N.y) > 0.60) ? 0.14 : 0.035;
    N = normalize(N + vec3(wNm.x * normStrength, wNm.y * normStrength * 0.7, wNm.x * normStrength) * wallRough);
  }

  float NdotL = max(dot(N, L), 0.0);
  float sh = mix(1.0, sampleTexShadow(vShadowCoord), 1.0 - uNight * 0.85);

  vec3 skyAmb = mix(vec3(0.36, 0.52, 0.76), vec3(0.06, 0.08, 0.14), uNight);
  vec3 sunLight = uDayColor * (0.46 + 0.96 * NdotL) * sh;
  float baseAO = (vUV.x >= 0.0) ? mix(0.55, 1.0, smoothstep(0.0, 2.2, vWorld.y)) : 1.0;
  c = c * (sunLight + skyAmb * 0.34) * baseAO;

  vec3 H = normalize(V + L);
  if (isRoadSurface) {
    float spec = pow(max(dot(N, H), 0.0), mix(22.0, 62.0, 1.0 - wallRough)) * (1.0 - uNight) * sh;
    float fres = pow(1.0 - max(dot(N, V), 0.0), 3.8) * 0.11 * (1.0 - uNight);
    c += uDayColor * spec * 0.30 + mix(vec3(0.55, 0.65, 0.78), vec3(0.06, 0.08, 0.12), uNight) * fres;
  } else if (winMask > 0.20) {
    float fresnel = pow(1.0 - max(dot(N, V), 0.0), 3.0);
    float winSpec = pow(max(dot(N, H), 0.0), 96.0) * sh;
    vec3 skyRefl = mix(vec3(0.56, 0.82, 1.00), vec3(0.10, 0.15, 0.26), uNight);
    c += (skyRefl * fresnel * 0.78 + uDayColor * winSpec * 0.68) * winMask;
  }

  float lampGrid = smoothstep(0.65, 1.0, sin(vWorld.x * 0.22) * sin(vWorld.z * 0.22));
  c += vec3(0.95, 0.72, 0.36) * lampGrid * uNight * 0.16 * (1.0 - step(2.5, vWorld.y));
  float roomSeed = fract(sin(dot(floor(vec2((vWorld.x + vWorld.z) * 0.32, vWorld.y * 0.30)), vec2(12.9898, 78.233))) * 43758.5453);
  float litWeight = (vWorld.y < 3.6) ? step(0.22, roomSeed) : step(0.44, roomSeed);
  vec3 roomGlow = mix(vec3(1.0, 0.78, 0.44), vec3(0.82, 0.90, 1.0), step(0.80, roomSeed));
  c += roomGlow * winMask * litWeight * uNight * 0.82;
  float d = length(uCam - vWorld);
  float fog = 1.0 - exp(-pow(d * uFog, 2.0));
  c = mix(c, uFogColor, clamp(fog, 0.0, 1.0));
  float tLum = dot(c, vec3(0.299, 0.587, 0.114));
  c = max(mix(vec3(tLum), c, 1.15), vec3(0.0));
  c = (c * (2.51 * c + 0.03)) / (c * (2.43 * c + 0.59) + 0.14);
  o = vec4(pow(max(c, vec3(0.0)), vec3(1.0 / 2.2)), flatAlpha);
}"""

    const val GROUND_VS = """#version 300 es
in vec4 aPos;
uniform mat4 uMVP;
out vec3 vWorld;
out float vLand;
void main() {
  vWorld = aPos.xyz;
  vLand = aPos.w;
  gl_Position = uMVP * vec4(aPos.xyz, 1.0);
}"""

    const val GROUND_FS = """#version 300 es
precision highp float;
in vec3 vWorld;
in float vLand;
uniform vec3 uCam; uniform vec3 uFogColor; uniform float uFog;
uniform sampler2D uGrassTex;
uniform sampler2D uSentTex;   // Sentinel-2 land cover baked at build time: R vegetation, G built-up, B brightness
uniform vec4 uSentRect;       // minX, minZ, 1/width, 1/height (world metres)
uniform float uHasSent;
out vec4 o;
float hash(vec2 p) { return fract(sin(dot(p, vec2(41.3, 289.1))) * 8734.53); }
float noise(vec2 p) {
  vec2 i = floor(p), f = fract(p);
  vec2 u = f * f * (3.0 - 2.0 * f);
  return mix(mix(hash(i), hash(i + vec2(1, 0)), u.x),
             mix(hash(i + vec2(0, 1)), hash(i + vec2(1, 1)), u.x), u.y);
}
void main() {
  vec2 p = vWorld.xz;
  float macro = noise(p * 0.055);
  float patchN = noise(p * 0.13) * 0.52 + noise(p * 0.58) * 0.32 + noise(p * 2.6) * 0.16;
  float grain = noise(p * 12.5);
  float grit = noise(p * 36.0);

  // Real land cover from ESA Sentinel-2 (10 m): where it is green, built-up or bare in reality
  float satW = 0.0;
  vec3 lc = vec3(0.0);
  if (uHasSent > 0.5) {
    vec2 suv = (p - uSentRect.xy) * uSentRect.zw;
    vec2 edge = smoothstep(vec2(0.0), vec2(0.015), suv) * (1.0 - smoothstep(vec2(0.985), vec2(1.0), suv));
    satW = edge.x * edge.y;
    lc = texture(uSentTex, clamp(suv, 0.0, 1.0)).rgb;
  }

  // Photorealistic sun-baked sandy-loam earth & dusty shoulder dirt
  vec3 richSoil = vec3(0.195, 0.155, 0.105);
  vec3 dryEarth = vec3(0.365, 0.305, 0.215);
  vec3 dustySand = vec3(0.425, 0.365, 0.265);
  vec3 soil = mix(richSoil, dryEarth, smoothstep(0.22, 0.76, macro * 0.62 + noise(p * 0.34) * 0.38));
  soil = mix(soil, dustySand, smoothstep(0.64, 0.92, grit) * 0.36);
  soil *= 0.76 + 0.28 * grain + 0.14 * grit;

  // Photorealistic olive-green meadow grass & dry golden turf blades
  vec3 grassNear = texture(uGrassTex, p * 0.58).rgb;
  vec3 grassMacro = texture(uGrassTex, p * 0.13).rgb;
  vec3 texGrass = mix(grassNear, grassMacro, 0.40);
  vec3 lushGrass = vec3(0.13, 0.34, 0.08);
  vec3 sunGrass = vec3(0.25, 0.47, 0.11);
  vec3 dryBlade = vec3(0.36, 0.45, 0.15);
  vec3 grassTint = mix(lushGrass, sunGrass, smoothstep(0.22, 0.78, macro));
  grassTint = mix(grassTint, dryBlade, smoothstep(0.55, 0.88, noise(p * 0.19)) * 0.36);
  vec3 grassCol = mix(texGrass * vec3(0.82, 1.04, 0.68), grassTint, 0.56);
  grassCol *= 0.78 + 0.26 * grain + 0.12 * grit;

  float grassMask = smoothstep(0.32, 0.62, patchN + (grain - 0.5) * 0.22);
  float satGrass = smoothstep(0.30, 0.62, lc.r + (grain - 0.5) * 0.18 + (patchN - 0.45) * 0.20);
  grassMask = mix(grassMask, satGrass, satW * 0.85);
  vec3 col = mix(soil, grassCol, grassMask);
  // Crisp Cities:Skylines-style urban concrete/stone plazas in the city core (parks stay green)
  float cityCore = 1.0 - smoothstep(1100.0, 2100.0, length(vWorld.xz));
  float parkPocket = smoothstep(0.34, 0.56, patchN);
  float urbanMask = cityCore * (1.0 - parkPocket);
  float satUrban = smoothstep(0.30, 0.70, lc.g) * (1.0 - smoothstep(0.35, 0.75, lc.r));
  urbanMask = mix(urbanMask, satUrban, satW * 0.80);
  vec2 tileUV = fract(vWorld.xz * 0.45);
  float tileSeam = smoothstep(0.0, 0.04, tileUV.x) * smoothstep(0.0, 0.04, tileUV.y);
  vec3 urbanConc = vec3(0.30, 0.31, 0.33) * (0.88 + 0.16 * grain + 0.08 * grit) * mix(0.84, 1.0, tileSeam);
  col = mix(col, urbanConc, urbanMask * mix(0.35, 0.55, satW));
  col *= mix(1.0, 0.78 + 0.44 * lc.b, satW * 0.5);
  // Golden sandy beach & wet shoreline sand (GTA V style coast + riverfront)
  float coastMask = smoothstep(0.04, -0.08, vWorld.y + (macro - 0.5) * 0.06);
  float riverBeach = 1.0 - smoothstep(0.14, 0.72, vLand + (macro - 0.5) * 0.16);
  float beachMask = max(coastMask, riverBeach);
  float wetMask = smoothstep(-0.18, -0.45, vWorld.y);
  vec3 drySand = vec3(0.79, 0.69, 0.48) * (0.88 + 0.18 * grain + 0.10 * grit);
  vec3 wetSand = vec3(0.45, 0.38, 0.25) * (0.86 + 0.18 * grain);
  vec3 beachSand = mix(drySand, wetSand, wetMask);
  col = mix(col, beachSand, clamp(beachMask, 0.0, 1.0));

  // Close-range micro-relief sun shading (3D turf blades & dirt clods)
  float d = length(uCam - vWorld);
  float reliefFade = 1.0 - smoothstep(28.0, 110.0, d);
  if (reliefFade > 0.01) {
    float h0 = grain * 0.55 + grassMask * 0.45;
    float hx = noise((p + vec2(0.06, 0.0)) * 12.5) * 0.55 + grassMask * 0.45;
    float hz = noise((p + vec2(0.0, 0.06)) * 12.5) * 0.55 + grassMask * 0.45;
    vec3 gN = normalize(vec3((h0 - hx) * 1.85, 1.0, (h0 - hz) * 1.85));
    vec3 sunL = normalize(vec3(0.44, 0.62, 0.35));
    float lit = 0.72 + 0.44 * max(dot(gN, sunL), 0.0);
    col *= mix(1.0, lit, reliefFade);
  }

  float fog = 1.0 - exp(-pow(d * uFog, 2.0));
  col = mix(col, uFogColor, clamp(fog, 0.0, 1.0));
  float gLum = dot(col, vec3(0.299, 0.587, 0.114));
  col = max(mix(vec3(gLum), col, 1.16), vec3(0.0));
  col = (col * (2.51 * col + 0.03)) / (col * (2.43 * col + 0.59) + 0.14);
  o = vec4(pow(col, vec3(1.0 / 2.2)), 1.0);
}"""

    const val WATER_VS = """#version 300 es
in vec3 aPos;
uniform mat4 uMVP;
out vec3 vWorld;
void main() {
  vWorld = aPos;
  gl_Position = uMVP * vec4(aPos, 1.0);
}"""

    const val WATER_FS = """#version 300 es
precision highp float;
in vec3 vWorld;
uniform vec3 uCam; uniform vec3 uFogColor; uniform float uFog; uniform float uTime;
uniform vec4 uPlayer;
uniform vec3 uSun;
out vec4 o;

float wHash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }
float wNoise(vec2 p) {
  vec2 i = floor(p), f = fract(p);
  vec2 u = f * f * (3.0 - 2.0 * f);
  return mix(mix(wHash(i), wHash(i + vec2(1.0, 0.0)), u.x),
             mix(wHash(i + vec2(0.0, 1.0)), wHash(i + vec2(1.0, 1.0)), u.x), u.y);
}
float wFbm(vec2 p) {
  float v = 0.0, a = 0.5;
  for (int i = 0; i < 2; i++) { v += a * wNoise(p); p *= 2.03; a *= 0.5; }
  return v;
}

vec3 wave(vec2 p, vec2 dir, float f, float h, float sp) {
  vec2 d = normalize(dir);
  float ph = dot(p, d) * f + uTime * sp;
  return vec3(d * (cos(ph) * f * h), sin(ph) * h);
}

void main() {
  vec2 p = vWorld.xz;
  float dist = length(uCam - vWorld);

  vec3 w = wave(p, vec2( 0.92,  0.38), 0.28, 0.14, 1.10)
         + wave(p, vec2(-0.45,  0.89), 0.56, 0.075, 1.45)
         + wave(p, vec2( 0.72, -0.69), 1.15, 0.036, 1.95)
         + wave(p, vec2(-0.88, -0.47), 2.10, 0.018, 2.55);

  float microFade = exp(-dist * 0.014);
  vec2 microN = vec2(
    wFbm(p * 1.15 + vec2(uTime * 0.35, -uTime * 0.22)) - 0.5,
    wFbm(p * 1.25 + vec2(-uTime * 0.28, uTime * 0.31) + 7.3) - 0.5
  ) * 0.28 * microFade;

  vec2 g = w.xy + microN;

  vec2 dp = p - uPlayer.xy;
  float rDist = length(dp);
  float foam = 0.0;
  if (rDist < 28.0 && (uPlayer.w > 0.5 || rDist < 12.0)) {
    float spd = clamp(abs(uPlayer.z) * 0.18 + uPlayer.w * 0.65, 0.15, 1.8);
    float ringEnv = exp(-rDist * 0.16) * spd;
    float ringWave = sin(rDist * 2.8 - uTime * 7.5);
    vec2 rDir = (rDist > 0.05) ? (dp / rDist) : vec2(0.0, 1.0);
    g += rDir * ringWave * 0.34 * ringEnv;
    float froth = wNoise(p * 2.4 + vec2(uTime * 0.9, -uTime * 0.7));
    foam += smoothstep(0.35, 0.85, (1.0 - smoothstep(0.5, 5.5 + spd * 2.5, rDist)) + froth * 0.35) * clamp(spd, 0.3, 1.0);
  }

  float crestNoise = wNoise(p * 0.85 - vec2(uTime * 0.25, uTime * 0.18));
  foam += smoothstep(0.14, 0.24, w.z) * smoothstep(0.48, 0.78, crestNoise) * 0.38;
  foam = clamp(foam, 0.0, 0.95);

  vec3 N = normalize(vec3(-g.x, 1.0, -g.y));
  vec3 V = normalize(uCam - vWorld);
  vec3 R = reflect(-V, N);
  R.y = max(R.y, 0.02);

  float NdotV = max(dot(N, V), 0.0);
  float F = 0.03 + 0.97 * pow(1.0 - NdotV, 5.0);
  float day = clamp(dot(uFogColor, vec3(0.333)) * 1.65, 0.08, 1.0);

  vec3 skyGrad = mix(uFogColor, vec3(0.14, 0.36, 0.68) * day, clamp(R.y * 1.5, 0.0, 1.0));
  vec2 cloudUV = R.xz / (R.y + 0.18) * 0.45 + vec2(uTime * 0.012, uTime * 0.006);
  float clouds = smoothstep(0.48, 0.80, wFbm(cloudUV));
  vec3 skyRefl = mix(skyGrad, vec3(0.95, 0.97, 1.0) * day, clouds * 0.55 * (1.0 - R.y * 0.4));

  vec3 L = normalize(vec3(uSun.x, max(uSun.y, 0.12), uSun.z));
  float sss = pow(max(dot(V, -L + N * 0.45), 0.0), 3.0) * clamp(w.z * 3.5 + 0.4, 0.0, 1.0);
  vec3 deepWater = vec3(0.04, 0.44, 0.64) * day;
  vec3 shallowScatter = vec3(0.15, 0.78, 0.84) * day;
  vec3 body = mix(deepWater, shallowScatter, clamp(sss * 0.72 + 0.36, 0.0, 1.0));

  float turb = wFbm(p * 0.035 + vec2(uTime * 0.015, 0.0));
  body = mix(body, vec3(0.08, 0.42, 0.54) * day, turb * 0.28);
  vec3 col = mix(body, skyRefl, F);

  vec3 H = normalize(V + L);
  float specBroad = pow(max(dot(N, H), 0.0), 96.0) * 0.65;
  float specGlint = pow(max(dot(R, L), 0.0), 420.0) * 4.2;
  col += vec3(1.0, 0.94, 0.78) * (specBroad + specGlint) * day;

  vec3 foamCol = vec3(0.90, 0.95, 0.98) * day;
  col = mix(col, foamCol, foam);

  float fog = 1.0 - exp(-pow(dist * uFog, 2.0));
  col = mix(col, uFogColor, clamp(fog, 0.0, 1.0));
  float pLum = dot(col, vec3(0.299, 0.587, 0.114));
  col = max(mix(vec3(pLum), col, 1.15), vec3(0.0));
  col = (col * (2.51 * col + 0.03)) / (col * (2.43 * col + 0.59) + 0.14);
  float alpha = mix(0.84, 0.98, clamp(F + foam, 0.0, 1.0));
  o = vec4(pow(max(col, vec3(0.0)), vec3(1.0 / 2.2)), alpha);
}"""

    const val HUD_VS = """#version 300 es
precision highp float;
in vec2 aPos; in vec4 aCol;
uniform mat4 uMVP;
out vec4 vCol;
out vec2 vNdc;
void main() {
  vCol = aCol;
  gl_Position = uMVP * vec4(aPos, 0.0, 1.0);
  vNdc = gl_Position.xy / gl_Position.w;
}"""

    const val HUD_FS = """#version 300 es
precision highp float;
in vec4 vCol;
in vec2 vNdc;
uniform vec4 uClip;
out vec4 o;
void main() {
  vec4 col = vCol;
  if (uClip.z > 0.0) {
    vec2 d = (vNdc - uClip.xy) / uClip.zw;
    float r2 = dot(d, d);
    if (r2 > 1.0) discard;
    col.a *= 1.0 - smoothstep(0.96, 1.0, r2);
  }
  o = col;
}"""

    const val SKY_VS = """#version 300 es
in vec2 aPos; out vec2 vUV;
void main() { vUV = aPos * 0.5 + 0.5; gl_Position = vec4(aPos, 0.9999, 1.0); }"""

    const val SKY_FS = """#version 300 es
precision highp float;
in vec2 vUV;
uniform vec3 uSunDir;
uniform float uAspect;
uniform float uNight;
uniform float uTime;
uniform vec3 uCamFwd;
uniform vec3 uCamRight;
uniform vec3 uCamUp;
uniform float uTanHalfFov;
uniform vec3 uFogColor;
uniform sampler2D uSkyTex;
uniform float uHasSkyTex;
out vec4 o;
// sin-free hash: stable on mobile GPUs (the old sin() hash breaks into blocks/streaks on some of them)
float hash(vec2 p) {
  vec3 p3 = fract(vec3(p.xyx) * 0.1031);
  p3 += dot(p3, p3.yzx + 33.33);
  return fract((p3.x + p3.y) * p3.z);
}
float noise(vec2 p) {
  vec2 i = floor(p), f = fract(p);
  vec2 u = f * f * (3.0 - 2.0 * f);
  return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), u.x),
             mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), u.x), u.y);
}
float fbm(vec2 p) {
  float v = 0.0, a = 0.5;
  for (int i = 0; i < 4; i++) { v += a * noise(p); p = p * 2.03 + vec2(17.1, 9.7); a *= 0.5; }
  return v;
}
void main() {
  vec2 ndc = vUV * 2.0 - 1.0;
  vec3 ray = normalize(uCamFwd + uCamRight * (ndc.x * uAspect * uTanHalfFov) + uCamUp * (ndc.y * uTanHalfFov));
  vec3 sunN = normalize(uSunDir);
  float elev = clamp(ray.y, 0.0, 1.0);

  // Fallback gradient (used only when the panorama texture failed to load)
  vec3 top = mix(vec3(0.05, 0.34, 0.78), vec3(0.02, 0.04, 0.11), uNight);
  vec3 hor = mix(vec3(0.48, 0.80, 0.97), vec3(0.08, 0.11, 0.21), uNight);
  vec3 col = mix(hor, top, pow(elev, 0.55));

  if (uHasSkyTex > 0.5) {
    // 360 equirectangular skybox from free_-_skybox_rooftops_futuristic_city.glb (4096x1152 upper dome)
    float yaw = atan(ray.z, ray.x + 1e-6);
    float uSky = fract(0.5 - yaw / 6.2831853);
    float vv = clamp((0.5 - asin(clamp(ray.y, -0.15, 1.0)) / 3.14159265) / 0.5625, 0.002, 0.998);
    vec3 pano = textureLod(uSkyTex, vec2(uSky, vv), 0.0).rgb;
    vec3 panoLin = pow(max(pano, vec3(0.001)), vec3(2.2));
    col = mix(panoLin, panoLin * vec3(0.10, 0.14, 0.28), uNight * 0.92);
  }

  // Aerial haze: blend only the lowest horizon band into scene fog
  float haze = 1.0 - smoothstep(0.0, 0.07, ray.y);
  col = mix(col, uFogColor, haze * 0.35);

  // Soft drifting cumulus layer (visible at driving angles, bright sunlit white tops)
  vec2 cuv = ray.xz / max(0.11, ray.y + 0.09);
  vec2 wind = vec2(uTime * 0.018, uTime * 0.007);
  float base = fbm(cuv * 0.24 + wind);
  float det = fbm(cuv * 0.82 + wind * 1.6 + vec2(base * 0.75));
  float shape = base * 0.72 + det * 0.28;
  float cloudDensity = smoothstep(0.47, 0.63, shape);
  cloudDensity *= smoothstep(0.015, 0.09, ray.y);

  float sunAlign = max(dot(ray, sunN), 0.0);
  float shapeSun = fbm(cuv * 0.26 + wind + sunN.xz * 0.06) * 0.72 + det * 0.28;
  float lightAmt = clamp(0.66 + (shape - shapeSun) * 5.5, 0.0, 1.0);
  float thick = smoothstep(0.54, 0.80, shape);
  vec3 cloudShadowCol = mix(vec3(0.46, 0.54, 0.70), vec3(0.07, 0.09, 0.17), uNight);
  vec3 cloudLitCol = mix(vec3(1.18, 1.15, 1.10), vec3(0.22, 0.26, 0.38), uNight);
  vec3 cloudCol = mix(cloudShadowCol, cloudLitCol, clamp(lightAmt - thick * 0.26, 0.0, 1.0));
  cloudCol += vec3(1.0, 0.88, 0.68) * pow(sunAlign, 8.0) * 0.28 * (1.0 - uNight);
  col = mix(col, cloudCol, cloudDensity * 0.86);

  // Stars at night (visible in clear gaps)
  vec2 starCell = floor(vec2(atan(ray.z, ray.x + 1e-6) * 180.0, ray.y * 420.0));
  float star = step(0.9975, hash(starCell)) * uNight * smoothstep(0.08, 0.38, ray.y) * (1.0 - cloudDensity);
  col += vec3(star) * 0.95;

  // 3D Sun disc & atmospheric glow
  float sunCos = dot(ray, sunN);
  float sunAmt = 1.0 - uNight;
  float sunHalo = pow(max(sunCos, 0.0), 12.0) * 0.42 + pow(max(sunCos, 0.0), 96.0) * 0.65;
  col += vec3(1.0, 0.84, 0.56) * sunHalo * sunAmt;
  float sunDisc = smoothstep(0.9986, 0.9994, sunCos);
  col = mix(col, vec3(1.0, 0.97, 0.90), sunDisc * sunAmt * (1.0 - cloudDensity * 0.85));

  // 3D Moon disc at night
  vec3 moonDir = normalize(vec3(-0.42, 0.52, -0.35));
  float moonCos = dot(ray, moonDir);
  float moonDisc = smoothstep(0.9988, 0.9994, moonCos);
  col = mix(col, vec3(0.92, 0.95, 1.0), moonDisc * uNight * (1.0 - cloudDensity * 0.8));
  col += vec3(0.32, 0.38, 0.56) * pow(max(moonCos, 0.0), 48.0) * uNight * 0.45;

  col = (col * (2.51 * col + 0.03)) / (col * (2.43 * col + 0.59) + 0.14);
  o = vec4(pow(col, vec3(1.0 / 2.2)), 1.0);
}"""

    const val SHADOW_VS = """#version 300 es
in vec3 aPos;
uniform mat4 uMVP;
void main() {
  gl_Position = uMVP * vec4(aPos, 1.0);
}"""

    const val SHADOW_FS = """#version 300 es
precision mediump float;
out vec4 o;
void main() { o = vec4(1.0); }"""

    const val PBR_VS = """#version 300 es
in vec3 aPos;
in vec3 aNormal;
in vec2 aUV;
in vec3 aColor;
in vec4 aPbr;
uniform mat4 uMVP;
uniform mat4 uModel;
uniform mat4 uLightVP;
uniform float uWindTime;
uniform float uWindAmp;
out vec3 vWorld;
out vec3 vNormal;
out vec2 vUV;
out vec3 vColor;
out vec4 vPbr;
out vec4 vShadowCoord;
void main() {
  vec3 lp = aPos;
  if (uWindAmp > 0.001 && lp.y > 0.12) {
    float hFactor = clamp((lp.y - 0.12) * 0.45, 0.0, 1.5);
    float phase = uWindTime * 1.85 + lp.x * 0.70 + lp.z * 0.90 + uModel[3][0] * 0.21 + uModel[3][2] * 0.17;
    float gust = sin(phase) * 0.70 + sin(phase * 2.13 + 1.3) * 0.30;
    lp.x += gust * uWindAmp * hFactor;
    lp.z += cos(phase * 0.87) * uWindAmp * 0.65 * hFactor;
  }
  vec4 wp = uModel * vec4(lp, 1.0);
  vWorld = wp.xyz;
  vNormal = normalize(mat3(uModel) * aNormal);
  vUV = aUV;
  vColor = aColor;
  vPbr = aPbr;
  vShadowCoord = uLightVP * wp;
  gl_Position = uMVP * wp;
}"""

    const val PBR_FS = """#version 300 es
precision highp float;
in vec3 vWorld;
in vec3 vNormal;
in vec2 vUV;
in vec3 vColor;
in vec4 vPbr;
in vec4 vShadowCoord;
uniform vec3 uCam;
uniform vec3 uSunDir;
uniform vec3 uDayColor;
uniform vec3 uFogColor;
uniform float uFog;
uniform float uNight;
uniform vec3 uPaint;
uniform float uUsePaint;
uniform float uAlbedoMode;
uniform sampler2D uNormTex;
uniform sampler2D uSurfTex;
uniform sampler2D uShadowTex;
uniform sampler2D uAlbedoTex;
uniform sampler2D uGlbNormTex;
uniform sampler2D uGlbMrTex;
uniform vec2 uGlbMaps;
uniform vec2 uShadowParams;
out vec4 o;
float sampleBilinearPbr(vec2 uv, float refZ, float invTex, float texSize) {
  vec2 texPos = uv * texSize - 0.5;
  vec2 f = fract(texPos);
  vec2 base = (floor(texPos) + 0.5) * invTex;
  float s00 = (refZ <= texture(uShadowTex, base).r) ? 1.0 : 0.0;
  float s10 = (refZ <= texture(uShadowTex, base + vec2(invTex, 0.0)).r) ? 1.0 : 0.0;
  float s01 = (refZ <= texture(uShadowTex, base + vec2(0.0, invTex)).r) ? 1.0 : 0.0;
  float s11 = (refZ <= texture(uShadowTex, base + vec2(invTex, invTex)).r) ? 1.0 : 0.0;
  return mix(mix(s00, s10, f.x), mix(s01, s11, f.x), f.y);
}
float sampleShadow(vec4 sc, float NdotL) {
  if (uShadowParams.x < 0.5) return 1.0;
  vec3 proj = sc.xyz / sc.w;
  proj = proj * 0.5 + 0.5;
  if (proj.x < 0.01 || proj.x > 0.99 || proj.y < 0.01 || proj.y > 0.99 || proj.z > 1.0)
    return 1.0;
  float bias = max(0.00065 * (1.0 - NdotL), 0.00020);
  float invTex = max(uShadowParams.y, 1.0 / 2048.0);
  float texSize = 1.0 / invTex;
  float refZ = proj.z - bias;
  // Two diagonal bilinear taps: 8 depth reads instead of 36 for smoother frame time.
  float sh = 0.5 * (
    sampleBilinearPbr(proj.xy + vec2(-0.55, -0.55) * invTex, refZ, invTex, texSize) +
    sampleBilinearPbr(proj.xy + vec2(0.55, 0.55) * invTex, refZ, invTex, texSize)
  );
  return mix(0.26, 1.0, sh);
}
const float PI = 3.14159265;
float D_GGX(float NdotH, float r) {
  float a = r * r;
  float a2 = a * a;
  float d = NdotH * NdotH * (a2 - 1.0) + 1.0;
  return a2 / max(PI * d * d, 0.0001);
}
float G_Schlick(float NdotV, float r) {
  float k = (r + 1.0) * (r + 1.0) / 8.0;
  return NdotV / (NdotV * (1.0 - k) + k);
}
void main() {
  vec3 N = normalize(vNormal);
  vec2 detailUV = vWorld.xz * 0.25 + vUV;
  vec3 nMap = texture(uNormTex, detailUV).xyz * 2.0 - 1.0;
  vec3 surf = texture(uSurfTex, detailUV).rgb;

  float rough = clamp(vPbr.x * mix(0.85, 1.15, surf.r), 0.05, 1.0);
  float metal = clamp(vPbr.y, 0.0, 1.0);
  float ao = clamp(vPbr.z * mix(0.75, 1.0, surf.g), 0.1, 1.0);
  float emissive = vPbr.w;
  if (uAlbedoMode < 3.5) {
    N = normalize(N + vec3(nMap.x, 0.0, nMap.y) * (rough * 0.18));
  } else {
    if (uGlbMaps.y > 0.5) {
      vec4 mr = texture(uGlbMrTex, vUV);
      rough = clamp(vPbr.x * mr.g, 0.04, 1.0);
      metal = clamp(vPbr.y * mr.b, 0.0, 1.0);
      ao *= mix(0.65, 1.0, mr.r);
    }
    if (uGlbMaps.x > 0.5) {
      vec3 nm = texture(uGlbNormTex, vUV).xyz * 2.0 - 1.0;
      vec3 dp1 = dFdx(vWorld);
      vec3 dp2 = dFdy(vWorld);
      vec2 duv1 = dFdx(vUV);
      vec2 duv2 = dFdy(vUV);
      vec3 dp2perp = cross(dp2, N);
      vec3 dp1perp = cross(N, dp1);
      vec3 T = dp2perp * duv1.x + dp1perp * duv2.x;
      vec3 B = dp2perp * duv1.y + dp1perp * duv2.y;
      float invMax = inversesqrt(max(dot(T, T), dot(B, B)) + 1e-6);
      if (invMax < 1e3) {
        mat3 TBN = mat3(T * invMax, B * invMax, N);
        N = normalize(TBN * nm);
      }
    }
  }

  vec3 V = normalize(uCam - vWorld);
  vec3 L = normalize(uSunDir.y > 0.05 ? uSunDir : vec3(0.3, 0.7, 0.4));
  vec3 H = normalize(V + L);

  float NdotL = max(dot(N, L), 0.0);
  float NdotV = max(dot(N, V), 0.001);
  float NdotH = max(dot(N, H), 0.0);
  float VdotH = max(dot(V, H), 0.0);

  vec3 albedo = vColor;
  if (uAlbedoMode > 0.5 && uAlbedoMode < 1.5) {
    vec2 triUV = (abs(N.y) > 0.7) ? vWorld.xz * 0.28 : vec2(vWorld.x + vWorld.z, vWorld.y) * 0.28;
    vec3 st = texture(uAlbedoTex, triUV).rgb;
    float stLum = dot(st, vec3(0.299, 0.587, 0.114));
    float texWeight = step(0.22, rough) * (1.0 - step(0.60, metal));
    albedo *= mix(1.0, clamp(stLum * 1.40, 0.62, 1.24), 0.52 * texWeight);
    if (abs(N.y) < 0.55 && vWorld.y > 0.5) {
      if (rough < 0.20 && metal < 0.70) {
        // Glass skyscraper curtain-wall mullions + floor-by-floor spandrels & night office glow
        float fy = fract(vWorld.y / 3.6);
        float fx = fract((vWorld.x * abs(N.z) + vWorld.z * abs(N.x) + vWorld.x * 0.35 + vWorld.z * 0.35) / 2.2);
        float spandrel = 1.0 - smoothstep(0.14, 0.18, fy);
        float mullion = 1.0 - smoothstep(0.08, 0.12, min(fx, 1.0 - fx));
        float frameMask = max(spandrel, mullion);
        float cellSeed = fract(sin(dot(floor(vec2((vWorld.x + vWorld.z) / 2.2, vWorld.y / 3.6)), vec2(12.9898, 78.233))) * 43758.5453);
        vec3 paneCol = mix(albedo * vec3(0.86, 0.96, 1.12), vec3(0.22, 0.42, 0.64), 0.35) * (0.86 + 0.24 * cellSeed);
        vec3 frameCol = vec3(0.08, 0.10, 0.13);
        albedo = mix(paneCol, frameCol, frameMask);
        rough = mix(rough, 0.46, frameMask);
        metal = mix(metal, 0.62, frameMask);
        emissive = max(emissive, (1.0 - frameMask) * step(0.45, cellSeed) * uNight * 0.78);
      } else if (rough > 0.62 && metal < 0.15) {
        // Architectural stone/concrete facade courses on landmark podiums
        float fy = fract(vWorld.y / 3.8);
        float fx = fract((vWorld.x + vWorld.z) / 4.2);
        float joint = max(1.0 - smoothstep(0.03, 0.06, fy), 1.0 - smoothstep(0.03, 0.06, fx));
        albedo *= (1.0 - joint * 0.16);
      }
    }
  } else if (uAlbedoMode > 2.5) {
    vec4 texS = texture(uAlbedoTex, vUV);
    if (uAlbedoMode > 4.5 && texS.a < 0.35) discard;
    vec3 texCol = ((uAlbedoMode > 3.5) ? pow(texS.rgb, vec3(2.2)) : texS.rgb) * vColor;
    if (uUsePaint > 1.5) {
      float lum = dot(texCol, vec3(0.299, 0.587, 0.114));
      float sat = max(texCol.r, max(texCol.g, texCol.b)) - min(texCol.r, min(texCol.g, texCol.b));
      float neutral = 1.0 - smoothstep(0.06, 0.18, sat);
      float nonDark = smoothstep(0.06, 0.18, lum);
      float nonChrome = 1.0 - smoothstep(0.42, 0.65, metal);
      float nonGlass = (rough < 0.22 && lum < 0.32) ? 0.0 : 1.0;
      float mask = nonDark * neutral * nonChrome * nonGlass;
      albedo = mix(texCol, uPaint * (0.42 + 1.15 * lum), mask * 0.82);
      rough = mix(rough, 0.15, mask * 0.85);
      metal = mix(metal, 0.26, mask * 0.65);
    } else {
      albedo = texCol;
    }
  } else if (uAlbedoMode > 1.5 && vColor.g > vColor.r * 1.15 && vWorld.y > 2.2) {
    vec4 fol = texture(uAlbedoTex, vWorld.xz * 0.45 + vWorld.y * 0.35);
    if (fol.a < 0.32) discard;
    albedo = mix(albedo, fol.rgb * 1.15, 0.75);
  } else if (uUsePaint > 1.5) {
    float lum = dot(albedo, vec3(0.299, 0.587, 0.114));
    float sat = max(albedo.r, max(albedo.g, albedo.b)) - min(albedo.r, min(albedo.g, albedo.b));
    float neutral = 1.0 - smoothstep(0.06, 0.18, sat);
    float nonDark = smoothstep(0.10, 0.24, lum);
    float nonChrome = 1.0 - smoothstep(0.42, 0.65, metal);
    float nonGlass = (rough < 0.22 && lum < 0.32) ? 0.0 : 1.0;
    float mask = nonDark * neutral * nonChrome * nonGlass;
    albedo = mix(albedo, uPaint * (0.45 + 1.05 * lum), mask * 0.82);
    rough = mix(rough, 0.15, mask * 0.85);
    metal = mix(metal, 0.26, mask * 0.65);
  }
  if (uUsePaint > 0.5 && uUsePaint < 1.5 && metal > 0.10 && metal < 0.46 && rough < 0.22) {
    albedo = uPaint;
  }
  bool isVeh = (uUsePaint > 0.15 && uUsePaint < 0.45) || (uUsePaint > 1.5);
  float aLum = dot(albedo, vec3(0.299, 0.587, 0.114));
  float aSat = max(albedo.r, max(albedo.g, albedo.b)) - min(albedo.r, min(albedo.g, albedo.b));
  bool isCarGlass = isVeh && (
      (uAlbedoMode < 2.5 && rough < 0.14 && metal < 0.60 && aLum < 0.34) ||
      (uAlbedoMode >= 2.5 && rough < 0.52 && metal < 0.65 && aSat < 0.24 && aLum > 0.03 && aLum < 0.72 && albedo.b >= albedo.r * 0.94 && (abs(N.y) > 0.14 || (aLum > 0.12 && vWorld.y > 0.55)))
  );
  if (isCarGlass) {
    albedo = mix(albedo, vec3(0.015, 0.028, 0.048), 0.85);
    rough = 0.025;
    metal = 0.25;
  }

  vec3 F0 = mix(vec3(0.04), albedo, metal);
  vec3 F = F0 + (1.0 - F0) * pow(1.0 - VdotH, 5.0);
  float D = D_GGX(NdotH, rough);
  float G = G_Schlick(NdotV, rough) * G_Schlick(NdotL, rough);
  vec3 spec = (D * G * F) / max(4.0 * NdotV * NdotL, 0.001);
  vec3 kD = (vec3(1.0) - F) * (1.0 - metal);

  float shadow = mix(1.0, sampleShadow(vShadowCoord, NdotL), 1.0 - uNight * 0.85);
  vec3 sunRad = uDayColor * 2.85;
  vec3 Lo = (kD * albedo / PI + spec) * sunRad * NdotL * shadow;

  vec3 R = reflect(-V, N);
  vec3 skyCol = mix(vec3(0.20, 0.54, 0.98), vec3(0.05, 0.07, 0.14), uNight);
  vec3 horCol = mix(vec3(0.54, 0.80, 0.99), vec3(0.11, 0.14, 0.24), uNight);
  vec3 gndCol = vec3(0.17, 0.16, 0.15) * uDayColor;
  float horBand = exp(-abs(R.y) * 5.0);
  float cloudRefl = smoothstep(0.10, 0.68, R.y) * (0.5 + 0.5 * sin(R.x * 5.0 + R.z * 3.5));
  float cityBand = smoothstep(0.0, 0.04, R.y) * (1.0 - smoothstep(0.06, 0.18, R.y)) * (0.65 + 0.35 * sin(R.x * 14.0 + R.z * 11.0));
  vec3 envSharp = mix(gndCol, skyCol, smoothstep(-0.12, 0.60, R.y));
  envSharp = mix(envSharp, horCol, clamp(horBand * 0.62 + cloudRefl * 0.22 * (1.0 - uNight), 0.0, 1.0));
  envSharp = mix(envSharp, mix(vec3(0.22, 0.24, 0.28) * uDayColor, vec3(0.95, 0.72, 0.38) * 0.45, uNight), cityBand * 0.42);
  vec3 envDiff = mix(gndCol, skyCol, clamp(N.y * 0.5 + 0.5, 0.0, 1.0));
  vec3 env = mix(envSharp, envDiff, rough * rough * 0.78);
  float sunHalo = pow(max(dot(R, L), 0.0), mix(140.0, 16.0, rough)) * (1.0 - rough * 0.75);
  env += uDayColor * sunHalo * (isCarGlass ? 2.4 : 1.35) * shadow;
  bool isCarPaint = !isCarGlass && (rough < 0.25 && ((metal > 0.10 && metal < 0.48) || (uAlbedoMode > 3.5 && metal < 0.85)));
  float glassFresnel = isCarGlass ? (0.24 + 0.76 * pow(1.0 - NdotV, 2.8)) : 0.0;
  float clearcoat = isCarPaint ? (0.06 + 0.52 * pow(1.0 - NdotV, 4.5)) : 0.0;
  float coatSpec = isCarGlass ? (D_GGX(NdotH, 0.022) * 0.92 * NdotL * shadow)
                 : (isCarPaint ? (D_GGX(NdotH, 0.040) * 0.42 * NdotL * shadow) : 0.0);
  float wallContact = (abs(N.y) < 0.45 && vWorld.y > 0.02) ? mix(0.68, 1.0, smoothstep(0.0, 1.8, vWorld.y)) : 1.0;
  float glbGroundContact = (uAlbedoMode > 3.5 && vWorld.y < 0.45) ? mix(0.72, 1.0, smoothstep(0.0, 0.42, vWorld.y)) : 1.0;
  float aoFinal = ao * wallContact * glbGroundContact;
  vec3 envWeight = isCarGlass ? vec3(glassFresnel * 1.15) : (F * (1.0 - rough * 0.78) + vec3(clearcoat * 0.62));
  vec3 amb = (kD * albedo * mix(gndCol, skyCol, clamp(N.y * 0.5 + 0.5, 0.0, 1.0)) * 0.76
              + env * envWeight) * aoFinal + uDayColor * coatSpec;

  vec3 col = amb + Lo * 1.08 + albedo * emissive * (0.35 + 0.85 * uNight);
  bool isFoliage = !isVeh && (uAlbedoMode > 3.5 && metal < 0.15 && (albedo.g > albedo.r * 1.04 || uAlbedoMode > 4.5));
  if (isFoliage) {
    float sss = (0.35 + 0.65 * pow(max(dot(-V, L), 0.0), 2.2)) * (1.0 - uNight * 0.85);
    col += albedo * uDayColor * sss * 0.48;
  }
  if (uUsePaint < -0.5 && abs(N.y) < 0.45 && vWorld.y > 0.9) {
    vec2 wGrid = vec2((vWorld.x + vWorld.z) * 0.42, vWorld.y * 0.34);
    vec2 wCell = floor(wGrid);
    vec2 wFrac = fract(wGrid);
    float pane = smoothstep(0.16, 0.22, wFrac.x) * (1.0 - smoothstep(0.78, 0.84, wFrac.x))
               * smoothstep(0.20, 0.26, wFrac.y) * (1.0 - smoothstep(0.74, 0.80, wFrac.y));
    float roomSeed = fract(sin(dot(wCell, vec2(12.9898, 78.233))) * 43758.5453);
    float litWeight = (vWorld.y < 3.6) ? step(0.28, roomSeed) : step(0.42, roomSeed);
    float glassBoost = (rough < 0.38) ? 1.35 : 0.92;
    vec3 roomGlow = mix(vec3(1.0, 0.78, 0.44), vec3(0.84, 0.92, 1.0), step(0.76, roomSeed));
    if (uNight > 0.05) {
      col += roomGlow * pane * litWeight * glassBoost * uNight * 0.95;
    } else if (uAlbedoMode < 2.5) {
      col = mix(col, vec3(0.14, 0.24, 0.36) * uDayColor, pane * 0.65);
    }
  }

  float dist = length(uCam - vWorld);
  float fog = 1.0 - exp(-pow(dist * uFog, 2.0));
  col = mix(col, uFogColor, clamp(fog, 0.0, 1.0));
  float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
  col = max(vec3(0.0), mix(vec3(luma), col, 1.18));
  col = (col * (2.51 * col + 0.03)) / (col * (2.43 * col + 0.59) + 0.14);
  o = vec4(pow(max(col, vec3(0.0)), vec3(1.0 / 2.2)), 1.0);
}"""

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        val status = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            Log.e(TAG, "Shader compile error: $log")
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    fun linkStandardProgram(vs: String, fs: String): Int {
        val v = compileShader(GLES30.GL_VERTEX_SHADER, vs)
        val f = compileShader(GLES30.GL_FRAGMENT_SHADER, fs)
        if (v == 0 || f == 0) {
            if (v != 0) GLES30.glDeleteShader(v)
            if (f != 0) GLES30.glDeleteShader(f)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, v)
        GLES30.glAttachShader(prog, f)
        GLES30.glBindAttribLocation(prog, 0, "aPos")
        GLES30.glBindAttribLocation(prog, 1, "aUV")
        GLES30.glBindAttribLocation(prog, 2, "aTint")
        GLES30.glBindAttribLocation(prog, 3, "aCol")
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        if (status[0] == 0) {
            Log.e(TAG, "Program link error: ${GLES30.glGetProgramInfoLog(prog)}")
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    fun linkPbrProgram(): Int {
        val v = compileShader(GLES30.GL_VERTEX_SHADER, PBR_VS)
        val f = compileShader(GLES30.GL_FRAGMENT_SHADER, PBR_FS)
        if (v == 0 || f == 0) {
            if (v != 0) GLES30.glDeleteShader(v)
            if (f != 0) GLES30.glDeleteShader(f)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, v)
        GLES30.glAttachShader(prog, f)
        GLES30.glBindAttribLocation(prog, 0, "aPos")
        GLES30.glBindAttribLocation(prog, 1, "aNormal")
        GLES30.glBindAttribLocation(prog, 2, "aUV")
        GLES30.glBindAttribLocation(prog, 3, "aColor")
        GLES30.glBindAttribLocation(prog, 4, "aPbr")
        GLES30.glLinkProgram(prog)
        val status = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, status, 0)
        GLES30.glDeleteShader(v)
        GLES30.glDeleteShader(f)
        if (status[0] == 0) {
            Log.e(TAG, "PBR link error: ${GLES30.glGetProgramInfoLog(prog)}")
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }
}
