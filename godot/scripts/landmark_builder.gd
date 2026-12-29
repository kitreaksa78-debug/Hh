class_name PPKLandmarkBuilder
extends Node3D
## Builds Phnom Penh's real landmarks at their OpenStreetMap / verified coordinates.
## Uses imported .glb temple models plus procedural Khmer architecture (tiered roofs,
## golden finials, glass towers, Central Market dome, Olympic Stadium, Independence Monument).

var map_data: PPKMapData
var _mat_cache: Dictionary = {}

const GOLD_TEMPLE := "res://assets/models/buildings/golden-temple.glb"
const BAYON_TEMPLE := "res://assets/models/buildings/bayon-temple-face-tower.glb"

func build(map: PPKMapData, specs: Array) -> void:
	map_data = map
	for lm in specs:
		var p := map_data.world_from_lat_lon(lm["lat"], lm["lon"])
		var root := Node3D.new()
		root.name = "LM_" + String(lm["name"]).replace(" ", "_").replace("(", "").replace(")", "").replace("-", "_")
		root.position = Vector3(p.x, 0.0, p.y)
		root.rotation.y = float(lm.get("yaw", 0.0))
		add_child(root)
		var top := _build_one(root, lm)
		if lm.get("dest", false):
			_add_label(root, lm["name"], top)

func _mat(color: Color, rough: float = 0.8, metal: float = 0.0) -> StandardMaterial3D:
	var key := "%s|%.2f|%.2f" % [color.to_html(), rough, metal]
	if _mat_cache.has(key):
		return _mat_cache[key]
	var m := StandardMaterial3D.new()
	m.albedo_color = color
	m.roughness = rough
	m.metallic = metal
	_mat_cache[key] = m
	return m

func _glass_mat(height: float, tint: Color = Color(0.82, 0.90, 1.0)) -> StandardMaterial3D:
	var m := StandardMaterial3D.new()
	m.albedo_texture = load("res://assets/textures/glass_facade_albedo.png")
	m.albedo_color = tint
	m.uv1_scale = Vector3(2.0, maxf(2.0, height / 6.0), 2.0)
	m.roughness = 0.14
	m.metallic = 0.65
	m.metallic_specular = 0.8
	return m

func _gold() -> StandardMaterial3D:
	return _mat(Color(0.95, 0.72, 0.20), 0.30, 0.65)

func _roof_gold() -> StandardMaterial3D:
	return _mat(Color(0.88, 0.55, 0.14), 0.45, 0.45)

func _box(parent: Node3D, base: Vector3, size: Vector3, mat: Material, rot_y: float = 0.0) -> MeshInstance3D:
	var m := BoxMesh.new()
	m.size = size
	var mi := MeshInstance3D.new()
	mi.mesh = m
	mi.material_override = mat
	mi.position = base + Vector3(0.0, size.y * 0.5, 0.0)
	mi.rotation.y = rot_y
	parent.add_child(mi)
	return mi

func _box_at(parent: Node3D, pos: Vector3, size: Vector3, mat: Material, rot_y: float = 0.0) -> MeshInstance3D:
	var m := BoxMesh.new()
	m.size = size
	var mi := MeshInstance3D.new()
	mi.mesh = m
	mi.material_override = mat
	mi.position = pos
	mi.rotation.y = rot_y
	parent.add_child(mi)
	return mi

func _cyl(parent: Node3D, base: Vector3, r_top: float, r_bot: float, height: float,
		mat: Material, segs: int = 12, rot_y: float = 0.0) -> MeshInstance3D:
	var m := CylinderMesh.new()
	m.top_radius = r_top
	m.bottom_radius = r_bot
	m.height = height
	m.radial_segments = segs
	m.rings = 1
	var mi := MeshInstance3D.new()
	mi.mesh = m
	mi.material_override = mat
	mi.position = base + Vector3(0.0, height * 0.5, 0.0)
	mi.rotation.y = rot_y
	parent.add_child(mi)
	return mi

func _sphere(parent: Node3D, center: Vector3, radius: float, y_scale: float, mat: Material) -> MeshInstance3D:
	var m := SphereMesh.new()
	m.radius = radius
	m.height = radius * 2.0 * y_scale
	m.radial_segments = 20
	m.rings = 10
	var mi := MeshInstance3D.new()
	mi.mesh = m
	mi.material_override = mat
	mi.position = center
	parent.add_child(mi)
	return mi

