class_name PPKNavigation
extends RefCounted
## Route planner over the real Phnom Penh OpenStreetMap road network.
## Builds an AStar3D graph on the largest connected road component and projects
## start/destination onto the closest road segment so routes reach every landmark.

var map_data: PPKMapData
var astar := AStar3D.new()
var node_positions: Array = []      # id -> Vector2
var node_comp: PackedInt32Array = PackedInt32Array()
var main_comp: int = 0
var main_segments: Array = []       # [a_id, b_id] in the main component
var route_points: PackedVector2Array = PackedVector2Array()
var route_length: float = 0.0
var route_node: MeshInstance3D = null
var dest_marker: Node3D = null

const ROUTE_Y := 0.42
const JOIN_RADIUS := 12.0

func build(map: PPKMapData) -> void:
	map_data = map
	astar.clear()
	node_positions.clear()
	main_segments.clear()
	var key_to_id: Dictionary = {}
	var all_segments: Array = []

	for rd in map_data.roads:
		if not PPKMapData.drivable(rd["cls"]):
			continue
		var pts: PackedVector2Array = rd["pts"]
		if pts.size() < 2:
			continue
		var prev_id := -1
		for p in pts:
			var key := Vector2i(roundi(p.x), roundi(p.y))
			var id: int
			if key_to_id.has(key):
				id = key_to_id[key]
			else:
				id = node_positions.size()
				key_to_id[key] = id
				node_positions.append(p)
				astar.add_point(id, Vector3(p.x, 0.0, p.y))
			if prev_id >= 0 and prev_id != id:
				var w: float = (node_positions[prev_id] as Vector2).distance_to(p)
				if w > 0.01 and not astar.are_points_connected(prev_id, id):
					astar.connect_points(prev_id, id, true)
				all_segments.append([prev_id, id])
			prev_id = id

	# Join nearby road nodes (intersections that are a few metres apart).
	var buckets: Dictionary = {}
	for id in range(node_positions.size()):
		var p: Vector2 = node_positions[id]
		var bk := Vector2i(int(floor(p.x / 16.0)), int(floor(p.y / 16.0)))
		if not buckets.has(bk):
			buckets[bk] = []
		buckets[bk].append(id)
	var join2 := JOIN_RADIUS * JOIN_RADIUS
	for id in range(node_positions.size()):
		var p: Vector2 = node_positions[id]
		var gx := int(floor(p.x / 16.0))
		var gz := int(floor(p.y / 16.0))
		for dz in range(-1, 2):
			for dx in range(-1, 2):
				var bk := Vector2i(gx + dx, gz + dz)
				if not buckets.has(bk):
					continue
				for other in buckets[bk]:
					if other == id or other < id or astar.are_points_connected(id, other):
						continue
					var q: Vector2 = node_positions[other]
					if p.distance_squared_to(q) <= join2:
						astar.connect_points(id, other, true)

	# Connected components via AStar connections; keep the largest (city-wide) component.
	node_comp.resize(node_positions.size())
	for i in range(node_comp.size()):
		node_comp[i] = -1
	var comp_sizes: Array = []
	var next_comp := 0
	for start in range(node_positions.size()):
		if node_comp[start] != -1:
			continue
		var stack: Array = [start]
		node_comp[start] = next_comp
		var count := 0
		while not stack.is_empty():
			var u: int = stack.pop_back()
			count += 1
			for v in astar.get_point_connections(u):
				if node_comp[v] == -1:
					node_comp[v] = next_comp
					stack.append(v)
		comp_sizes.append(count)
		next_comp += 1
	main_comp = 0
	var best_size := 0
	for c in range(comp_sizes.size()):
		if int(comp_sizes[c]) > best_size:
			best_size = int(comp_sizes[c])
			main_comp = c
	for seg in all_segments:
		var a: int = seg[0]
		var b: int = seg[1]
		if node_comp[a] == main_comp and node_comp[b] == main_comp:
			main_segments.append(seg)

