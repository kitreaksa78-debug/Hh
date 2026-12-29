extends Node3D
## Phnom Penh Drive - Godot 4 entry scene.
## Loads the real OpenStreetMap Phnom Penh map, builds the 3D city, landmarks, traffic,
## imported .glb vehicles/buildings, touch controls, day/night sky and road navigation.

var map_data: PPKMapData
var world_builder: PPKWorldBuilder
var landmark_builder: PPKLandmarkBuilder
var navigation: PPKNavigation
var landmarks: Array = []
var dest_specs: Array = []

var car: PPKCar
var walker: PPKWalker
var traffic: PPKTraffic
var hud: PPKHud
var camera: Camera3D
var sun: DirectionalLight3D
var world_env: WorldEnvironment
var env: Environment
var sky_mat: ShaderMaterial

var driving: bool = true
var active_dest: Vector2 = Vector2.INF
var active_dest_name: String = ""
var cam_yaw_offset: float = 0.0
var cam_distance: float = 11.5
var _orbit_active: bool = false
var _arrived: bool = false
var _night: bool = false
var _smoke_running: bool = false
var _quality_low: bool = false
var _fps_timer: float = 0.0
var _fps_frames: int = 0

func _ready() -> void:
	var args := OS.get_cmdline_user_args()
	map_data = PPKMapData.new()
	if not map_data.load_file("res://assets/map.ppmap"):
		push_error("Failed to load res://assets/map.ppmap")
		get_tree().quit(1)
		return

	var lm_text := FileAccess.get_file_as_string("res://assets/landmarks.json")
	var parsed = JSON.parse_string(lm_text)
	if parsed is Array:
		landmarks = parsed
	for lm in landmarks:
		if lm.get("dest", false):
			dest_specs.append({
				"name": lm["name"],
				"pos": map_data.world_from_lat_lon(lm["lat"], lm["lon"]),
			})

	_setup_environment()

	world_builder = PPKWorldBuilder.new()
	world_builder.name = "City"
	add_child(world_builder)
	world_builder.build(map_data, landmarks)

	landmark_builder = PPKLandmarkBuilder.new()
	landmark_builder.name = "Landmarks"
	add_child(landmark_builder)
	landmark_builder.build(map_data, landmarks)

	navigation = PPKNavigation.new()
	navigation.build(map_data)

	_setup_camera()
	_setup_player()
	_setup_traffic()

	hud = PPKHud.new()
	hud.name = "HUD"
	add_child(hud)
	hud.setup(self, dest_specs)

	if "--smoke-test" in args:
		_smoke_running = true
		_run_smoke_test.call_deferred()

func _setup_environment() -> void:
	env = Environment.new()
	env.background_mode = Environment.BG_SKY
	var sky := Sky.new()
	sky_mat = ShaderMaterial.new()
	sky_mat.shader = load("res://shaders/sky.gdshader")
	sky.sky_material = sky_mat
	sky.radiance_size = Sky.RADIANCE_SIZE_128
	env.sky = sky
	env.ambient_light_source = Environment.AMBIENT_SOURCE_COLOR
	env.ambient_light_color = Color(0.62, 0.70, 0.82)
	env.ambient_light_energy = 0.62
	env.ambient_light_sky_contribution = 0.0
	env.tonemap_mode = Environment.TONE_MAPPER_FILMIC
	env.tonemap_exposure = 1.05
	env.fog_enabled = true
	env.fog_light_color = Color(0.72, 0.80, 0.90)
	env.fog_density = 0.0006
	env.fog_sky_affect = 0.12
	env.adjustment_enabled = true
	env.adjustment_contrast = 1.05
	env.adjustment_saturation = 1.08

	world_env = WorldEnvironment.new()
	world_env.name = "WorldEnvironment"
	world_env.environment = env
	add_child(world_env)

	sun = DirectionalLight3D.new()
	sun.name = "Sun"
	sun.rotation_degrees = Vector3(-46.0, -32.0, 0.0)
	sun.light_color = Color(1.0, 0.94, 0.82)
	sun.light_energy = 1.35
	sun.shadow_enabled = true
	sun.directional_shadow_mode = DirectionalLight3D.SHADOW_PARALLEL_2_SPLITS
	sun.directional_shadow_max_distance = 190.0
	sun.directional_shadow_fade_start = 0.8
	sun.directional_shadow_blend_splits = true
	sun.shadow_bias = 0.06
	add_child(sun)
	_update_sky_sun_dir()