func _glb(parent: Node3D, path: String, target_height: float, base: Vector3, rot_y: float = 0.0) -> Node3D:
	var node := PPKModelLib.instantiate_model(path, target_height)
	if node == null:
		return null
	node.position = base
	node.rotation.y = rot_y
	PPKModelLib.apply_shadows(node, true)
	parent.add_child(node)
	return node

func _add_label(root: Node3D, text: String, top: float) -> void:
	var lbl := Label3D.new()
	lbl.text = text
	lbl.font_size = 64
	lbl.pixel_size = 0.022
	lbl.outline_size = 12
	lbl.modulate = Color(1.0, 0.95, 0.74)
	lbl.outline_modulate = Color(0.10, 0.07, 0.02)
	lbl.billboard = BaseMaterial3D.BILLBOARD_ENABLED
	lbl.no_depth_test = true
	lbl.shaded = false
	lbl.position = Vector3(0.0, maxf(top + 4.0, 8.0), 0.0)
	lbl.visibility_range_end = 1100.0
	var font := load("res://assets/fonts/NotoSans-Regular.ttf")
	if font != null:
		lbl.font = font
	root.add_child(lbl)

func _build_one(root: Node3D, lm: Dictionary) -> float:
	var t: String = lm["type"]
	match t:
		"independence": return _build_independence(root)
		"memorial": return _build_stupa(root, lm)
		"wat_phnom": return _build_wat_phnom(root)
		"wat": return _build_wat(root)
		"palace": return _build_palace(root)
		"museum": return _build_museum(root)
		"market": return _build_market(root, lm)
		"stadium": return _build_stadium(root)
		"tower": return _build_tower(root, lm)
		"hotel": return _build_hotel(root)
		"mall": return _build_mall(root)
		"station": return _build_station(root)
		"hall": return _build_hall(root)
		"colonial", "gov": return _build_colonial(root, lm)
		"flag": return _build_flag(root)
		"fountain": return _build_fountain(root, lm)
		"plaza", "monument": return _build_plaza(root, lm)
		"house": return _build_night_market(root)
		"pavilion": return _build_pavilion(root)
		"pier": return _build_pier(root)
		"airport": return _build_airport(root)
		"mountain": return _build_mountain(root)
		_: return _build_stupa(root, lm)

# ---------------------------------------------------------------- landmark models
func _build_independence(root: Node3D) -> float:
	var stone := _mat(Color(0.76, 0.71, 0.63), 0.9)
	var dark := _mat(Color(0.52, 0.48, 0.42), 0.9)
	var laterite := _mat(Color(0.54, 0.22, 0.17), 0.85)
	var laterite_dark := _mat(Color(0.40, 0.15, 0.12), 0.9)
	var gold := _gold()
	_cyl(root, Vector3.ZERO, 26.0, 26.0, 0.25, stone, 40)
	_cyl(root, Vector3(0, 0.25, 0), 15.0, 15.0, 0.9, laterite_dark, 24)
	_cyl(root, Vector3(0, 1.15, 0), 11.5, 11.5, 1.0, stone, 24)
	_cyl(root, Vector3(0, 2.15, 0), 8.8, 9.8, 1.1, laterite, 24)
	_box(root, Vector3(0, 3.25, 0), Vector3(8.2, 10.2, 8.2), laterite)
	for k in range(4):
		var rot := float(k) * PI * 0.5
		var off := Vector3(0, 0, 6.2).rotated(Vector3.UP, rot)
		_box(root, Vector3(off.x, 3.6, off.z), Vector3(6.4, 9.4, 4.0), laterite, rot)
		var arch := Vector3(0, 0, 6.9).rotated(Vector3.UP, rot)
		_box(root, Vector3(arch.x, 4.0, arch.z), Vector3(2.8, 4.6, 1.6), dark, rot)
		var step := Vector3(0, 0, 11.4).rotated(Vector3.UP, rot)
		_box(root, Vector3(step.x, 0.0, step.z), Vector3(5.0, 1.1, 3.4), stone, rot)
	_box(root, Vector3(0, 13.45, 0), Vector3(10.6, 0.8, 10.6), stone)
	_cyl(root, Vector3(0, 14.25, 0), 5.4, 4.2, 2.4, laterite, 8)
	_cyl(root, Vector3(0, 16.65, 0), 4.0, 5.2, 1.9, stone, 8)
	_cyl(root, Vector3(0, 18.55, 0), 0.35, 4.0, 6.8, laterite_dark, 8)
	_cyl(root, Vector3(0, 25.35, 0), 0.28, 1.5, 3.6, gold, 8)
	_sphere(root, Vector3(0, 29.4, 0), 0.65, 1.0, gold)
	return 30.5

