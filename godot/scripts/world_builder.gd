class_name PPKWorldBuilder
extends Node3D
## Builds the 3D Phnom Penh city from the real OpenStreetMap map.ppmap:
## roads with lane markings, extruded buildings with facade tiles & Khmer roofs,
## rivers, ground, trees, street lamps and imported Khmer .glb showcase buildings.

const CHUNK_SIZE := 512.0
const ROAD_Y := 0.05
const MARK_Y := 0.09

const WALL_TINTS := [
	Color(1.00, 0.97, 0.90), Color(0.96, 0.92, 0.82), Color(1.00, 0.90, 0.78),
	Color(0.90, 0.95, 1.00), Color(0.98, 0.86, 0.80), Color(0.88, 0.95, 0.88),
	Color(0.92, 0.92, 0.92), Color(1.00, 0.95, 0.76),
]
const ROOF_COLORS := [
	Color(0.68, 0.28, 0.16), Color(0.55, 0.20, 0.13), Color(0.18, 0.34, 0.56),
	Color(0.30, 0.32, 0.36), Color(0.78, 0.58, 0.24), Color(0.24, 0.46, 0.36),
]
const TREE_MODELS := [
	"res://assets/models/trees/tree-01-1.glb", "res://assets/models/trees/tree-01-2.glb",
	"res://assets/models/trees/tree-02-1.glb", "res://assets/models/trees/tree-02-2.glb",
	"res://assets/models/trees/tree-03-1.glb", "res://assets/models/trees/tree-03-2.glb",
]
const PALM_MODELS := [
	"res://assets/models/trees/coconut-palm-tree.glb",
	"res://assets/models/trees/travelers-palm-tree.glb",
]
const ROAD_PROP_MODELS := [
	"res://assets/models/props/light-curved.glb",
	"res://assets/models/props/light-square.glb",
	"res://assets/models/props/light-curved-double.glb",
]

var map_data: PPKMapData
var exclusions: Array = []
var chunks: Dictionary = {}
var stats: Dictionary = {"chunks": 0, "triangles": 0, "water_polys": 0, "props": 0, "showcase_buildings": 0}

var _road_mat: StandardMaterial3D
var _mark_mat: StandardMaterial3D
var _wall_mat: StandardMaterial3D
var _roof_mat: StandardMaterial3D
var _ground_mat: StandardMaterial3D
var _props_root: Node3D
var _rng := RandomNumberGenerator.new()

func build(map: PPKMapData, landmarks: Array) -> void:
	map_data = map
	_rng.seed = 20261229
	exclusions.clear()
	for lm in landmarks:
		var p := map_data.world_from_lat_lon(lm["lat"], lm["lon"])
		exclusions.append({
			"x": p.x, "z": p.y, "hx": lm["clear_x"], "hz": lm["clear_z"],
			"circular": lm["circular"],
		})
	_make_materials()
	_build_ground()
	_build_water()
	_build_roads()
	_build_buildings()
	_flush_chunks()
	_props_root = Node3D.new()
	_props_root.name = "Props"
	add_child(_props_root)
	_scatter_trees_and_props()
	_place_showcase_buildings()

