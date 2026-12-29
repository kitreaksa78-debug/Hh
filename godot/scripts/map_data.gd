class_name PPKMapData
extends RefCounted
## Reads the real Phnom Penh OpenStreetMap binary map (PPMAP001) used by the Android app.
## Coordinates are world metres: x east, z south (north is -Z), origin at lat0/lon0.

const MAGIC := "PPMAP001"

var lat0: float = 11.5564
var lon0: float = 104.9282
var min_x: float = 0.0
var max_x: float = 0.0
var min_z: float = 0.0
var max_z: float = 0.0

var roads: Array = []       # {name, cls, lanes, flags, pts: PackedVector2Array}
var buildings: Array = []   # {name, kind, tile, levels, height, pts: PackedVector2Array, cx, cz}
var waters: Array = []      # {pts: PackedVector2Array}

var _names_buf: PackedByteArray = PackedByteArray()
var _name_cache: Dictionary = {}
var _grid: Dictionary = {}
const GRID_CELL := 60.0

static func road_width(cls: int) -> float:
	match cls:
		0: return 18.0
		1: return 15.0
		2: return 12.0
		3: return 10.0
		4: return 7.5
		5: return 5.0
		_: return 2.2

static func drivable(cls: int) -> bool:
	return cls <= 4

func world_from_lat_lon(lat: float, lon: float) -> Vector2:
	var m_per_deg_lat := 110574.0
	var m_per_deg_lon := 111320.0 * cos(deg_to_rad(lat0))
	return Vector2((lon - lon0) * m_per_deg_lon, (lat0 - lat) * m_per_deg_lat)

func lat_lon_from_world(x: float, z: float) -> Vector2:
	var m_per_deg_lat := 110574.0
	var m_per_deg_lon := 111320.0 * cos(deg_to_rad(lat0))
	return Vector2(lat0 - z / m_per_deg_lat, lon0 + x / m_per_deg_lon)

func load_file(path: String) -> bool:
	if not FileAccess.file_exists(path):
		push_error("Map file not found: " + path)
		return false
	var f := FileAccess.open(path, FileAccess.READ)
	if f == null:
		push_error("Cannot open map: " + path)
		return false
	var data := f.get_buffer(f.get_length())
	f.close()
	return load_bytes(data)

func load_bytes(data: PackedByteArray) -> bool:
	roads.clear()
	buildings.clear()
	waters.clear()
	_name_cache.clear()
	_grid.clear()
	var sp := StreamPeerBuffer.new()
	sp.big_endian = false
	sp.data_array = data
	sp.seek(0)
	var magic := sp.get_utf8_string(8)
	if magic != MAGIC:
		push_error("Bad map magic: " + magic)
		return false
	var version := sp.get_u32()
	if version != 1:
		push_error("Bad map version: %d" % version)
		return false
	sp.get_u32() # flags
	var names_bytes := sp.get_u32()
	lat0 = sp.get_double()
	lon0 = sp.get_double()
	min_x = sp.get_float()
	max_x = sp.get_float()
	min_z = sp.get_float()
	max_z = sp.get_float()
	var n_roads := sp.get_u32()
	var n_road_pts := sp.get_u32()
	var n_buildings := sp.get_u32()
	var n_build_pts := sp.get_u32()
	var n_waters := sp.get_u32()
	var n_water_pts := sp.get_u32()

	var names_res := sp.get_data(names_bytes)
	if names_res[0] != OK:
		return false
	_names_buf = names_res[1]

	# Road table
	var road_headers: Array = []
	road_headers.resize(n_roads)
	for i in range(n_roads):
		var name_off := sp.get_32()
		var cls := sp.get_u8()
		var lanes := sp.get_u8()
		var flags := sp.get_u8()
		sp.get_u8()
		var first_pt := sp.get_u32()
		var pt_count := sp.get_u32()
		road_headers[i] = [name_off, cls, lanes, flags, first_pt, pt_count]

	var rx := PackedFloat32Array()
	var rz := PackedFloat32Array()
	rx.resize(n_road_pts)
	rz.resize(n_road_pts)
	for i in range(n_road_pts):
		rx[i] = sp.get_float()
		rz[i] = sp.get_float()
	for i in range(n_roads):
		var h: Array = road_headers[i]
		var first_pt: int = h[4]
		var pt_count: int = h[5]
		if pt_count < 2 or first_pt < 0 or first_pt + pt_count > n_road_pts:
			continue
		var pts := PackedVector2Array()
		pts.resize(pt_count)
		for k in range(pt_count):
			pts[k] = Vector2(rx[first_pt + k], rz[first_pt + k])
		roads.append({
			"name": _name(h[0]),
			"cls": h[1],
			"lanes": h[2],
			"flags": h[3],
			"pts": pts,
		})

	# Building table
	var b_headers: Array = []
	b_headers.resize(n_buildings)
	for i in range(n_buildings):
		var name_off := sp.get_32()
		var kind := sp.get_u8()
		var tile := sp.get_u8()
		var levels := sp.get_u16()
		var height := sp.get_float()
		var first_pt := sp.get_u32()
		var pt_count := sp.get_u32()
		b_headers[i] = [name_off, kind, tile, levels, height, first_pt, pt_count]
	var bx := PackedFloat32Array()
	var bz := PackedFloat32Array()
	bx.resize(n_build_pts)
	bz.resize(n_build_pts)
	for i in range(n_build_pts):
		bx[i] = sp.get_float()
		bz[i] = sp.get_float()
	for i in range(n_buildings):
		var h: Array = b_headers[i]
		var first_pt: int = h[5]
		var pt_count: int = h[6]
		if pt_count < 3 or first_pt < 0 or first_pt + pt_count > n_build_pts:
			continue
		var pts := PackedVector2Array()
		pts.resize(pt_count)
		var cx := 0.0
		var cz := 0.0
		for k in range(pt_count):
			var px := bx[first_pt + k]
			var pz := bz[first_pt + k]
			pts[k] = Vector2(px, pz)
			cx += px
			cz += pz
		cx /= pt_count
		cz /= pt_count
		var height: float = h[4]
		if height < 2.0 or height > 400.0:
			height = 10.0
		buildings.append({
			"name": _name(h[0]), "kind": h[1], "tile": clampi(h[2], 0, 7),
			"levels": h[3], "height": height, "pts": pts, "cx": cx, "cz": cz,
		})

	# Water table
	var w_headers: Array = []
	w_headers.resize(n_waters)
	for i in range(n_waters):
		var first_pt := sp.get_u32()
		var pt_count := sp.get_u32()
		w_headers[i] = [first_pt, pt_count]
	var wx := PackedFloat32Array()
	var wz := PackedFloat32Array()
	wx.resize(n_water_pts)
	wz.resize(n_water_pts)
	for i in range(n_water_pts):
		wx[i] = sp.get_float()
		wz[i] = sp.get_float()
	for i in range(n_waters):
		var h: Array = w_headers[i]
		var first_pt: int = h[0]
		var pt_count: int = h[1]
		if pt_count < 3 or first_pt < 0 or first_pt + pt_count > n_water_pts:
			continue
		var pts := PackedVector2Array()
		pts.resize(pt_count)
		for k in range(pt_count):
			pts[k] = Vector2(wx[first_pt + k], wz[first_pt + k])
		waters.append({"pts": pts})

	_build_collision_grid()
	return true