func _build_stupa(root: Node3D, lm: Dictionary) -> float:
	var name: String = lm["name"]
	var rad := 9.0 if name.find("Sihanouk") >= 0 else 6.0
	var stone := _mat(Color(0.78, 0.72, 0.62), 0.9)
	var laterite := _mat(Color(0.48, 0.20, 0.15), 0.88)
	_cyl(root, Vector3.ZERO, rad, rad, 0.3, stone, 20)
	_cyl(root, Vector3(0, 0.3, 0), rad * 0.55, rad * 0.62, 1.6, stone, 20)
	_cyl(root, Vector3(0, 1.9, 0), rad * 0.34, rad * 0.5, rad * 0.9, laterite, 12)
	_cyl(root, Vector3(0, 1.9 + rad * 0.9, 0), 0.15, rad * 0.34, rad * 1.3, laterite, 12)
	_cyl(root, Vector3(0, 1.9 + rad * 2.2, 0), 0.12, 0.8, 2.4, _gold(), 10)
	return 1.9 + rad * 2.2 + 3.0

func _build_wat_phnom(root: Node3D) -> float:
	var grass := _mat(Color(0.22, 0.44, 0.18), 1.0)
	var stone := _mat(Color(0.72, 0.68, 0.58), 0.92)
	_cyl(root, Vector3.ZERO, 20.0, 46.0, 12.0, grass, 24)
	_cyl(root, Vector3(0, 11.9, 0), 21.0, 21.5, 0.6, stone, 24)
	# stairway on the east side
	_box(root, Vector3(24.0, 0.0, 0.0), Vector3(36.0, 0.9, 7.0), stone, 0.0)
	_glb(root, GOLD_TEMPLE, 19.0, Vector3(0, 12.5, 0))
	_cyl(root, Vector3(0, 12.5, 0), 2.2, 3.0, 4.0, _mat(Color(0.85, 0.68, 0.3), 0.8), 8)
	_cyl(root, Vector3(0, 16.5, 0), 0.15, 1.4, 8.0, _gold(), 8)
	return 34.0

func _build_wat(root: Node3D) -> float:
	var stone := _mat(Color(0.76, 0.72, 0.63), 0.92)
	var white := _mat(Color(0.93, 0.90, 0.82), 0.9)
	_box(root, Vector3.ZERO, Vector3(28, 1.1, 34), stone)
	_box(root, Vector3(0, 1.1, 0), Vector3(20, 0.6, 24), white)
	_glb(root, GOLD_TEMPLE, 17.0, Vector3(0, 1.7, 0))
	# courtyard gate pillars
	for sx in [-10.0, 10.0]:
		_cyl(root, Vector3(sx, 0.0, 16.0), 0.45, 0.55, 5.0, _mat(Color(0.88, 0.70, 0.35), 0.8), 8)
		_sphere(root, Vector3(sx, 5.5, 16.0), 0.55, 1.0, _gold())
	return 21.0

