class_name PPKTouchControls
extends Control
## On-screen phone controls: left virtual joystick (steer / walk), right GAS + BRAKE pedals.
## Also works with the mouse for desktop testing.

var steer: float = 0.0
var throttle: float = 0.0
var brake: float = 0.0
var joy: Vector2 = Vector2.ZERO

var _joy_index: int = -1
var _gas_index: int = -1
var _brake_index: int = -1
var _joy_center: Vector2 = Vector2(150, 570)
var _gas_center: Vector2 = Vector2(1135, 595)
var _brake_center: Vector2 = Vector2(990, 620)
var _joy_radius: float = 88.0
var _gas_radius: float = 64.0
var _brake_radius: float = 54.0
var _joy_knob: Vector2 = Vector2.ZERO
var _font: Font

func _ready() -> void:
	set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)
	mouse_filter = Control.MOUSE_FILTER_IGNORE
	_font = load("res://assets/fonts/NotoSans-Regular.ttf")
	_layout()
	resized.connect(_layout)

func _layout() -> void:
	var s := size
	if s.x <= 1.0 or s.y <= 1.0:
		return
	_joy_radius = clampf(s.y * 0.125, 64.0, 100.0)
	_joy_center = Vector2(_joy_radius + s.x * 0.055, s.y - _joy_radius - s.y * 0.055)
	_gas_radius = clampf(s.y * 0.095, 54.0, 78.0)
	_brake_radius = clampf(s.y * 0.08, 44.0, 64.0)
	_gas_center = Vector2(s.x - _gas_radius - s.x * 0.04, s.y - _gas_radius - s.y * 0.055)
	_brake_center = Vector2(_gas_center.x - _gas_radius - _brake_radius - s.x * 0.025, s.y - _brake_radius - s.y * 0.075)
	queue_redraw()

func _input(event: InputEvent) -> void:
	if event is InputEventScreenTouch:
		var p: Vector2 = event.position
		if event.pressed:
			if _joy_index == -1 and p.distance_to(_joy_center) < _joy_radius * 1.55:
				_joy_index = event.index
				_update_joy(p)
				get_viewport().set_input_as_handled()
			elif _gas_index == -1 and p.distance_to(_gas_center) < _gas_radius + 20.0:
				_gas_index = event.index
				throttle = 1.0
				get_viewport().set_input_as_handled()
			elif _brake_index == -1 and p.distance_to(_brake_center) < _brake_radius + 20.0:
				_brake_index = event.index
				brake = 1.0
				get_viewport().set_input_as_handled()
		else:
			if event.index == _joy_index:
				_joy_index = -1
				joy = Vector2.ZERO
				steer = 0.0
				_joy_knob = Vector2.ZERO
				get_viewport().set_input_as_handled()
			elif event.index == _gas_index:
				_gas_index = -1
				throttle = 0.0
				get_viewport().set_input_as_handled()
			elif event.index == _brake_index:
				_brake_index = -1
				brake = 0.0
				get_viewport().set_input_as_handled()
		queue_redraw()
	elif event is InputEventScreenDrag:
		if event.index == _joy_index:
			_update_joy(event.position)
			get_viewport().set_input_as_handled()
	elif event is InputEventMouseButton:
		var p: Vector2 = event.position
		if event.button_index == MOUSE_BUTTON_LEFT:
			if event.pressed:
				if _joy_index == -1 and p.distance_to(_joy_center) < _joy_radius * 1.55:
					_joy_index = 0
					_update_joy(p)
					get_viewport().set_input_as_handled()
				elif _gas_index == -1 and p.distance_to(_gas_center) < _gas_radius + 20.0:
					_gas_index = 0
					throttle = 1.0
					get_viewport().set_input_as_handled()
				elif _brake_index == -1 and p.distance_to(_brake_center) < _brake_radius + 20.0:
					_brake_index = 0
					brake = 1.0
					get_viewport().set_input_as_handled()
			else:
				if _joy_index == 0:
					_joy_index = -1
					joy = Vector2.ZERO
					steer = 0.0
					_joy_knob = Vector2.ZERO
					get_viewport().set_input_as_handled()
				if _gas_index == 0:
					_gas_index = -1
					throttle = 0.0
					get_viewport().set_input_as_handled()
				if _brake_index == 0:
					_brake_index = -1
					brake = 0.0
					get_viewport().set_input_as_handled()
			queue_redraw()
	elif event is InputEventMouseMotion:
		if _joy_index == 0:
			_update_joy(event.position)

func _update_joy(p: Vector2) -> void:
	var v := (p - _joy_center) / _joy_radius
	if v.length() > 1.0:
		v = v.normalized()
	joy = v
	_joy_knob = v * _joy_radius * 0.55
	steer = clampf(v.x, -1.0, 1.0)
	queue_redraw()

func _draw() -> void:
	if _font == null:
		return
	# joystick base + knob
	draw_circle(_joy_center, _joy_radius, Color(0.05, 0.08, 0.12, 0.38))
	draw_arc(_joy_center, _joy_radius, 0.0, TAU, 48, Color(1, 1, 1, 0.45), 2.0)
	draw_circle(_joy_center + _joy_knob, _joy_radius * 0.42, Color(0.95, 0.78, 0.25, 0.75))
	draw_arc(_joy_center + _joy_knob, _joy_radius * 0.42, 0.0, TAU, 32, Color(1, 1, 1, 0.65), 2.0)
	# gas pedal
	var gas_col := Color(0.16, 0.65, 0.30, 0.78 if _gas_index >= 0 else 0.52)
	draw_circle(_gas_center, _gas_radius, gas_col)
	draw_arc(_gas_center, _gas_radius, 0.0, TAU, 36, Color(1, 1, 1, 0.6), 2.5)
	draw_string(_font, _gas_center + Vector2(-30, 7), "GAS", HORIZONTAL_ALIGNMENT_CENTER, 60, 18, Color(1, 1, 1, 0.95))
	# brake pedal
	var brake_col := Color(0.75, 0.18, 0.15, 0.82 if _brake_index >= 0 else 0.55)
	draw_circle(_brake_center, _brake_radius, brake_col)
	draw_arc(_brake_center, _brake_radius, 0.0, TAU, 36, Color(1, 1, 1, 0.6), 2.5)
	draw_string(_font, _brake_center + Vector2(-34, 6), "BRAKE", HORIZONTAL_ALIGNMENT_CENTER, 68, 14, Color(1, 1, 1, 0.95))