func _update_sky_sun_dir() -> void:
	if sky_mat != null and sun != null:
		# DirectionalLight3D shines along -Z, so +Z points towards the sun in the sky.
		var toward_sun: Vector3 = sun.global_transform.basis.z.normalized()
		sky_mat.set_shader_parameter("sun_dir", toward_sun)

func _setup_camera() -> void:
	camera = Camera3D.new()
	camera.name = "Camera"
	camera.fov = 68.0
	camera.near = 0.2
	camera.far = 2300.0
	camera.current = true
	add_child(camera)

func _setup_player() -> void:
	# Spawn on Preah Norodom Blvd near Independence Monument (real coordinates).
	var sp := map_data.world_from_lat_lon(11.5568, 104.9285)
	var info := map_data.nearest_road_point(sp.x, sp.y, 400.0)
	var start_pos := sp
	var start_dir := Vector2(0, -1)
	if not info.is_empty():
		start_pos = info["pos"]
		start_dir = info["dir"]
	var start_yaw := atan2(-start_dir.x, -start_dir.y)

	car = PPKCar.new()
	car.name = "PlayerCar"
	car.map_data = map_data
	add_child(car)
	var car_model := PPKModelLib.instantiate_model("res://assets/models/vehicles/silver-city-car.glb", 0.0, 2.05)
	if car_model != null:
		car.add_child(car_model)
		car.body = car_model
	car.place_at(start_pos, start_yaw)

	walker = PPKWalker.new()
	walker.name = "Walker"
	walker.map_data = map_data
	add_child(walker)
	var human := PPKModelLib.instantiate_model("res://assets/models/characters/gta_v_claude.glb", 1.74)
	if human != null:
		walker.add_child(human)
		walker.body = human
	walker.visible = false
	walker.active = false

	# Place camera behind the car right away.
	var behind := Vector3(sin(start_yaw), 0.0, cos(start_yaw))
	camera.position = Vector3(start_pos.x, 0.0, start_pos.y) + behind * cam_distance + Vector3(0, 5.0, 0)
	camera.look_at(Vector3(start_pos.x, 1.6, start_pos.y), Vector3.UP)

func _setup_traffic() -> void:
	traffic = PPKTraffic.new()
	traffic.name = "Traffic"
	add_child(traffic)
	traffic.setup(map_data, Vector2(car.position.x, car.position.z))

func _process(delta: float) -> void:
	if _smoke_running or car == null or hud == null:
		return
	var t: PPKTouchControls = hud.touch
	if driving:
		car.controlled = true
		car.external_steer = t.steer
		car.external_throttle = maxf(t.throttle, clampf(-t.joy.y, 0.0, 1.0))
		car.external_brake = t.brake
		walker.active = false
	else:
		car.controlled = false
		walker.active = true
		walker.external_move = clampf(-t.joy.y, -1.0, 1.0)
		walker.external_turn = clampf(t.joy.x, -1.0, 1.0)

	if not _orbit_active:
		cam_yaw_offset = lerpf(cam_yaw_offset, 0.0, clampf(delta * 0.55, 0.0, 1.0))
	_update_camera(delta)

	var focus: Vector3 = car.position if driving else walker.position
	traffic.player_pos = Vector2(focus.x, focus.z)

	if active_dest != Vector2.INF:
		var d := Vector2(focus.x, focus.z).distance_to(active_dest)
		if d < 26.0 and not _arrived:
			_arrived = true
			hud.show_message("Arrived: " + active_dest_name, 5.0)

	if navigation.dest_marker != null and is_instance_valid(navigation.dest_marker):
		navigation.dest_marker.rotation.y += delta * 0.9

	_update_auto_quality(delta)
	hud.update_hud(map_data, car, walker, navigation, driving, active_dest, active_dest_name, delta)

func _update_auto_quality(delta: float) -> void:
	# Mobile-friendly auto smooth controller: drop shadows + view distance on low FPS.
	_fps_timer += delta
	_fps_frames += 1
	if _fps_timer < 2.0:
		return
	var fps := float(_fps_frames) / _fps_timer
	_fps_timer = 0.0
	_fps_frames = 0
	if fps < 24.0 and not _quality_low:
		_quality_low = true
		camera.far = 1400.0
		sun.shadow_enabled = false
		if hud != null:
			hud.show_message("Low FPS mode: shadows off, view distance reduced", 2.5)
	elif fps > 46.0 and _quality_low:
		_quality_low = false
		camera.far = 2300.0
		sun.shadow_enabled = true