func _build_palace(root: Node3D) -> float:
	var cream := _mat(Color(0.93, 0.88, 0.74), 0.9)
	var gold := _gold()
	var roof := _roof_gold()
	_box(root, Vector3.ZERO, Vector3(74, 2.2, 46), cream)
	_box(root, Vector3(0, 2.2, 0), Vector3(62, 1.4, 34), cream)
	_glb(root, GOLD_TEMPLE, 28.0, Vector3(0, 3.6, 3.0))
	_glb(root, GOLD_TEMPLE, 19.0, Vector3(-25, 3.6, 10.0), 0.0)
	_glb(root, GOLD_TEMPLE, 17.0, Vector3(25, 3.6, 10.0), 0.0)
	_glb(root, GOLD_TEMPLE, 22.0, Vector3(0, 3.6, -13.0), PI)
	for sx in [-17.0, 17.0]:
		for sz in [-9.0, 9.0]:
			_cyl(root, Vector3(sx, 3.6, sz), 0.9, 1.2, 5.0, roof, 8)
			_cyl(root, Vector3(sx, 8.6, sz), 0.12, 0.9, 7.5, gold, 8)
	# enclosure wall
	_box(root, Vector3(0, 0, 26), Vector3(76, 3.2, 1.3), cream)
	_box(root, Vector3(0, 0, -26), Vector3(76, 3.2, 1.3), cream)
	_box(root, Vector3(38, 0, 0), Vector3(1.3, 3.2, 52), cream)
	_box(root, Vector3(-38, 0, 0), Vector3(1.3, 3.2, 52), cream)
	return 33.0

func _build_museum(root: Node3D) -> float:
	var red := _mat(Color(0.56, 0.20, 0.14), 0.88)
	var roof := _mat(Color(0.62, 0.24, 0.16), 0.85)
	var sandstone := _mat(Color(0.80, 0.70, 0.52), 0.9)
	var gold := _gold()
	_box(root, Vector3.ZERO, Vector3(44, 10.0, 26), red)
	_box(root, Vector3(0, 10.0, 0), Vector3(46, 0.8, 28), roof)
	_box(root, Vector3(0, 11.5, 0), Vector3(36, 0.8, 22), roof)
	_box(root, Vector3(0, 13.0, 0), Vector3(25, 0.8, 16), roof)
	_box(root, Vector3(0, 14.5, 0), Vector3(13, 0.8, 9), roof)
	_cyl(root, Vector3(0, 15.3, 0), 0.15, 4.2, 4.5, gold, 8)
	for i in range(6):
		var x := -15.0 + float(i) * 6.0
		_cyl(root, Vector3(x, 0.0, 14.2), 0.36, 0.42, 9.0, sandstone, 8)
	_box(root, Vector3(0, 9.2, 14.0), Vector3(36, 0.7, 3.2), sandstone)
	return 20.0

func _build_market(root: Node3D, lm: Dictionary) -> float:
	var name: String = lm["name"]
	var s := 1.0 if name.find("Central") >= 0 else 0.72
	var yellow := _mat(Color(0.88, 0.70, 0.22), 0.88)
	var dome_col := _mat(Color(0.32, 0.50, 0.38), 0.6, 0.2)
	var gold := _gold()
	root.scale = Vector3(s, s, s)
	_box(root, Vector3.ZERO, Vector3(52, 8.0, 14), yellow)
	_box(root, Vector3.ZERO, Vector3(14, 8.0, 52), yellow)
	# corner shop wings
	for sx in [-17.0, 17.0]:
		for sz in [-17.0, 17.0]:
			_box(root, Vector3(sx, 0, sz), Vector3(12, 7.0, 12), yellow)
	_cyl(root, Vector3(0, 8.0, 0), 15.0, 15.0, 3.0, yellow, 24)
	_sphere(root, Vector3(0, 19.0, 0), 13.5, 0.82, dome_col)
	_cyl(root, Vector3(0, 28.0, 0), 0.15, 2.0, 6.0, gold, 10)
	_cyl(root, Vector3(0, 0.0, 0), 17.0, 17.0, 0.35, _mat(Color(0.7, 0.65, 0.56), 0.92), 24)
	return 34.0 * s