# ---------------------------------------------------------------- materials
func _make_materials() -> void:
	_road_mat = StandardMaterial3D.new()
	_road_mat.albedo_texture = load("res://assets/textures/asphalt_albedo.png")
	_road_mat.normal_enabled = true
	_road_mat.normal_texture = load("res://assets/textures/asphalt_normal.png")
	_road_mat.normal_scale = 0.55
	_road_mat.roughness = 0.95
	_road_mat.cull_mode = BaseMaterial3D.CULL_DISABLED

	_mark_mat = StandardMaterial3D.new()
	_mark_mat.shading_mode = BaseMaterial3D.SHADING_MODE_UNSHADED
	_mark_mat.vertex_color_use_as_albedo = true
	_mark_mat.cull_mode = BaseMaterial3D.CULL_DISABLED

	_wall_mat = StandardMaterial3D.new()
	_wall_mat.albedo_texture = load("res://assets/textures/facade_atlas.png")
	_wall_mat.vertex_color_use_as_albedo = true
	_wall_mat.roughness = 0.88
	_wall_mat.metallic_specular = 0.35
	_wall_mat.cull_mode = BaseMaterial3D.CULL_DISABLED

	_roof_mat = StandardMaterial3D.new()
	_roof_mat.vertex_color_use_as_albedo = true
	_roof_mat.roughness = 0.82
	_roof_mat.metallic_specular = 0.3
	_roof_mat.cull_mode = BaseMaterial3D.CULL_DISABLED

	_ground_mat = StandardMaterial3D.new()
	_ground_mat.albedo_texture = load("res://assets/textures/grass_albedo.png")
	_ground_mat.uv1_scale = Vector3(260.0, 260.0, 1.0)
	_ground_mat.roughness = 1.0
	_ground_mat.metallic_specular = 0.05

func _build_ground() -> void:
	var plane := PlaneMesh.new()
	plane.size = Vector2(9000.0, 9000.0)
	plane.subdivide_width = 1
	plane.subdivide_depth = 1
	var mi := MeshInstance3D.new()
	mi.name = "Ground"
	mi.mesh = plane
	mi.material_override = _ground_mat
	mi.position = Vector3((map_data.min_x + map_data.max_x) * 0.5, -0.04, (map_data.min_z + map_data.max_z) * 0.5)
	mi.cast_shadow = GeometryInstance3D.SHADOW_CASTING_SETTING_OFF
	add_child(mi)

func _build_water() -> void:
	var verts := PackedVector3Array()
	var normals := PackedVector3Array()
	for w in map_data.waters:
		var pts: PackedVector2Array = w["pts"]
		if pts.size() < 3:
			continue
		var tris := Geometry2D.triangulate_polygon(pts)
		if tris.is_empty():
			continue
		stats["water_polys"] += 1
		for i in range(0, tris.size(), 3):
			var a := pts[tris[i]]
			var b := pts[tris[i + 1]]
			var c := pts[tris[i + 2]]
			# Skip degenerate slivers.
			if absf((b - a).cross(c - a)) < 0.01:
				continue
			for v in [a, b, c]:
				verts.append(Vector3(v.x, 0.035, v.y))
				normals.append(Vector3.UP)
	if verts.is_empty():
		return
	var arrays := []
	arrays.resize(Mesh.ARRAY_MAX)
	arrays[Mesh.ARRAY_VERTEX] = verts
	arrays[Mesh.ARRAY_NORMAL] = normals
	var mesh := ArrayMesh.new()
	mesh.add_surface_from_arrays(Mesh.PRIMITIVE_TRIANGLES, arrays)
	var mat := ShaderMaterial.new()
	mat.shader = load("res://shaders/water.gdshader")
	var mi := MeshInstance3D.new()
	mi.name = "Water"
	mi.mesh = mesh
	mi.material_override = mat
	mi.cast_shadow = GeometryInstance3D.SHADOW_CASTING_SETTING_OFF
	add_child(mi)

# ---------------------------------------------------------------- chunk helpers
func _chunk_at(x: float, z: float) -> Dictionary:
	var key := Vector2i(int(floor(x / CHUNK_SIZE)), int(floor(z / CHUNK_SIZE)))
	if not chunks.has(key):
		chunks[key] = {
			"road": {"v": [], "n": [], "uv": []},
			"mark": {"v": [], "n": [], "col": []},
			"wall": {"v": [], "n": [], "uv": [], "col": []},
			"roof": {"v": [], "n": [], "col": []},
		}
	return chunks[key]

func _tri_uv(s: Dictionary, a: Vector3, b: Vector3, c: Vector3, n: Vector3,
		ua: Vector2, ub: Vector2, uc: Vector2) -> void:
	s["v"].append(a); s["v"].append(b); s["v"].append(c)
	s["n"].append(n); s["n"].append(n); s["n"].append(n)
	s["uv"].append(ua); s["uv"].append(ub); s["uv"].append(uc)