func _update_camera(delta: float) -> void:
	var focus: Vector3 = car.position if driving else walker.position
	var yaw: float = car.yaw if driving else walker.yaw
	var eff_yaw := yaw + cam_yaw_offset
	var behind := Vector3(sin(eff_yaw), 0.0, cos(eff_yaw))
	var fwd := Vector3(-sin(yaw), 0.0, -cos(yaw))
	var base_dist := cam_distance if driving else maxf(4.2, cam_distance * 0.52)
	var base_height := 5.0 if driving else 2.4
	var target_pos := focus + behind * base_dist + Vector3(0.0, base_height, 0.0)
	var look_target := focus + Vector3(0.0, 1.6 if driving else 1.45, 0.0) + fwd * (4.0 if driving else 1.5)
	if camera.position.distance_squared_to(target_pos) > 2000000.0:
		camera.position = target_pos
	camera.position = camera.position.lerp(target_pos, 1.0 - exp(-delta * 5.5))
	camera.look_at(look_target, Vector3.UP)
	var target_fov := 68.0 + (clampf(absf(car.speed) / car.max_speed, 0.0, 1.0) * 8.0 if driving else 0.0)
	camera.fov = lerpf(camera.fov, target_fov, clampf(delta * 3.0, 0.0, 1.0))

func _unhandled_input(event: InputEvent) -> void:
	if event is InputEventKey and event.pressed and not event.echo:
		match event.keycode:
			KEY_E:
				toggle_vehicle()
			KEY_N:
				toggle_day_night()
			KEY_R:
				reset_car()
			KEY_ESCAPE:
				clear_route()
	elif event is InputEventMouseButton:
		if event.button_index == MOUSE_BUTTON_RIGHT:
			_orbit_active = event.pressed
		elif event.button_index == MOUSE_BUTTON_WHEEL_UP and event.pressed:
			cam_distance = clampf(cam_distance - 1.0, 6.0, 26.0)
		elif event.button_index == MOUSE_BUTTON_WHEEL_DOWN and event.pressed:
			cam_distance = clampf(cam_distance + 1.0, 6.0, 26.0)
	elif event is InputEventMouseMotion and _orbit_active:
		cam_yaw_offset -= event.relative.x * 0.006

func navigate_to_dest(index: int) -> void:
	if index < 0 or index >= dest_specs.size():
		return
	var d: Dictionary = dest_specs[index]
	var from := Vector2(car.position.x, car.position.z) if driving else Vector2(walker.position.x, walker.position.z)
	var length := navigation.set_route(from, d["pos"], self)
	if length <= 1.0:
		navigation.clear_route()
		hud.show_message("No road route to " + String(d["name"]), 3.5)
		return
	active_dest = d["pos"]
	active_dest_name = d["name"]
	_arrived = false
	hud.show_message("Route to %s  •  %.1f km" % [d["name"], length / 1000.0], 4.0)

func clear_route() -> void:
	navigation.clear_route()
	active_dest = Vector2.INF
	active_dest_name = ""
	_arrived = false

func reset_car() -> void:
	if not driving or map_data == null:
		return
	var info := map_data.nearest_road_point(car.position.x, car.position.z, 1200.0)
	if not info.is_empty():
		var dir: Vector2 = info["dir"]
		car.place_at(info["pos"], atan2(-dir.x, -dir.y))
		hud.show_message("Car reset to nearest road", 2.0)

func toggle_vehicle() -> void:
	if car == null or walker == null:
		return
	if driving:
		driving = false
		car.controlled = false
		car.speed = 0.0
		var right := car.right_vec()
		var p := Vector2(car.position.x + right.x * 2.7, car.position.z + right.z * 2.7)
		if map_data.is_inside_building(p.x, p.y):
			p = Vector2(car.position.x - right.x * 2.7, car.position.z - right.z * 2.7)
		walker.place_at(p, car.yaw)
		walker.visible = true
		walker.active = true
		cam_yaw_offset = 0.0
		if hud != null:
			hud.show_message("On foot: WASD walk • E near the car to drive", 3.0)
	else:
		if walker.position.distance_to(car.position) <= 16.0:
			driving = true
			walker.visible = false
			walker.active = false
			car.controlled = true
			cam_yaw_offset = 0.0
			if hud != null:
				hud.show_message("Driving", 1.5)
		elif hud != null:
			hud.show_message("Move closer to the car (E)", 2.0)