func _build_stadium(root: Node3D) -> float:
	var concrete := _mat(Color(0.78, 0.77, 0.72), 0.9)
	var roof := _mat(Color(0.88, 0.86, 0.80), 0.75)
	var green := _mat(Color(0.20, 0.48, 0.20), 0.95)
	_cyl(root, Vector3.ZERO, 58.0, 60.0, 11.0, concrete, 40)
	var tor := TorusMesh.new()
	tor.inner_radius = 38.0
	tor.outer_radius = 60.0
	tor.rings = 40
	tor.ring_segments = 64
	var rim := MeshInstance3D.new()
	rim.mesh = tor
	rim.material_override = roof
	rim.position = Vector3(0, 11.8, 0)
	rim.scale = Vector3(1.0, 0.22, 1.0)
	root.add_child(rim)
	_cyl(root, Vector3(0, 0.0, 0), 37.0, 37.0, 0.3, green, 40)
	for k in range(4):
		var ang := float(k) * PI * 0.5 + PI * 0.25
		var px := cos(ang) * 54.0
		var pz := sin(ang) * 54.0
		_cyl(root, Vector3(px, 0, pz), 0.5, 0.7, 38.0, concrete, 8)
		_box_at(root, Vector3(px, 38.5, pz), Vector3(7, 2.2, 3.2), _mat(Color(0.9, 0.92, 0.95), 0.4, 0.4), -ang)
	return 14.0

func _build_tower(root: Node3D, lm: Dictionary) -> float:
	var h: float = lm.get("height", 80.0)
	if h <= 0.0:
		h = 80.0
	var podium := _mat(Color(0.72, 0.74, 0.76), 0.75, 0.15)
	var glass := _glass_mat(h, Color(0.80, 0.89, 1.0))
	var stone := _mat(Color(0.62, 0.62, 0.64), 0.8)
	_box(root, Vector3.ZERO, Vector3(30, 8.0, 30), podium)
	var name: String = lm["name"]
	if name.find("Twin") >= 0:
		var gh := _glass_mat(h, Color(0.80, 0.90, 0.98))
		_box(root, Vector3(-9, 8.0, 0), Vector3(14, h - 8.0, 14), gh)
		_box(root, Vector3(9, 8.0, 0), Vector3(14, h - 8.0, 14), gh)
		_box_at(root, Vector3(-9, h + 1.5, 0), Vector3(9, 3.0, 9), glass)
		_box_at(root, Vector3(9, h + 1.5, 0), Vector3(9, 3.0, 9), glass)
		return h + 5.0
	var w := 22.0 if h > 100.0 else 19.0
	if name.find("Vattanac") >= 0:
		_cyl(root, Vector3(0, 8.0, 0), 10.0, 12.5, h - 8.0, glass, 20)
		_cyl(root, Vector3(0, h, 0), 7.5, 10.0, 4.0, glass, 20)
		_box_at(root, Vector3(0, h + 7.0, 0), Vector3(10, 2.5, 10), glass)
		_cyl(root, Vector3(0, h + 8.2, 0), 0.25, 0.8, 12.0, stone, 8)
		return h + 21.0
	_box(root, Vector3(0, 8.0, 0), Vector3(w, h - 8.0, w), glass)
	_box_at(root, Vector3(0, h + 2.0, 0), Vector3(w * 0.65, 4.0, w * 0.65), glass)
	_cyl(root, Vector3(0, h + 4.0, 0), 0.25, 0.75, 9.0, stone, 8)
	# facade vertical fins
	var fin := _mat(Color(0.86, 0.88, 0.9), 0.5, 0.4)
	for sx in [-w * 0.5, w * 0.5]:
		for k in range(3):
			_box(root, Vector3(sx, 8.0, -w * 0.3 + float(k) * w * 0.3), Vector3(0.5, h - 8.0, 0.8), fin)
	return h + 14.0

func _build_hotel(root: Node3D) -> float:
	var gold := _mat(Color(0.72, 0.58, 0.30), 0.4, 0.45)
	var glass := _glass_mat(56.0, Color(0.86, 0.72, 0.46))
	var cream := _mat(Color(0.86, 0.80, 0.66), 0.85)
	_box(root, Vector3.ZERO, Vector3(64, 11.0, 40), cream)
	_box(root, Vector3(-16, 11.0, 0), Vector3(20, 52.0, 16), glass)
	_box(root, Vector3(16, 11.0, 0), Vector3(20, 52.0, 16), glass)
	_box_at(root, Vector3(-16, 66.0, 0), Vector3(15, 4.0, 12), gold)
	_box_at(root, Vector3(16, 66.0, 0), Vector3(15, 4.0, 12), gold)
	_cyl(root, Vector3(0, 11.0, 0), 5.0, 6.0, 34.0, glass, 16)
	_sphere(root, Vector3(0, 49.0, 0), 6.0, 0.65, gold)
	return 70.0