func _tri_col(s: Dictionary, a: Vector3, b: Vector3, c: Vector3, n: Vector3, col: Color) -> void:
	s["v"].append(a); s["v"].append(b); s["v"].append(c)
	s["n"].append(n); s["n"].append(n); s["n"].append(n)
	s["col"].append(col); s["col"].append(col); s["col"].append(col)

func _tri_wall(s: Dictionary, a: Vector3, b: Vector3, c: Vector3, n: Vector3,
		ua: Vector2, ub: Vector2, uc: Vector2, col: Color) -> void:
	s["v"].append(a); s["v"].append(b); s["v"].append(c)
	s["n"].append(n); s["n"].append(n); s["n"].append(n)
	s["uv"].append(ua); s["uv"].append(ub); s["uv"].append(uc)
	s["col"].append(col); s["col"].append(col); s["col"].append(col)

# ---------------------------------------------------------------- roads
func _build_roads() -> void:
	for rd in map_data.roads:
		var pts: PackedVector2Array = rd["pts"]
		if pts.size() < 2:
			continue
		var cls: int = rd["cls"]
		var half := PPKMapData.road_width(cls) * 0.5
		var acc := 0.0
		for i in range(pts.size() - 1):
			var a := pts[i]
			var b := pts[i + 1]
			var seg := b - a
			var slen := seg.length()
			if slen < 0.05:
				continue
			var dir := seg / slen
			var side := Vector2(-dir.y, dir.x) * half
			var chunk := _chunk_at((a.x + b.x) * 0.5, (a.y + b.y) * 0.5)
			var s: Dictionary = chunk["road"]
			var p0 := Vector3(a.x - side.x, ROAD_Y, a.y - side.y)
			var p1 := Vector3(a.x + side.x, ROAD_Y, a.y + side.y)
			var p2 := Vector3(b.x + side.x, ROAD_Y, b.y + side.y)
			var p3 := Vector3(b.x - side.x, ROAD_Y, b.y - side.y)
			var v0 := acc / 6.0
			var v1 := (acc + slen) / 6.0
			_tri_uv(s, p0, p2, p1, Vector3.UP, Vector2(0, v0), Vector2(1, v1), Vector2(1, v0))
			_tri_uv(s, p0, p3, p2, Vector3.UP, Vector2(0, v0), Vector2(0, v1), Vector2(1, v1))

			if cls <= 3:
				var ms: Dictionary = chunk["mark"]
				var white := Color(0.93, 0.91, 0.84)
				var yellow := Color(0.96, 0.80, 0.22)
				if cls <= 1:
					_add_offset_quad(ms, a, b, dir, -0.22, -0.08, MARK_Y, yellow)
					_add_offset_quad(ms, a, b, dir, 0.08, 0.22, MARK_Y, yellow)
				else:
					# dashed centre line
					var period := 8.0
					var dash := 3.4
					var k := int(ceil((acc - 0.0) / period))
					var d := k * period
					while d < acc + slen:
						var ds := maxf(d, acc)
						var de := minf(d + dash, acc + slen)
						if de - ds > 0.3:
							var sa := a + dir * (ds - acc)
							var sb := a + dir * (de - acc)
							_add_offset_quad(ms, sa, sb, dir, -0.07, 0.07, MARK_Y, white)
						d += period
				if cls <= 2:
					_add_offset_quad(ms, a, b, dir, half - 0.55, half - 0.43, MARK_Y, white)
					_add_offset_quad(ms, a, b, dir, -half + 0.43, -half + 0.55, MARK_Y, white)
			acc += slen