func nearest_node(pos: Vector2, only_main: bool = false) -> int:
	var best := -1
	var best_d2 := 1e30
	for id in range(node_positions.size()):
		if only_main and node_comp[id] != main_comp:
			continue
		var p: Vector2 = node_positions[id]
		var d2 := p.distance_squared_to(pos)
		if d2 < best_d2:
			best_d2 = d2
			best = id
	return best

func _project_to_main(pos: Vector2) -> Dictionary:
	var best_d2 := 1e30
	var best: Dictionary = {}
	for seg in main_segments:
		var a: int = seg[0]
		var b: int = seg[1]
		var pa: Vector2 = node_positions[a]
		var pb: Vector2 = node_positions[b]
		var ab := pb - pa
		var len2 := ab.length_squared()
		if len2 < 0.01:
			continue
		var t := clampf((pos - pa).dot(ab) / len2, 0.0, 1.0)
		var proj := pa + ab * t
		var d2 := proj.distance_squared_to(pos)
		if d2 < best_d2:
			best_d2 = d2
			best = {"point": proj, "a": a, "b": b}
	return best

func _path_length(ids: PackedInt64Array) -> float:
	var total := 0.0
	for i in range(ids.size() - 1):
		var a: Vector2 = node_positions[ids[i]]
		var b: Vector2 = node_positions[ids[i + 1]]
		total += a.distance_to(b)
	return total

func get_route(from: Vector2, to: Vector2) -> PackedVector2Array:
	if node_positions.is_empty():
		return PackedVector2Array()
	if main_segments.is_empty():
		var a0 := nearest_node(from)
		var b0 := nearest_node(to)
		if a0 < 0 or b0 < 0:
			return PackedVector2Array()
		var ids0 := astar.get_id_path(a0, b0)
		var out0 := PackedVector2Array()
		for id in ids0:
			out0.append(node_positions[id])
		return out0

	var sp := _project_to_main(from)
	var dp := _project_to_main(to)
	if sp.is_empty() or dp.is_empty():
		return PackedVector2Array()
	var s_pt: Vector2 = sp["point"]
	var d_pt: Vector2 = dp["point"]
	var best_cost: float = 1e30
	var best_ids := PackedInt64Array()
	var s_candidates := [sp["a"], sp["b"]]
	var d_candidates := [dp["a"], dp["b"]]
	for s_id in s_candidates:
		for d_id in d_candidates:
			var ids := astar.get_id_path(int(s_id), int(d_id))
			if ids.is_empty():
				continue
			var cost: float = from.distance_to(s_pt) + s_pt.distance_to(node_positions[int(s_id)]) \
				+ _path_length(ids) + (node_positions[int(d_id)] as Vector2).distance_to(d_pt) + d_pt.distance_to(to)
			if cost < best_cost:
				best_cost = cost
				best_ids = ids
	if best_ids.is_empty():
		return PackedVector2Array()
	var out := PackedVector2Array()
	out.append(s_pt)
	for id in best_ids:
		var p: Vector2 = node_positions[id]
		if out.is_empty() or out[out.size() - 1].distance_to(p) > 0.35:
			out.append(p)
	if out.is_empty() or out[out.size() - 1].distance_to(d_pt) > 0.35:
		out.append(d_pt)
	return out

func set_route(from: Vector2, to: Vector2, parent: Node3D) -> float:
	route_points = get_route(from, to)
	route_length = 0.0
	for i in range(route_points.size() - 1):
		route_length += route_points[i].distance_to(route_points[i + 1])
	_draw_route(parent)
	_draw_marker(to, parent)
	return route_length

func clear_route() -> void:
	route_points = PackedVector2Array()
	route_length = 0.0
	if route_node != null and is_instance_valid(route_node):
		route_node.queue_free()
	route_node = null
	if dest_marker != null and is_instance_valid(dest_marker):
		dest_marker.queue_free()
	dest_marker = null