func _build_mall(root: Node3D) -> float:
	var wall := _mat(Color(0.86, 0.85, 0.82), 0.8)
	var glass := _glass_mat(15.0, Color(0.72, 0.86, 0.95))
	var red := _mat(Color(0.68, 0.12, 0.12), 0.6)
	_box(root, Vector3.ZERO, Vector3(86, 15.0, 52), wall)
	_box(root, Vector3(0, 15.0, 0), Vector3(88, 1.2, 54), _mat(Color(0.55, 0.56, 0.58), 0.8))
	_box(root, Vector3(0, 0.0, 26.2), Vector3(30, 12.0, 0.8), glass)
	_box_at(root, Vector3(0, 15.8, 26.4), Vector3(26, 4.5, 0.8), red)
	for sx in [-28.0, 28.0]:
		_box(root, Vector3(sx, 0.0, 26.2), Vector3(14, 8.0, 0.8), glass)
	return 18.0

func _build_station(root: Node3D) -> float:
	var cream := _mat(Color(0.90, 0.82, 0.58), 0.88)
	var roof := _mat(Color(0.62, 0.22, 0.15), 0.85)
	_box(root, Vector3.ZERO, Vector3(54, 9.0, 22), cream)
	_box(root, Vector3(0, 9.0, 0), Vector3(58, 1.2, 26), roof)
	_box(root, Vector3(0, 0.0, 12), Vector3(9, 23.0, 9), cream)
	_box_at(root, Vector3(0, 24.0, 12), Vector3(10.5, 1.5, 10.5), roof)
	# clock face
	var face := _cyl(root, Vector3(0, 0, 0), 2.6, 2.6, 0.2, _mat(Color(0.95, 0.94, 0.88), 0.5), 20, 0.0)
	face.position = Vector3(0, 20.0, 16.6)
	face.rotation.x = PI * 0.5
	_box(root, Vector3(0, 0.0, -16), Vector3(96, 0.5, 9.0), _mat(Color(0.5, 0.5, 0.52), 0.8))
	for i in range(8):
		var x := -42.0 + float(i) * 12.0
		_cyl(root, Vector3(x, 0.0, -12.0), 0.25, 0.25, 4.8, cream, 8)
	return 26.0

func _build_hall(root: Node3D) -> float:
	var white := _mat(Color(0.92, 0.90, 0.84), 0.85)
	var roof := _mat(Color(0.70, 0.42, 0.20), 0.75)
	_box(root, Vector3.ZERO, Vector3(32, 12.0, 20), white)
	_sphere(root, Vector3(0, 13.0, 0), 15.0, 0.45, roof)
	_cyl(root, Vector3(0, 18.0, 0), 0.15, 1.2, 4.0, _gold(), 8)
	for i in range(7):
		_cyl(root, Vector3(-13.5 + float(i) * 4.5, 0, 10.8), 0.3, 0.34, 11.5, white, 8)
	return 22.0

func _build_colonial(root: Node3D, lm: Dictionary) -> float:
	var name: String = lm["name"]
	var cream := _mat(Color(0.93, 0.87, 0.70), 0.88)
	var roof := _mat(Color(0.64, 0.24, 0.16), 0.85)
	var dark := _mat(Color(0.10, 0.13, 0.17), 0.4)
	var w := 42.0 if lm["type"] == "gov" else 34.0
	var d := 26.0 if lm["type"] == "gov" else 20.0
	var h := 11.0
	_box(root, Vector3.ZERO, Vector3(w, h, d), cream)
	# hipped roof using a 4-sided cylinder scaled
	var roof_h := 5.0
	var roof_mesh := CylinderMesh.new()
	roof_mesh.top_radius = 0.4
	roof_mesh.bottom_radius = maxf(w, d) * 0.62
	roof_mesh.height = roof_h
	roof_mesh.radial_segments = 4
	roof_mesh.rings = 1
	var roof_mi := MeshInstance3D.new()
	roof_mi.mesh = roof_mesh
	roof_mi.material_override = roof
	roof_mi.position = Vector3(0, h + roof_h * 0.5, 0)
	roof_mi.rotation.y = PI * 0.25
	roof_mi.scale = Vector3(1.0, 1.0, d / w)
	root.add_child(roof_mi)
	# cornice and front windows
	_box(root, Vector3(0, h - 0.6, 0), Vector3(w + 1.5, 0.8, d + 1.5), cream)
	var count := int(w / 5.0)
	for i in range(count):
		var x := -w * 0.5 + 3.0 + float(i) * ((w - 6.0) / maxf(1.0, float(count - 1)))
		for row in range(2):
			_box_at(root, Vector3(x, 3.2 + float(row) * 4.0, d * 0.5 + 0.15), Vector3(1.6, 2.2, 0.3), dark)
	if lm["type"] == "gov" or name.find("Post") >= 0:
		for i in range(6):
			var x := -w * 0.35 + float(i) * (w * 0.7 / 5.0)
			_cyl(root, Vector3(x, 0.0, d * 0.5 + 2.2), 0.35, 0.4, 8.5, cream, 10)
		_box_at(root, Vector3(0, 8.8, d * 0.5 + 2.0), Vector3(w * 0.8, 0.8, 3.2), cream)
	return h + roof_h