func toggle_day_night() -> void:
	if sun == null or env == null:
		return
	_night = not _night
	if _night:
		sun.rotation_degrees = Vector3(-15.0, -42.0, 0.0)
		sun.light_color = Color(1.0, 0.60, 0.36)
		sun.light_energy = 0.55
		env.ambient_light_color = Color(0.20, 0.24, 0.42)
		env.ambient_light_energy = 0.55
		env.fog_light_color = Color(0.16, 0.20, 0.32)
		sky_mat.set_shader_parameter("sky_top", Color(0.02, 0.04, 0.13))
		sky_mat.set_shader_parameter("sky_horizon", Color(0.24, 0.20, 0.32))
		sky_mat.set_shader_parameter("horizon_haze", Color(0.38, 0.26, 0.22))
		sky_mat.set_shader_parameter("sun_color", Color(1.0, 0.55, 0.30))
		sky_mat.set_shader_parameter("cloud_shadow", Color(0.10, 0.12, 0.20))
		sky_mat.set_shader_parameter("cloud_light", Color(0.48, 0.44, 0.52))
		sky_mat.set_shader_parameter("cloud_cover", 0.5)
	else:
		sun.rotation_degrees = Vector3(-46.0, -32.0, 0.0)
		sun.light_color = Color(1.0, 0.94, 0.82)
		sun.light_energy = 1.35
		env.ambient_light_color = Color(0.62, 0.70, 0.82)
		env.ambient_light_energy = 0.62
		env.fog_light_color = Color(0.72, 0.80, 0.90)
		sky_mat.set_shader_parameter("sky_top", Color(0.11, 0.38, 0.74))
		sky_mat.set_shader_parameter("sky_horizon", Color(0.72, 0.84, 0.95))
		sky_mat.set_shader_parameter("horizon_haze", Color(0.86, 0.83, 0.74))
		sky_mat.set_shader_parameter("sun_color", Color(1.0, 0.93, 0.78))
		sky_mat.set_shader_parameter("cloud_shadow", Color(0.55, 0.63, 0.75))
		sky_mat.set_shader_parameter("cloud_light", Color(1.0, 0.98, 0.94))
		sky_mat.set_shader_parameter("cloud_cover", 0.62)
	_update_sky_sun_dir()
	if hud != null:
		hud.show_message("Night mode" if _night else "Day mode", 1.5)

# ---------------------------------------------------------------- smoke test (headless CI)
var _fail_count: int = 0

func _check(cond: bool, msg: String) -> void:
	if cond:
		print("[SMOKE] OK   ", msg)
	else:
		_fail_count += 1
		print("[SMOKE] FAIL ", msg)

