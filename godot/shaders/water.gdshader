shader_type spatial;
render_mode cull_disabled, depth_draw_opaque, specular_schlick_ggx;
// Mekong / Tonle Sap / Bassac river water with animated ripples and Fresnel sky tint.

uniform vec3 deep_color : source_color = vec3(0.045, 0.14, 0.16);
uniform vec3 shallow_color : source_color = vec3(0.10, 0.30, 0.30);
uniform vec3 sky_tint : source_color = vec3(0.58, 0.73, 0.86);
uniform float wave_speed = 0.7;

varying vec3 world_pos;

void vertex() {
	world_pos = (MODEL_MATRIX * vec4(VERTEX, 1.0)).xyz;
}

void fragment() {
	float t = TIME * wave_speed;
	vec2 p = world_pos.xz;
	float w = sin(p.x * 0.085 + t * 1.25) * cos(p.y * 0.065 - t * 0.85);
	w += sin((p.x + p.y) * 0.035 + t * 0.65) * 0.6;
	vec3 n = normalize(vec3(cos(p.x * 0.085 + t) * 0.09, 1.0, sin(p.y * 0.065 - t) * 0.09));
	vec3 view_dir = normalize(CAMERA_POSITION_WORLD - world_pos);
	float fres = pow(1.0 - clamp(dot(view_dir, n), 0.0, 1.0), 3.0);
	vec3 base = mix(deep_color, shallow_color, clamp(w * 0.35 + 0.5, 0.0, 1.0));
	ALBEDO = mix(base, sky_tint, fres * 0.55);
	ROUGHNESS = 0.10;
	SPECULAR = 0.75;
	METALLIC = 0.15;
}