func _add_offset_quad(s: Dictionary, a: Vector2, b: Vector2, dir: Vector2,
		off0: float, off1: float, y: float, col: Color) -> void:
	var perp := Vector2(-dir.y, dir.x)
	var a0 := a + perp * off0
	var a1 := a + perp * off1
	var b0 := b + perp * off0
	var b1 := b + perp * off1
	var p0 := Vector3(a0.x, y, a0.y)
	var p1 := Vector3(a1.x, y, a1.y)
	var p2 := Vector3(b1.x, y, b1.y)
	var p3 := Vector3(b0.x, y, b0.y)
	var n := Vector3.UP
	_tri_col(s, p0, p2, p1, n, col)
	_tri_col(s, p0, p3, p2, n, col)

# ---------------------------------------------------------------- buildings
func _hash01(i: int, salt: int) -> float:
	var h := ((i + salt * 7919) * 2654435761) & 0x7fffffff
	return float(h) / 2147483647.0

func _excluded(cx: float, cz: float) -> bool:
	for e in exclusions:
		if e["circular"]:
			var r: float = maxf(e["hx"], e["hz"])
			if Vector2(cx - e["x"], cz - e["z"]).length_squared() < r * r:
				return true
		else:
			if absf(cx - e["x"]) < e["hx"] and absf(cz - e["z"]) < e["hz"]:
				return true
	return false

func _is_convex(pts: PackedVector2Array) -> bool:
	var n := pts.size()
	if n < 3:
		return false
	var sign := 0.0
	for i in range(n):
		var a := pts[i]
		var b := pts[(i + 1) % n]
		var c := pts[(i + 2) % n]
		var cr := (b - a).cross(c - b)
		if absf(cr) < 1e-4:
			continue
		var s := 1.0 if cr > 0.0 else -1.0
		if sign == 0.0:
			sign = s
		elif s != sign:
			return false
	return true

func _poly_parts(pts: PackedVector2Array) -> Dictionary:
	var area := 0.0
	var perimeter := 0.0
	var bb_min := Vector2(1e9, 1e9)
	var bb_max := Vector2(-1e9, -1e9)
	var n := pts.size()
	for i in range(n):
		var a := pts[i]
		var b := pts[(i + 1) % n]
		area += a.x * b.y - b.x * a.y
		perimeter += a.distance_to(b)
		bb_min = bb_min.min(a)
		bb_max = bb_max.max(a)
	return {"area": absf(area) * 0.5, "perim": perimeter, "size": bb_max - bb_min}