func _name(off: int) -> String:
	if off < 0 or off >= _names_buf.size():
		return ""
	if _name_cache.has(off):
		return _name_cache[off]
	var end := off
	while end < _names_buf.size() and _names_buf[end] != 0:
		end += 1
	var s := _names_buf.slice(off, end).get_string_from_utf8()
	_name_cache[off] = s
	return s

func _build_collision_grid() -> void:
	_grid.clear()
	for i in range(buildings.size()):
		var b: Dictionary = buildings[i]
		var bb_min := Vector2(1e9, 1e9)
		var bb_max := Vector2(-1e9, -1e9)
		for p in b["pts"]:
			bb_min = bb_min.min(p)
			bb_max = bb_max.max(p)
		var x0 := int(floor(bb_min.x / GRID_CELL))
		var x1 := int(floor(bb_max.x / GRID_CELL))
		var z0 := int(floor(bb_min.y / GRID_CELL))
		var z1 := int(floor(bb_max.y / GRID_CELL))
		for gz in range(z0, z1 + 1):
			for gx in range(x0, x1 + 1):
				var key := Vector2i(gx, gz)
				if not _grid.has(key):
					_grid[key] = []
				_grid[key].append(i)

func is_inside_building(x: float, z: float) -> bool:
	var key := Vector2i(int(floor(x / GRID_CELL)), int(floor(z / GRID_CELL)))
	if not _grid.has(key):
		return false
	var p := Vector2(x, z)
	for idx in _grid[key]:
		if Geometry2D.is_point_in_polygon(p, buildings[idx]["pts"]):
			return true
	return false

func in_bounds(x: float, z: float) -> bool:
	return x >= min_x + 2.0 and x <= max_x - 2.0 and z >= min_z + 2.0 and z <= max_z - 2.0

func clamp_to_bounds(x: float, z: float) -> Vector2:
	return Vector2(clampf(x, min_x + 2.0, max_x - 2.0), clampf(z, min_z + 2.0, max_z - 2.0))

func nearest_road_point(x: float, z: float, max_dist: float = 80.0) -> Dictionary:
	var q := Vector2(x, z)
	var best_d2 := max_dist * max_dist
	var best: Dictionary = {}
	for rd in roads:
		if not drivable(rd["cls"]):
			continue
		var pts: PackedVector2Array = rd["pts"]
		if pts.size() < 2:
			continue
		for i in range(pts.size() - 1):
			var a := pts[i]
			var b := pts[i + 1]
			var ab := b - a
			var len2 := ab.length_squared()
			if len2 < 1e-6:
				continue
			var t := clampf((q - a).dot(ab) / len2, 0.0, 1.0)
			var p := a + ab * t
			var d2 := p.distance_squared_to(q)
			if d2 < best_d2:
				best_d2 = d2
				best = {
					"pos": p, "dir": ab.normalized(), "dist": sqrt(d2),
					"road_name": rd["name"], "cls": rd["cls"],
				}
	return best

func nearest_road_name(x: float, z: float, max_dist: float = 45.0) -> String:
	var info := nearest_road_point(x, z, max_dist)
	if info.is_empty():
		return ""
	var n: String = info["road_name"]
	if n == "":
		return "Unnamed street"
	return n

func nearest_water_dist(x: float, z: float) -> float:
	var q := Vector2(x, z)
	var best := 1e9
	for w in waters:
		for p in w["pts"]:
			var d := q.distance_squared_to(p)
			if d < best:
				best = d
	return sqrt(best)