func _run_smoke_test() -> void:
	print("[SMOKE] Godot ", Engine.get_version_info().string)
	_check(map_data.roads.size() > 4000, "roads loaded: %d" % map_data.roads.size())
	_check(map_data.buildings.size() > 10000, "OSM buildings loaded: %d" % map_data.buildings.size())
	_check(map_data.waters.size() > 5, "river polygons loaded: %d" % map_data.waters.size())
	_check(landmarks.size() >= 50, "landmarks loaded: %d" % landmarks.size())
	_check(dest_specs.size() >= 35, "destinations: %d" % dest_specs.size())

	print("[SMOKE] world stats: ", world_builder.stats)
	_check(int(world_builder.stats["chunks"]) >= 40, "city chunks built: %d" % int(world_builder.stats["chunks"]))
	_check(int(world_builder.stats["triangles"]) > 100000, "city triangles: %d" % int(world_builder.stats["triangles"]))
	_check(int(world_builder.stats["props"]) > 250, "trees/lamps/signs: %d" % int(world_builder.stats["props"]))
	_check(int(world_builder.stats["showcase_buildings"]) >= 6, "GLB showcase buildings: %d" % int(world_builder.stats["showcase_buildings"]))
	_check(landmark_builder.get_child_count() >= 50, "landmark meshes: %d" % landmark_builder.get_child_count())

	# Real road route planning across Phnom Penh.
	var spawn := Vector2(car.position.x, car.position.z)
	var route_ok := 0
	for idx in [3, 8, 4, 17, 39]:
		if idx >= dest_specs.size():
			continue
		var dp: Vector2 = dest_specs[idx]["pos"]
		var rp := navigation.get_route(spawn, dp)
		var rl := 0.0
		for i in range(rp.size() - 1):
			rl += rp[i].distance_to(rp[i + 1])
		print("[SMOKE] route to %s: %.0f m, %d pts" % [dest_specs[idx]["name"], rl, rp.size()])
		if rl > 100.0:
			route_ok += 1
	_check(route_ok >= 4, "routes found to landmarks: %d/5" % route_ok)

	var dest_pos: Vector2 = dest_specs[3]["pos"]
	var rlen := navigation.set_route(spawn, dest_pos, self)
	_check(rlen > 100.0, "active route length: %.0f m" % rlen)
	_check(navigation.route_node != null and navigation.route_node.mesh != null, "route 3D mesh created")
	_check(navigation.dest_marker != null, "destination beacon created")
	navigate_to_dest(3)
	_check(active_dest != Vector2.INF and active_dest_name != "" and navigation.route_length > 100.0, "navigate_to_dest sets active route: %s" % active_dest_name)
	_update_camera(1.0 / 60.0)
	hud.update_hud(map_data, car, walker, navigation, driving, active_dest, active_dest_name, 0.2)
	toggle_day_night()
	toggle_day_night()
	clear_route()
	_check(active_dest == Vector2.INF and navigation.route_points.is_empty(), "clear_route resets route")

	# Drive test: accelerate straight, then steer.
	car.controlled = false
	car.external_throttle = 0.0
	car.external_brake = 0.0
	car.external_steer = 0.0
	var start := car.position
	for i in range(240):
		car.step_physics(1.0 / 60.0, 1.0, 0.0, 0.0)
	var moved := car.position.distance_to(start)
	_check(moved > 15.0 and is_finite(moved), "car accelerates: moved %.1f m, %.0f km/h" % [moved, car.get_speed_kmh()])
	var yaw_before := car.yaw
	for i in range(90):
		car.step_physics(1.0 / 60.0, 0.6, 0.0, 0.8)
	var yaw_delta := absf(car.yaw - yaw_before)
	_check(yaw_delta > 0.15, "car steers: yaw changed %.2f rad" % yaw_delta)
	_check(is_finite(car.position.x) and is_finite(car.position.z), "car position finite")

	# On-foot character test.
	walker.place_at(spawn, car.yaw)
	var wstart := walker.position
	for i in range(90):
		walker.step_physics(1.0 / 60.0, 1.0, 0.0)
	var wmoved := walker.position.distance_to(wstart)
	_check(wmoved > 2.0 and is_finite(wmoved), "walker moves on foot: %.1f m" % wmoved)
	walker.step_physics(1.0 / 60.0, 0.0, 1.0)
	walker.place_at(spawn, car.yaw)

	# Traffic AI test.
	_check(traffic.cars.size() >= 10, "traffic cars spawned: %d" % traffic.cars.size())
	var tstart: Vector2 = traffic.cars[0].get("pos", Vector2.ZERO)
	for i in range(180):
		traffic.update(1.0 / 60.0, spawn)
	var tfinite := 0
	for c in traffic.cars:
		var n: Node3D = c["node"]
		if n != null and is_instance_valid(n) and is_finite(n.position.x) and is_finite(n.position.z):
			tfinite += 1
	var tend: Vector2 = traffic.cars[0].get("pos", Vector2.ZERO)
	_check(tfinite == traffic.cars.size(), "traffic cars finite: %d/%d" % [tfinite, traffic.cars.size()])
	_check(tstart.distance_to(tend) > 1.0, "traffic AI moves: %.1f m" % tstart.distance_to(tend))

	# Imported GLB model checks.
	var car_size := PPKModelLib.model_size("res://assets/models/vehicles/silver-city-car.glb")
	var temple_size := PPKModelLib.model_size("res://assets/models/buildings/golden-temple.glb")
	var tree_size := PPKModelLib.model_size("res://assets/models/trees/tree-01-1.glb")
	_check(car_size.length() > 0.5, "car GLB loaded: %s" % str(car_size))
	_check(temple_size.length() > 0.5, "Khmer temple GLB loaded: %s" % str(temple_size))
	_check(tree_size.length() > 0.5, "tree GLB loaded: %s" % str(tree_size))

	# Enter / exit car toggle.
	toggle_vehicle()
	_check(not driving and walker.visible, "exit car -> on foot")
	toggle_vehicle()
	_check(driving and not walker.visible, "enter car -> driving")

	# Let a few normal frames run (physics, camera, HUD, traffic).
	for i in range(3):
		await get_tree().process_frame

	if _fail_count == 0:
		print("SMOKE_TEST_PASS")
		get_tree().quit(0)
	else:
		print("SMOKE_TEST_FAIL count=", _fail_count)
		get_tree().quit(1)