func _build_buildings() -> void:
	for bi in range(map_data.buildings.size()):
		var b: Dictionary = map_data.buildings[bi]
		var pts: PackedVector2Array = b["pts"]
		if pts.size() < 3:
			continue
		var cx: float = b["cx"]
		var cz: float = b["cz"]
		if _excluded(cx, cz):
			continue
		var parts := _poly_parts(pts)
		if parts["area"] < 3.0:
			continue
		var height: float = clampf(b["height"], 3.0, 260.0)
		var kind: int = b["kind"]
		var col: int = b["tile"]
		var row := 1
		if kind == 2 or kind == 7 or kind == 5:
			row = 2
		elif kind == 6:
			row = 1
		elif height > 28.0 or kind == 8 or kind == 9 or kind == 4:
			row = 0
		if height > 45.0:
			col = 4

		var tint: Color = WALL_TINTS[int(_hash01(bi, 1) * WALL_TINTS.size()) % WALL_TINTS.size()]
		if row == 0:
			tint = tint.lerp(Color(0.92, 0.95, 1.0), 0.55)
		var roof_col: Color = ROOF_COLORS[int(_hash01(bi, 2) * ROOF_COLORS.size()) % ROOF_COLORS.size()]
		if kind == 6:
			roof_col = Color(0.93, 0.70, 0.20)
		if height > 28.0:
			roof_col = Color(0.30, 0.32, 0.35)

		var chunk := _chunk_at(cx, cz)
		var s: Dictionary = chunk["wall"]
		var pad_u := 0.0006
		var pad_v := 0.0012
		var u0 := float(col) / 8.0 + pad_u
		var u1 := float(col + 1) / 8.0 - pad_u
		var v0 := float(row) / 3.0 + pad_v
		var v1 := float(row + 1) / 3.0 - pad_v

		var storeys := 1
		if height > 18.0:
			storeys = clampi(int(ceil(height / 4.2)), 2, 24)
		var n := pts.size()
		var centroid := Vector2(cx, cz)
		for i in range(n):
			var a := pts[i]
			var q := pts[(i + 1) % n]
			var e := q - a
			var elen := e.length()
			if elen < 0.05:
				continue
			var n2 := Vector2(e.y, -e.x).normalized()
			var mid := (a + q) * 0.5
			if (mid - centroid).dot(n2) < 0.0:
				n2 = -n2
			var nrm := Vector3(n2.x, 0.0, n2.y)
			for st in range(storeys):
				var y0 := height * float(st) / float(storeys)
				var y1 := height * float(st + 1) / float(storeys)
				var p0 := Vector3(a.x, y0, a.y)
				var p1 := Vector3(q.x, y0, q.y)
				var p2 := Vector3(q.x, y1, q.y)
				var p3 := Vector3(a.x, y1, a.y)
				_tri_wall(s, p0, p1, p2, nrm, Vector2(u0, v1), Vector2(u1, v1), Vector2(u1, v0), tint)
				_tri_wall(s, p0, p2, p3, nrm, Vector2(u0, v1), Vector2(u1, v0), Vector2(u0, v0), tint)

		var roof_s: Dictionary = chunk["roof"]
		var size: Vector2 = parts["size"]
		var aspect := maxf(size.x, size.y) / maxf(0.1, minf(size.x, size.y))
		var make_pyramid: bool = height <= 16.0 and (kind == 0 or kind == 1 or kind == 2 or kind == 6) \
			and _is_convex(pts) and aspect < 2.2 and float(parts["area"]) > 8.0
		if make_pyramid:
			var roof_h := 1.5 + minf(2.0, height * 0.12)
			var apex := Vector3(cx, height + roof_h, cz)
			for i in range(n):
				var a := pts[i]
				var q := pts[(i + 1) % n]
				var pa := Vector3(a.x, height, a.y)
				var pq := Vector3(q.x, height, q.y)
				var tn := (pq - pa).cross(apex - pa).normalized()
				if tn.y < 0.0:
					tn = -tn
				if tn.length_squared() < 0.01:
					continue
				_tri_col(roof_s, pa, pq, apex, tn, roof_col)
		else:
			var tris := Geometry2D.triangulate_polygon(pts)
			for i in range(0, tris.size(), 3):
				var a := pts[tris[i]]
				var q := pts[tris[i + 1]]
				var r := pts[tris[i + 2]]
				_tri_col(roof_s,
					Vector3(a.x, height + 0.04, a.y),
					Vector3(q.x, height + 0.04, q.y),
					Vector3(r.x, height + 0.04, r.y),
					Vector3.UP, roof_col)

