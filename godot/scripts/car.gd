class_name PPKCar
extends Node3D
## Arcade vehicle physics with real Phnom Penh building collision.
## Keyboard (WASD / arrows / Space) and touch overrides from the HUD.

var map_data: PPKMapData
var body: Node3D
var speed: float = 0.0            # m/s, positive forward
var yaw: float = 0.0
var controlled: bool = true

var max_speed: float = 33.0       # ~119 km/h
var max_reverse: float = 9.0
var accel: float = 10.5
var brake_decel: float = 24.0
var max_steer_rate: float = 1.85
var steer_smooth: float = 0.0
var external_throttle: float = 0.0
var external_brake: float = 0.0
var external_steer: float = 0.0
var collision_enabled: bool = true
var collision_count: int = 0
var _roll: float = 0.0
var _pitch: float = 0.0

func forward_vec() -> Vector3:
	return Vector3(-sin(yaw), 0.0, -cos(yaw))

func right_vec() -> Vector3:
	return Vector3(cos(yaw), 0.0, -sin(yaw))

func get_speed_kmh() -> float:
	return absf(speed) * 3.6

func place_at(pos: Vector2, face_yaw: float) -> void:
	position = Vector3(pos.x, 0.0, pos.y)
	yaw = face_yaw
	rotation.y = yaw
	speed = 0.0
	steer_smooth = 0.0

func _physics_process(delta: float) -> void:
	if not controlled:
		# gently settle when unoccupied
		speed = move_toward(speed, 0.0, 8.0 * delta)
		rotation.y = yaw
		return
	var throttle := 0.0
	var brake := 0.0
	var steer := 0.0
	if Input.is_key_pressed(KEY_W) or Input.is_key_pressed(KEY_UP):
		throttle = 1.0
	if Input.is_key_pressed(KEY_S) or Input.is_key_pressed(KEY_DOWN):
		brake = 1.0
	if Input.is_key_pressed(KEY_A) or Input.is_key_pressed(KEY_LEFT):
		steer -= 1.0
	if Input.is_key_pressed(KEY_D) or Input.is_key_pressed(KEY_RIGHT):
		steer += 1.0
	if Input.is_key_pressed(KEY_SPACE):
		brake = 1.0
	throttle = maxf(throttle, external_throttle)
	brake = maxf(brake, external_brake)
	steer = clampf(steer + external_steer, -1.0, 1.0)
	step_physics(delta, throttle, brake, steer)

func step_physics(delta: float, throttle: float, brake: float, steer: float) -> void:
	throttle = clampf(throttle, 0.0, 1.0)
	brake = clampf(brake, 0.0, 1.0)
	steer = clampf(steer, -1.0, 1.0)

	# Longitudinal physics
	if throttle > 0.01:
		if speed < -0.2:
			speed = move_toward(speed, 0.0, brake_decel * throttle * delta)
		else:
			var speed_frac := clampf(speed / max_speed, 0.0, 1.0)
			speed = move_toward(speed, max_speed, accel * throttle * (1.0 - 0.55 * speed_frac) * delta)
	if brake > 0.01:
		if speed > 0.4:
			speed = move_toward(speed, 0.0, brake_decel * brake * delta)
		elif throttle <= 0.01:
			speed = move_toward(speed, -max_reverse, accel * 0.55 * brake * delta)
	if throttle <= 0.01 and brake <= 0.01:
		speed = move_toward(speed, 0.0, (1.5 + absf(speed) * 0.045) * delta)
	speed = clampf(speed, -max_reverse, max_speed)

	# Steering (speed sensitive)
	steer_smooth = lerpf(steer_smooth, steer, clampf(delta * 9.0, 0.0, 1.0))
	var grip := clampf(absf(speed) / 6.0, 0.0, 1.0)
	var steer_limit := max_steer_rate * (1.0 - 0.42 * clampf(absf(speed) / max_speed, 0.0, 1.0))
	if absf(speed) > 0.08:
		var dir_sign := 1.0 if speed >= 0.0 else -1.0
		yaw -= steer_smooth * steer_limit * grip * delta * dir_sign

	# Move with collision against real OSM building footprints
	var fwd := forward_vec()
	var nx := position.x + fwd.x * speed * delta
	var nz := position.z + fwd.z * speed * delta
	if collision_enabled and map_data != null:
		if _blocked(nx, nz, fwd):
			if not _blocked(nx, position.z, fwd):
				nz = position.z
				speed *= 0.94
			elif not _blocked(position.x, nz, fwd):
				nx = position.x
				speed *= 0.94
			else:
				nx = position.x
				nz = position.z
				if absf(speed) > 3.0:
					collision_count += 1
				speed = -speed * 0.22
		var clamped := map_data.clamp_to_bounds(nx, nz)
		nx = clamped.x
		nz = clamped.y
	position.x = nx
	position.z = nz
	position.y = 0.0
	rotation.y = yaw

	# Body roll / pitch for a bit of life
	var speed_frac2 := clampf(absf(speed) / max_speed, 0.0, 1.0)
	var target_roll := deg_to_rad(-steer_smooth * speed_frac2 * 5.0)
	var target_pitch := deg_to_rad(clampf((throttle - brake) * 1.8, -2.0, 2.0))
	_roll = lerpf(_roll, target_roll, clampf(delta * 6.0, 0.0, 1.0))
	_pitch = lerpf(_pitch, target_pitch, clampf(delta * 6.0, 0.0, 1.0))
	if body != null:
		body.rotation.z = _roll
		body.rotation.x = _pitch

func _blocked(x: float, z: float, fwd: Vector3) -> bool:
	if map_data == null:
		return false
	if map_data.is_inside_building(x, z):
		return true
	if map_data.is_inside_building(x + fwd.x * 1.9, z + fwd.z * 1.9):
		return true
	if map_data.is_inside_building(x - fwd.x * 1.9, z - fwd.z * 1.9):
		return true
	return false