func _build_flag(root: Node3D) -> float:
	var pole := _mat(Color(0.82, 0.83, 0.85), 0.4, 0.5)
	_cyl(root, Vector3.ZERO, 0.10, 0.18, 23.0, pole, 10)
	var flag := QuadMesh.new()
	flag.size = Vector2(4.4, 2.8)
	var mat := StandardMaterial3D.new()
	mat.albedo_texture = load("res://assets/textures/cambodian_flag.png")
	mat.cull_mode = BaseMaterial3D.CULL_DISABLED
	mat.roughness = 0.8
	var mi := MeshInstance3D.new()
	mi.mesh = flag
	mi.material_override = mat
	mi.position = Vector3(2.25, 21.2, 0.0)
	root.add_child(mi)
	return 26.0

func _build_fountain(root: Node3D, lm: Dictionary) -> float:
	var stone := _mat(Color(0.76, 0.72, 0.64), 0.9)
	var water := _mat(Color(0.16, 0.46, 0.58), 0.12, 0.25)
	var r: float = maxf(10.0, maxf(lm["clear_x"], lm["clear_z"]) * 0.8)
	_cyl(root, Vector3.ZERO, r, r, 0.25, stone, 24)
	_cyl(root, Vector3(0, 0.25, 0), 5.2, 5.6, 0.65, stone, 24)
	_cyl(root, Vector3(0, 0.62, 0), 4.8, 4.8, 0.25, water, 24)
	_cyl(root, Vector3(0, 0.8, 0), 0.55, 0.8, 2.4, stone, 12)
	_sphere(root, Vector3(0, 3.6, 0), 0.8, 1.2, _mat(Color(0.8, 0.84, 0.88), 0.15, 0.3))
	return 7.0

func _build_plaza(root: Node3D, lm: Dictionary) -> float:
	var stone := _mat(Color(0.74, 0.72, 0.66), 0.92)
	var green := _mat(Color(0.22, 0.45, 0.20), 1.0)
	var r: float = maxf(8.0, maxf(lm["clear_x"], lm["clear_z"]) * 0.85)
	_cyl(root, Vector3.ZERO, r, r, 0.22, stone, 28)
	_cyl(root, Vector3(0, 0.22, 0), r * 0.72, r * 0.72, 0.12, green, 24)
	match String(lm["type"]):
		"monument":
			_cyl(root, Vector3(0, 0.34, 0), 2.2, 2.8, 1.4, stone, 8)
			_cyl(root, Vector3(0, 1.74, 0), 0.8, 2.2, 6.0, _mat(Color(0.55, 0.22, 0.17), 0.85), 8)
			_sphere(root, Vector3(0, 8.2, 0), 0.5, 1.0, _gold())
			return 9.5
		"plaza":
			if String(lm["name"]).find("Clock") >= 0:
				_cyl(root, Vector3.ZERO, 2.2, 2.2, 0.3, _mat(Color(0.92, 0.92, 0.9), 0.7), 24)
				_cyl(root, Vector3(0, 0.3, 0), 1.8, 1.8, 0.2, _mat(Color(0.15, 0.25, 0.4), 0.5), 24)
			return 1.0
	return 1.5