func _draw_route(parent: Node3D) -> void:
	if route_node != null and is_instance_valid(route_node):
		route_node.queue_free()
	route_node = null
	if route_points.size() < 2:
		return
	var verts := PackedVector3Array()
	var normals := PackedVector3Array()
	var colors := PackedColorArray()
	var half_w := 2.0
	for i in range(route_points.size() - 1):
		var a: Vector2 = route_points[i]
		var b: Vector2 = route_points[i + 1]
		var ab := b - a
		if ab.length() < 0.05:
			continue
		var side := Vector2(-ab.y, ab.x).normalized() * half_w
		var p0 := Vector3(a.x - side.x, ROUTE_Y, a.y - side.y)
		var p1 := Vector3(a.x + side.x, ROUTE_Y, a.y + side.y)
		var p2 := Vector3(b.x + side.x, ROUTE_Y, b.y + side.y)
		var p3 := Vector3(b.x - side.x, ROUTE_Y, b.y - side.y)
		for v in [p0, p2, p1, p0, p3, p2]:
			verts.append(v)
			normals.append(Vector3.UP)
			colors.append(Color(0.15, 0.85, 1.0, 1.0))
	var arrays := []
	arrays.resize(Mesh.ARRAY_MAX)
	arrays[Mesh.ARRAY_VERTEX] = verts
	arrays[Mesh.ARRAY_NORMAL] = normals
	arrays[Mesh.ARRAY_COLOR] = colors
	var mesh := ArrayMesh.new()
	mesh.add_surface_from_arrays(Mesh.PRIMITIVE_TRIANGLES, arrays)
	var mat := StandardMaterial3D.new()
	mat.shading_mode = BaseMaterial3D.SHADING_MODE_UNSHADED
	mat.vertex_color_use_as_albedo = true
	mat.cull_mode = BaseMaterial3D.CULL_DISABLED
	mat.no_depth_test = false
	route_node = MeshInstance3D.new()
	route_node.name = "RouteLine"
	route_node.mesh = mesh
	route_node.material_override = mat
	route_node.cast_shadow = GeometryInstance3D.SHADOW_CASTING_SETTING_OFF
	parent.add_child(route_node)

func _draw_marker(pos: Vector2, parent: Node3D) -> void:
	if dest_marker != null and is_instance_valid(dest_marker):
		dest_marker.queue_free()
	dest_marker = Node3D.new()
	dest_marker.name = "DestinationMarker"
	dest_marker.position = Vector3(pos.x, 0.0, pos.y)
	var beam_mesh := CylinderMesh.new()
	beam_mesh.top_radius = 1.6
	beam_mesh.bottom_radius = 1.6
	beam_mesh.height = 60.0
	beam_mesh.radial_segments = 12
	beam_mesh.rings = 1
	var beam_mat := StandardMaterial3D.new()
	beam_mat.shading_mode = BaseMaterial3D.SHADING_MODE_UNSHADED
	beam_mat.transparency = BaseMaterial3D.TRANSPARENCY_ALPHA
	beam_mat.albedo_color = Color(0.2, 0.9, 1.0, 0.28)
	beam_mat.cull_mode = BaseMaterial3D.CULL_DISABLED
	var beam := MeshInstance3D.new()
	beam.mesh = beam_mesh
	beam.material_override = beam_mat
	beam.position.y = 30.0
	beam.cast_shadow = GeometryInstance3D.SHADOW_CASTING_SETTING_OFF
	dest_marker.add_child(beam)
	var ring_mesh := TorusMesh.new()
	ring_mesh.inner_radius = 3.2
	ring_mesh.outer_radius = 4.2
	ring_mesh.rings = 24
	ring_mesh.ring_segments = 8
	var ring := MeshInstance3D.new()
	ring.mesh = ring_mesh
	ring.material_override = beam_mat
	ring.position.y = 1.0
	ring.cast_shadow = GeometryInstance3D.SHADOW_CASTING_SETTING_OFF
	dest_marker.add_child(ring)
	parent.add_child(dest_marker)
