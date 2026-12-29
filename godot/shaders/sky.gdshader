shader_type sky;
// Phnom Penh tropical sky: blue gradient, sun glow, drifting cumulus clouds.

uniform vec3 sky_top : source_color = vec3(0.11, 0.38, 0.74);
uniform vec3 sky_horizon : source_color = vec3(0.72, 0.84, 0.95);
uniform vec3 horizon_haze : source_color = vec3(0.86, 0.83, 0.74);
uniform vec3 sun_color : source_color = vec3(1.0, 0.93, 0.78);
uniform vec3 cloud_shadow : source_color = vec3(0.55, 0.63, 0.75);
uniform vec3 cloud_light : source_color = vec3(1.0, 0.98, 0.94);
uniform float cloud_cover = 0.62;
uniform float cloud_speed = 0.012;
uniform vec3 sun_dir = vec3(0.32, 0.72, 0.55);

float hash21(vec2 p) {
	p = fract(p * vec2(123.34, 456.21));
	p += dot(p, p + 45.32);
	return fract(p.x * p.y);
}

float vnoise(vec2 p) {
	vec2 i = floor(p);
	vec2 f = fract(p);
	f = f * f * (3.0 - 2.0 * f);
	float a = hash21(i);
	float b = hash21(i + vec2(1.0, 0.0));
	float c = hash21(i + vec2(0.0, 1.0));
	float d = hash21(i + vec2(1.0, 1.0));
	return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

float fbm(vec2 p) {
	float v = 0.0;
	float amp = 0.5;
	for (int i = 0; i < 5; i++) {
		v += amp * vnoise(p);
		p = p * 2.03 + vec2(13.7, 7.1);
		amp *= 0.5;
	}
	return v;
}

void sky() {
	vec3 dir = normalize(EYEDIR);
	float up = clamp(dir.y, 0.0, 1.0);
	vec3 col = mix(sky_horizon, sky_top, pow(up, 0.55));

	vec3 sdir = normalize(sun_dir);
	float sd = max(dot(dir, sdir), 0.0);
	col += sun_color * (pow(sd, 900.0) * 8.0 + pow(sd, 24.0) * 0.32 + pow(sd, 4.0) * 0.08);

	// Clouds on a curved plane above the horizon.
	if (dir.y > 0.012) {
		vec2 uv = dir.xz / (dir.y + 0.14) * 1.15;
		uv += vec2(TIME * cloud_speed, TIME * cloud_speed * 0.45);
		float n = fbm(uv * 1.6);
		float detail = fbm(uv * 4.2 + vec2(3.1, 9.7));
		float c = smoothstep(1.0 - cloud_cover, 1.0 - cloud_cover + 0.22, n + detail * 0.16);
		c *= smoothstep(0.012, 0.16, dir.y);
		float lit = clamp(detail * 0.8 + 0.35 + pow(sd, 4.0) * 0.35, 0.0, 1.0);
		vec3 cloud_col = mix(cloud_shadow, cloud_light, lit);
		col = mix(col, cloud_col, c * 0.92);
	}

	// Golden haze near the horizon (Phnom Penh afternoons).
	col = mix(col, horizon_haze, pow(1.0 - up, 7.0) * 0.55);
	COLOR = col;
}