func _build_night_market(root: Node3D) -> float:
	var roof_cols := [
		_mat(Color(0.72, 0.16, 0.14), 0.8), _mat(Color(0.16, 0.34, 0.62), 0.8),
		_mat(Color(0.82, 0.64, 0.18), 0.8), _mat(Color(0.18, 0.48, 0.32), 0.8),
	]
	var wall := _mat(Color(0.86, 0.82, 0.72), 0.9)
	for i in range(6):
		var x := -17.5 + float(i) * 7.0
		_box(root, Vector3(x, 0, 0), Vector3(5.2, 3.0, 4.2), wall)
		_box(root, Vector3(x, 3.0, 0), Vector3(6.0, 0.5, 5.0), roof_cols[i % roof_cols.size()])
		_box_at(root, Vector3(x, 1.2, 2.3), Vector3(3.6, 0.7, 0.2), _mat(Color(0.95, 0.85, 0.45), 0.5))
		# hanging lanterns
		_sphere(root, Vector3(x - 2.2, 3.9, 2.6), 0.32, 1.0, _mat(Color(0.95, 0.35, 0.2), 0.4))
	return 5.5

func _build_pavilion(root: Node3D) -> float:
	var stone := _mat(Color(0.8, 0.76, 0.68), 0.9)
	var white := _mat(Color(0.93, 0.91, 0.85), 0.85)
	var roof := _mat(Color(0.68, 0.26, 0.17), 0.8)
	_box(root, Vector3.ZERO, Vector3(14, 0.8, 14), stone)
	for sx in [-5.0, 5.0]:
		for sz in [-5.0, 5.0]:
			_cyl(root, Vector3(sx, 0.8, sz), 0.35, 0.4, 5.0, white, 8)
	_cyl(root, Vector3(0, 5.8, 0), 0.15, 10.5, 4.5, roof, 4, PI * 0.25)
	return 11.0

func _build_pier(root: Node3D) -> float:
	var wood := _mat(Color(0.46, 0.32, 0.20), 0.88)
	var white := _mat(Color(0.92, 0.9, 0.84), 0.85)
	var roof := _mat(Color(0.55, 0.2, 0.14), 0.82)
	_box(root, Vector3(0, 0.0, 0), Vector3(14, 0.6, 54), wood)
	for i in range(5):
		var z := -22.0 + float(i) * 11.0
		for sx in [-6.0, 6.0]:
			_cyl(root, Vector3(sx, -1.0, z), 0.32, 0.32, 3.2, wood, 8)
	for sx in [-5.0, 5.0]:
		for i in range(2):
			_cyl(root, Vector3(sx, 0.6, -8.0 + float(i) * 12.0), 0.22, 0.26, 4.0, white, 8)
	_box(root, Vector3(0, 4.6, 2), Vector3(13, 0.5, 22), roof)
	return 6.5

func _build_airport(root: Node3D) -> float:
	var dark := _mat(Color(0.17, 0.18, 0.20), 0.95)
	var white := _mat(Color(0.92, 0.91, 0.88), 0.75)
	var glass := _glass_mat(14.0, Color(0.55, 0.76, 0.88))
	var line := _mat(Color(0.92, 0.92, 0.88), 0.8)
	_box_at(root, Vector3(0, 0.05, 0), Vector3(1300, 0.12, 46), dark)
	for i in range(14):
		var z := -20.0 + float(i) * 3.0
		_box_at(root, Vector3(0, 0.14, z), Vector3(1200, 0.05, 0.5), line)
	_box(root, Vector3(-130, 0, 60), Vector3(150, 14, 42), white)
	_box(root, Vector3(-130, 0, 38), Vector3(120, 11, 4), glass)
	_cyl(root, Vector3(-60, 0, 55), 2.8, 3.6, 32.0, white, 12)
	_box_at(root, Vector3(-60, 34.0, 55), Vector3(9.0, 4.0, 9.0), glass)
	_cyl(root, Vector3(-60, 36.0, 55), 0.12, 0.2, 7.0, white, 6)
	return 44.0

func _build_mountain(root: Node3D) -> float:
	var green := _mat(Color(0.16, 0.34, 0.16), 1.0)
	_cyl(root, Vector3.ZERO, 30.0, 260.0, 95.0, green, 10)
	return 98.0
