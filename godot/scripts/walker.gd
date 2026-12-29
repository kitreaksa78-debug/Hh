class_name PPKWalker
extends Node3D
## On-foot character controller (uses the rigged gta_v_claude.glb character).

var map_data: PPKMapData
var body: Node3D
var yaw: float = 0.0
var active: bool = false
var external_move: float = 0.0
var external_turn: float = 0.0
var walk_speed: float = 4.8
var _bob: float = 0.0

func _physics_process(delta: float) -> void:
	if not active:
		return
	var move_fwd := 0.0
	var turn := 0.0
	if Input.is_key_pressed(KEY_W) or Input.is_key_pressed(KEY_UP):
		move_fwd += 1.0
	if Input.is_key_pressed(KEY_S) or Input.is_key_pressed(KEY_DOWN):
		move_fwd -= 1.0
	if Input.is_key_pressed(KEY_A) or Input.is_key_pressed(KEY_LEFT):
		turn -= 1.0
	if Input.is_key_pressed(KEY_D) or Input.is_key_pressed(KEY_RIGHT):
		turn += 1.0
	move_fwd = clampf(move_fwd + external_move, -1.0, 1.0)
	turn = clampf(turn + external_turn, -1.0, 1.0)
	step_physics(delta, move_fwd, turn)

func step_physics(delta: float, move_fwd: float, turn: float) -> void:
	yaw -= turn * 2.6 * delta
	rotation.y = yaw
	if absf(move_fwd) > 0.02:
		var speed := walk_speed * (1.35 if absf(move_fwd) > 0.85 else 1.0) * move_fwd
		var fwd := Vector3(-sin(yaw), 0.0, -cos(yaw))
		var nx := position.x + fwd.x * speed * delta
		var nz := position.z + fwd.z * speed * delta
		if map_data != null:
			if not map_data.is_inside_building(nx, nz):
				var clamped := map_data.clamp_to_bounds(nx, nz)
				position.x = clamped.x
				position.z = clamped.y
			else:
				if not map_data.is_inside_building(nx, position.z):
					position.x = nx
				elif not map_data.is_inside_building(position.x, nz):
					position.z = nz
		_bob += delta * absf(speed) * 2.2
		if body != null:
			body.position.y = absf(sin(_bob)) * 0.05
	else:
		if body != null:
			body.position.y = lerpf(body.position.y, 0.0, clampf(delta * 8.0, 0.0, 1.0))
	position.y = 0.0

func place_at(pos: Vector2, face_yaw: float) -> void:
	position = Vector3(pos.x, 0.0, pos.y)
	yaw = face_yaw
	rotation.y = yaw
