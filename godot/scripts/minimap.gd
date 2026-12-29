class_name PPKMinimap
extends Control
## GTA-style circular radar minimap: real Phnom Penh roads, route line and car arrow.

var map_data: PPKMapData
var player_pos: Vector2 = Vector2.ZERO
var player_yaw: float = 0.0
var route_points: PackedVector2Array = PackedVector2Array()
var dest_pos: Vector2 = Vector2.INF
var view_radius_m: float = 260.0
var _font: Font

func _ready() -> void:
	clip_contents = true
	mouse_filter = Control.MOUSE_FILTER_IGNORE
	_font = load("res://assets/fonts/NotoSans-Regular.ttf")

func _to_map(p: Vector2) -> Vector2:
	var s := minf(size.x, size.y) * 0.5 / view_radius_m
	return Vector2(size.x * 0.5, size.y * 0.5) + (p - player_pos) * s

func _draw() -> void:
	var w := size.x
	var h := size.y
	var bg := Color(0.04, 0.07, 0.10, 0.82)
	draw_rect(Rect2(0, 0, w, h), bg, true)
	draw_rect(Rect2(0, 0, w, h), Color(1.0, 0.86, 0.5, 0.8), false, 2.0)
	if map_data == null:
		return
	var s := minf(w, h) * 0.5 / view_radius_m
	var pad := view_radius_m + 30.0
	for rd in map_data.roads:
		var cls: int = rd["cls"]
		var pts: PackedVector2Array = rd["pts"]
		if pts.size() < 2:
			continue
		var first := pts[0]
		if absf(first.x - player_pos.x) > pad + 250.0 and absf(first.y - player_pos.y) > pad + 250.0:
			# still iterate (long roads), cheap enough
			pass
		var col: Color
		var width: float
		match cls:
			0: col = Color(0.95, 0.72, 0.28, 0.95); width = 3.0
			1: col = Color(0.98, 0.82, 0.42, 0.9); width = 2.5
			2: col = Color(0.88, 0.88, 0.86, 0.85); width = 2.0
			3: col = Color(0.82, 0.84, 0.86, 0.8); width = 1.6
			4: col = Color(0.74, 0.78, 0.82, 0.7); width = 1.2
			_: col = Color(0.66, 0.68, 0.7, 0.45); width = 0.8
		var prev := _to_map(pts[0])
		var prev_near := Rect2(Vector2(-40, -40), Vector2(w + 80, h + 80)).has_point(prev)
		for i in range(1, pts.size()):
			var cur := _to_map(pts[i])
			var cur_near := Rect2(Vector2(-40, -40), Vector2(w + 80, h + 80)).has_point(cur)
			if prev_near or cur_near:
				draw_line(prev, cur, col, width, true)
			prev = cur
			prev_near = cur_near

	# route line
	if route_points.size() >= 2:
		var prev := _to_map(route_points[0])
		for i in range(1, route_points.size()):
			var cur := _to_map(route_points[i])
			draw_line(prev, cur, Color(0.15, 0.9, 1.0, 0.95), 3.5, true)
			prev = cur

	# destination marker
	if dest_pos != Vector2.INF:
		var dp := _to_map(dest_pos)
		if Rect2(Vector2(-12, -12), Vector2(w + 24, h + 24)).has_point(dp):
			draw_circle(dp, 5.0, Color(1.0, 0.35, 0.15, 0.95))
			draw_arc(dp, 8.0, 0.0, TAU, 20, Color(1.0, 0.95, 0.7, 0.95), 2.0)

	# player arrow
	var c := Vector2(w * 0.5, h * 0.5)
	var fwd := Vector2(-sin(player_yaw), -cos(player_yaw))
	var right := Vector2(-fwd.y, fwd.x)
	var tip := c + fwd * 9.0
	var bl := c - fwd * 6.0 - right * 5.5
	var br := c - fwd * 6.0 + right * 5.5
	draw_colored_polygon(PackedVector2Array([tip, bl, br]), Color(1.0, 0.92, 0.2, 1.0))
	draw_polyline(PackedVector2Array([tip, bl, br, tip]), Color(0.05, 0.05, 0.05, 0.9), 1.2, true)

	# north indicator
	if _font != null:
		draw_string(_font, Vector2(w - 20, 20), "N", HORIZONTAL_ALIGNMENT_CENTER, 14, 14, Color(1, 0.92, 0.65, 0.95))
		draw_line(Vector2(w - 13, 24), Vector2(w - 13, 36), Color(1, 0.92, 0.65, 0.8), 1.5)
