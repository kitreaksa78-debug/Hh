class_name PPKTraffic
extends Node3D
## Ambient Phnom Penh traffic AI: mostly tuk-tuks, city cars, motorbikes, minivans.
## Cars follow real OSM road polylines in the right-hand lane, slow down near the
## player and respawn around the player so there are always cars nearby.

const MAX_CARS := 18
const LANE_OFFSET := 1.75
const VEHICLES := {
	"res://assets/models/vehicles/thai-tuk-tuk.glb": 1.65,
	"res://assets/models/vehicles/white-city-car.glb": 2.05,
	"res://assets/models/vehicles/silver-city-car.glb": 2.05,
	"res://assets/models/vehicles/black-electric-suv.glb": 2.10,
	"res://assets/models/vehicles/1990s-minivan.glb": 2.15,
	"res://assets/models/vehicles/electric-motorcycle.glb": 1.35,
	"res://assets/models/vehicles/hybrid-hatchback-car.glb": 2.05,
}
const CAR_RESPAWN_MIN := 70.0
const CAR_RESPAWN_MAX := 260.0

var map_data: PPKMapData
var cars: Array = []
var player_pos: Vector2 = Vector2.ZERO
var rng := RandomNumberGenerator.new()
var _vehicle_paths: Array = []

func setup(map: PPKMapData, near: Vector2) -> void:
	map_data = map
	player_pos = near
	rng.seed = 77123
	_vehicle_paths = VEHICLES.keys()
	for i in range(MAX_CARS):
		_spawn_car(i, near)

func _physics_process(delta: float) -> void:
	update(delta, player_pos)

func _spawn_car(index: int, near: Vector2) -> void:
	var pick := _pick_road_near(near)
	if pick.is_empty():
		return
	var path: String = _vehicle_paths[rng.randi_range(0, _vehicle_paths.size() - 1)]
	var scale_v: float = VEHICLES[path]
	var node := PPKModelLib.instantiate_model(path, 0.0, scale_v)
	if node == null:
		return
	PPKModelLib.set_visibility_range(node, 240.0)
	PPKModelLib.apply_shadows(node, false)
	add_child(node)
	var c := {
		"node": node,
		"pts": pick["pts"],
		"total": pick["total"],
		"s": pick["s"],
		"dir": 1.0 if rng.randf() < 0.5 else -1.0,
		"speed": rng.randf_range(8.0, 13.0),
		"base": rng.randf_range(8.5, 14.5),
	}
	_update_car_transform(c)
	cars.append(c)

func _pick_road_near(near: Vector2) -> Dictionary:
	var road_count := map_data.roads.size()
	if road_count == 0:
		return {}
	var fallback: Dictionary = {}
	for attempt in range(450):
		var rd: Dictionary = map_data.roads[rng.randi_range(0, road_count - 1)]
		if not PPKMapData.drivable(rd["cls"]):
			continue
		var pts: PackedVector2Array = rd["pts"]
		if pts.size() < 2:
			continue
		var total := 0.0
		for i in range(pts.size() - 1):
			total += pts[i].distance_to(pts[i + 1])
		if total < 12.0:
			continue
		var s := rng.randf_range(0.0, total)
		var p := _point_at(pts, s)
		if fallback.is_empty():
			fallback = {"pts": pts, "total": total, "s": s}
		if near != Vector2.ZERO:
			var d := p.distance_to(near)
			if d < CAR_RESPAWN_MIN or d > CAR_RESPAWN_MAX:
				continue
		return {"pts": pts, "total": total, "s": s}
	return fallback

func _point_at(pts: PackedVector2Array, s: float) -> Vector2:
	var acc := 0.0
	for i in range(pts.size() - 1):
		var a := pts[i]
		var b := pts[i + 1]
		var seg := a.distance_to(b)
		if acc + seg >= s and seg > 0.01:
			return a.lerp(b, clampf((s - acc) / seg, 0.0, 1.0))
		acc += seg
	return pts[pts.size() - 1]

func _point_and_tangent(pts: PackedVector2Array, s: float) -> Array:
	var acc := 0.0
	for i in range(pts.size() - 1):
		var a := pts[i]
		var b := pts[i + 1]
		var ab := b - a
		var seg := ab.length()
		if acc + seg >= s and seg > 0.01:
			return [a + ab * clampf((s - acc) / seg, 0.0, 1.0), ab / seg]
		acc += seg
	var last_dir := (pts[pts.size() - 1] - pts[pts.size() - 2]).normalized()
	return [pts[pts.size() - 1], last_dir]

func _update_car_transform(c: Dictionary) -> void:
	var res := _point_and_tangent(c["pts"], c["s"])
	var base: Vector2 = res[0]
	var tangent: Vector2 = res[1]
	var travel := tangent * float(c["dir"])
	var right := Vector2(-travel.y, travel.x)
	var pos := base + right * LANE_OFFSET
	var node: Node3D = c["node"]
	if node != null and is_instance_valid(node):
		node.position = Vector3(pos.x, 0.0, pos.y)
		node.rotation.y = atan2(-travel.x, -travel.y)
	c["pos"] = pos
	c["travel"] = travel

func update(delta: float, ppos: Vector2) -> void:
	player_pos = ppos
	for c in cars:
		var node: Node3D = c["node"]
		if node == null or not is_instance_valid(node):
			continue
		var pts: PackedVector2Array = c["pts"]
		var total: float = c["total"]
		# Slow down if the player (or the car ahead) is right in front.
		var target_speed: float = c["base"]
		var pos: Vector2 = c.get("pos", Vector2.ZERO)
		var travel: Vector2 = c.get("travel", Vector2(0, -1))
		var to_player := ppos - pos
		if to_player.length() < 13.0 and to_player.dot(travel) > 0.0:
			var lateral := absf(to_player.x * travel.y - to_player.y * travel.x)
			if lateral < 3.0:
				target_speed = minf(target_speed, 2.0)
		c["speed"] = move_toward(float(c["speed"]), target_speed, (8.0 if target_speed < float(c["speed"]) else 3.0) * delta)
		var ds := float(c["speed"]) * delta * float(c["dir"])
		var s := float(c["s"]) + ds
		if s > total:
			c["dir"] = -1.0
			s = total
		elif s < 0.0:
			c["dir"] = 1.0
			s = 0.0
		c["s"] = s
		_update_car_transform(c)
		# Respawn far-away cars near the player.
		var cpos: Vector2 = c["pos"]
		if cpos.distance_to(ppos) > 360.0:
			var pick := _pick_road_near(ppos)
			if not pick.is_empty():
				c["pts"] = pick["pts"]
				c["total"] = pick["total"]
				c["s"] = pick["s"]
				c["dir"] = 1.0 if rng.randf() < 0.5 else -1.0
				_update_car_transform(c)