func _flush_chunks() -> void:
	var holder := Node3D.new()
	holder.name = "CityChunks"
	add_child(holder)
	for key in chunks.keys():
		var chunk: Dictionary = chunks[key]
		var mesh := ArrayMesh.new()
		var surface_defs := [
			["road", _road_mat], ["mark", _mark_mat], ["wall", _wall_mat], ["roof", _roof_mat],
		]
		var has_any := false
		for sd in surface_defs:
			var s: Dictionary = chunk[sd[0]]
			if s["v"].is_empty():
				continue
			var arrays := []
			arrays.resize(Mesh.ARRAY_MAX)
			arrays[Mesh.ARRAY_VERTEX] = PackedVector3Array(s["v"])
			arrays[Mesh.ARRAY_NORMAL] = PackedVector3Array(s["n"])
			if s.has("uv") and not s["uv"].is_empty():
				arrays[Mesh.ARRAY_TEX_UV] = PackedVector2Array(s["uv"])
			if s.has("col") and not s["col"].is_empty():
				arrays[Mesh.ARRAY_COLOR] = PackedColorArray(s["col"])
			mesh.add_surface_from_arrays(Mesh.PRIMITIVE_TRIANGLES, arrays)
			mesh.surface_set_material(mesh.get_surface_count() - 1, sd[1])
			stats["triangles"] += s["v"].size() / 3
			has_any = true
			# release arrays early
			s["v"] = []; s["n"] = []; s["uv"] = []; s["col"] = []
		if not has_any:
			continue
		var mi := MeshInstance3D.new()
		mi.name = "Chunk_%d_%d" % [key.x, key.y]
		mi.mesh = mesh
		mi.cast_shadow = GeometryInstance3D.SHADOW_CASTING_SETTING_ON
		mi.visibility_range_end = 1900.0
		mi.visibility_range_end_margin = 60.0
		holder.add_child(mi)
		stats["chunks"] += 1
	chunks.clear()

# ---------------------------------------------------------------- trees, props, GLB buildings
func _random_road_side(min_offset: float, max_offset: float, max_cls: int = 4) -> Dictionary:
	for attempt in range(16):
		var rd: Dictionary = map_data.roads[_rng.randi_range(0, map_data.roads.size() - 1)]
		var cls: int = rd["cls"]
		if cls > max_cls:
			continue
		var pts: PackedVector2Array = rd["pts"]
		if pts.size() < 2:
			continue
		var i := _rng.randi_range(0, pts.size() - 2)
		var a := pts[i]
		var b := pts[i + 1]
		var ab := b - a
		var slen := ab.length()
		if slen < 0.5:
			continue
		var dir := ab / slen
		var p := a + ab * _rng.randf()
		var side := Vector2(-dir.y, dir.x)
		if _rng.randf() < 0.5:
			side = -side
		var half := PPKMapData.road_width(cls) * 0.5
		var off := half + _rng.randf_range(min_offset, max_offset)
		var pos := p + side * off
		if not map_data.in_bounds(pos.x, pos.y):
			continue
		if map_data.is_inside_building(pos.x, pos.y):
			continue
		return {"pos": pos, "dir": dir, "cls": cls}
	return {}

func _scatter_trees_and_props() -> void:
	# 320 street trees (light 646-face GLB models)
	for i in range(320):
		var sp := _random_road_side(2.5, 6.5, 4)
		if sp.is_empty():
			continue
		var path: String = TREE_MODELS[_rng.randi_range(0, TREE_MODELS.size() - 1)]
		var h := _rng.randf_range(6.5, 10.5)
		var node := PPKModelLib.instantiate_model(path, h)
		if node == null:
			continue
		node.position = Vector3(sp["pos"].x, 0.0, sp["pos"].y)
		node.rotation.y = _rng.randf_range(0.0, TAU)
		PPKModelLib.set_visibility_range(node, 420.0)
		PPKModelLib.apply_shadows(node, true)
		_props_root.add_child(node)
		stats["props"] += 1

	# 22 tall coconut / travellers palms near main roads and the riverside
	for i in range(22):
		var sp := _random_road_side(3.0, 8.0, 3)
		if sp.is_empty():
			continue
		var path: String = PALM_MODELS[_rng.randi_range(0, PALM_MODELS.size() - 1)]
		var node := PPKModelLib.instantiate_model(path, _rng.randf_range(11.0, 16.0))
		if node == null:
			continue
		node.position = Vector3(sp["pos"].x, 0.0, sp["pos"].y)
		node.rotation.y = _rng.randf_range(0.0, TAU)
		PPKModelLib.set_visibility_range(node, 280.0)
		PPKModelLib.apply_shadows(node, false)
		_props_root.add_child(node)
		stats["props"] += 1

	# 220 street lamps along main roads
	for i in range(220):
		var sp := _random_road_side(0.8, 1.8, 3)
		if sp.is_empty():
			continue
		var path: String = ROAD_PROP_MODELS[_rng.randi_range(0, ROAD_PROP_MODELS.size() - 1)]
		var node := PPKModelLib.instantiate_model(path, 7.5)
		if node == null:
			continue
		node.position = Vector3(sp["pos"].x, 0.0, sp["pos"].y)
		node.rotation.y = atan2(-sp["dir"].x, -sp["dir"].y) + _rng.randf_range(-0.2, 0.2)
		PPKModelLib.set_visibility_range(node, 240.0)
		PPKModelLib.apply_shadows(node, false)
		_props_root.add_child(node)
		stats["props"] += 1

	# Road signs / traffic lights
	var small_props := [
		"res://assets/models/props/traffic-light.glb", "res://assets/models/props/road-sign-stop.glb",
		"res://assets/models/props/road-sign-street.glb", "res://assets/models/props/sign-highway.glb",
	]
	for i in range(60):
		var sp := _random_road_side(0.9, 1.6, 2)
		if sp.is_empty():
			continue
		var path: String = small_props[_rng.randi_range(0, small_props.size() - 1)]
		var node := PPKModelLib.instantiate_model(path, 4.8)
		if node == null:
			continue
		node.position = Vector3(sp["pos"].x, 0.0, sp["pos"].y)
		node.rotation.y = atan2(-sp["dir"].x, -sp["dir"].y)
		PPKModelLib.set_visibility_range(node, 170.0)
		PPKModelLib.apply_shadows(node, false)
		_props_root.add_child(node)
		stats["props"] += 1

func _find_free_spot(anchor: Vector2, radius: float) -> Vector2:
	for attempt in range(70):
		var ang := _rng.randf_range(0.0, TAU)
		var r := _rng.randf_range(8.0, radius)
		var p := anchor + Vector2(cos(ang), sin(ang)) * r
		if not map_data.in_bounds(p.x, p.y):
			continue
		if map_data.is_inside_building(p.x, p.y):
			continue
		var road := map_data.nearest_road_point(p.x, p.y, 80.0)
		if road.is_empty() or road["dist"] < 10.0:
			continue
		if map_data.nearest_water_dist(p.x, p.y) < 14.0:
			continue
		return p
	return anchor

func _place_showcase_buildings() -> void:
	# Imported .glb Khmer / Phnom Penh style buildings placed near real districts.
	var anchors := [
		{"lat": 11.5686, "lon": 104.9325, "model": "asian-shophouse-row", "height": 16.0},
		{"lat": 11.5746, "lon": 104.9279, "model": "asian-shophouse-row", "height": 15.0},
		{"lat": 11.5408, "lon": 104.9148, "model": "asian-shophouse-row", "height": 15.0},
		{"lat": 11.5558, "lon": 104.9210, "model": "vietnamese-tube-house", "height": 16.0},
		{"lat": 11.5760, "lon": 104.9140, "model": "vietnamese-tube-house", "height": 15.0},
		{"lat": 11.5588, "lon": 104.9238, "model": "vietnamese-tube-house", "height": 14.0},
		{"lat": 11.5745, "lon": 104.9215, "model": "thai-stilt-house", "height": 12.0},
		{"lat": 11.5515, "lon": 104.9380, "model": "thai-stilt-house", "height": 12.0},
	]
	for a in anchors:
		var anchor := map_data.world_from_lat_lon(a["lat"], a["lon"])
		var spot := _find_free_spot(anchor, 95.0)
		var path := "res://assets/models/buildings/%s.glb" % a["model"]
		var node := PPKModelLib.instantiate_model(path, a["height"])
		if node == null:
			continue
		node.position = Vector3(spot.x, 0.0, spot.y)
		node.rotation.y = _rng.randf_range(0.0, TAU)
		PPKModelLib.set_visibility_range(node, 700.0)
		PPKModelLib.apply_shadows(node, true)
		_props_root.add_child(node)
		stats["showcase_buildings"] += 1
