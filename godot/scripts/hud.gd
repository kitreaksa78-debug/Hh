class_name PPKHud
extends CanvasLayer
## HUD: speed, street name (Khmer + English), minimap, destination picker, route info,
## entry/exit button and mobile touch joystick + pedals.

var main: Node3D
var touch: PPKTouchControls
var minimap: PPKMinimap
var speed_label: Label
var mode_label: Label
var street_label: Label
var coord_label: Label
var fps_label: Label
var route_label: Label
var msg_label: Label
var dest_option: OptionButton
var dest_specs: Array = []

var _msg_time: float = 0.0
var _accum: float = 0.0
var _fps_accum: float = 0.0
var _fps_value: float = 0.0

func setup(main_node: Node3D, specs: Array) -> void:
	main = main_node
	dest_specs = specs
	layer = 10
	var theme := Theme.new()
	var font: Font = load("res://assets/fonts/NotoSans-Regular.ttf")
	var khmer: Font = load("res://assets/fonts/NotoSansKhmer.ttf")
	if font != null and khmer != null:
		font.fallbacks = [khmer]
	if font != null:
		theme.default_font = font
	theme.default_font_size = 15
	layer = 10

	var root := Control.new()
	root.name = "Root"
	root.theme = theme
	root.mouse_filter = Control.MOUSE_FILTER_IGNORE
	add_child(root)
	root.set_anchors_and_offsets_preset(Control.PRESET_FULL_RECT)

	var panel_style := StyleBoxFlat.new()
	panel_style.bg_color = Color(0.04, 0.07, 0.10, 0.78)
	panel_style.border_color = Color(1.0, 0.84, 0.42, 0.55)
	panel_style.set_border_width_all(1)
	panel_style.set_corner_radius_all(8)
	panel_style.content_margin_left = 12
	panel_style.content_margin_right = 12
	panel_style.content_margin_top = 9
	panel_style.content_margin_bottom = 9

	# ---------------- top-left stats
	var title := _label(root, "PHNOM PENH DRIVE", 23, Color(1.0, 0.93, 0.72))
	title.position = Vector2(18, 10)
	speed_label = _label(root, "0 km/h", 38, Color(1, 1, 1))
	speed_label.position = Vector2(16, 36)
	mode_label = _label(root, "DRIVE", 14, Color(0.55, 0.95, 1.0))
	mode_label.position = Vector2(16, 82)
	street_label = _label(root, "", 15, Color(1.0, 0.96, 0.85))
	street_label.position = Vector2(16, 100)
	coord_label = _label(root, "", 11, Color(0.80, 0.86, 0.92))
	coord_label.position = Vector2(16, 122)
	fps_label = _label(root, "", 11, Color(0.85, 0.9, 0.85))
	fps_label.position = Vector2(16, 138)

	# ---------------- minimap
	minimap = PPKMinimap.new()
	minimap.name = "Minimap"
	root.add_child(minimap)
	minimap.position = Vector2(18, 162)
	minimap.size = Vector2(190, 190)

	# ---------------- top-right navigation panel
	var panel := PanelContainer.new()
	panel.name = "NavPanel"
	panel.add_theme_stylebox_override("panel", panel_style)
	panel.anchor_left = 1.0
	panel.anchor_right = 1.0
	panel.anchor_top = 0.0
	panel.anchor_bottom = 0.0
	panel.offset_left = -358.0
	panel.offset_right = -14.0
	panel.offset_top = 14.0
	panel.offset_bottom = 198.0
	root.add_child(panel)

	var vb := VBoxContainer.new()
	vb.add_theme_constant_override("separation", 6)
	panel.add_child(vb)

	var nav_title := _label(vb, "NAVIGATION  •  គោលដៅ", 15, Color(1.0, 0.88, 0.55))
	nav_title.custom_minimum_size = Vector2(0, 20)
	dest_option = OptionButton.new()
	dest_option.custom_minimum_size = Vector2(310, 32)
	for sp in dest_specs:
		dest_option.add_item(sp["name"])
	if dest_option.item_count > 0:
		dest_option.select(3 if dest_option.item_count > 3 else 0) # Wat Phnom by default
	vb.add_child(dest_option)

	var btn_row := HBoxContainer.new()
	btn_row.add_theme_constant_override("separation", 6)
	vb.add_child(btn_row)
	var go_btn := Button.new()
	go_btn.text = "GO"
	go_btn.custom_minimum_size = Vector2(84, 30)
	go_btn.pressed.connect(_on_go_pressed)
	btn_row.add_child(go_btn)
	var stop_btn := Button.new()
	stop_btn.text = "STOP"
	stop_btn.custom_minimum_size = Vector2(70, 30)
	stop_btn.pressed.connect(_on_stop_pressed)
	btn_row.add_child(stop_btn)
	var night_btn := Button.new()
	night_btn.text = "DAY / NIGHT"
	night_btn.custom_minimum_size = Vector2(120, 30)
	night_btn.pressed.connect(_on_night_pressed)
	btn_row.add_child(night_btn)

	route_label = _label(vb, "Pick a destination and press GO.\nRoutes follow real Phnom Penh streets.", 12, Color(0.86, 0.93, 1.0))
	route_label.autowrap_mode = TextServer.AUTOWRAP_WORD_SMART
	route_label.custom_minimum_size = Vector2(310, 34)

	# ---------------- message / help / enter button
	msg_label = _label(root, "", 24, Color(1.0, 0.92, 0.55))
	msg_label.anchor_left = 0.5
	msg_label.anchor_right = 0.5
	msg_label.offset_left = -360.0
	msg_label.offset_right = 360.0
	msg_label.offset_top = 84.0
	msg_label.offset_bottom = 120.0
	msg_label.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	msg_label.visible = false

	var help := _label(root, "WASD / Arrows: drive  •  E: enter or exit car  •  Right-drag: look  •  Wheel: zoom  •  R: reset car", 12, Color(1, 1, 1, 0.86))
	help.anchor_left = 0.5
	help.anchor_right = 0.5
	help.anchor_top = 1.0
	help.anchor_bottom = 1.0
	help.offset_left = -470.0
	help.offset_right = 470.0
	help.offset_top = -36.0
	help.offset_bottom = -14.0
	help.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER

	var enter_btn := Button.new()
	enter_btn.text = "ENTER / EXIT CAR (E)"
	enter_btn.anchor_left = 0.5
	enter_btn.anchor_right = 0.5
	enter_btn.anchor_top = 1.0
	enter_btn.anchor_bottom = 1.0
	enter_btn.offset_left = -110.0
	enter_btn.offset_right = 110.0
	enter_btn.offset_top = -86.0
	enter_btn.offset_bottom = -50.0
	enter_btn.pressed.connect(_on_enter_pressed)
	root.add_child(enter_btn)

	# ---------------- touch controls on top
	touch = PPKTouchControls.new()
	touch.name = "TouchControls"
	root.add_child(touch)

func _label(parent: Node, text: String, font_size: int, color: Color) -> Label:
	var l := Label.new()
	l.text = text
	l.add_theme_font_size_override("font_size", font_size)
	l.add_theme_color_override("font_color", color)
	l.add_theme_color_override("font_shadow_color", Color(0, 0, 0, 0.75))
	l.add_theme_constant_override("shadow_offset_x", 2)
	l.add_theme_constant_override("shadow_offset_y", 2)
	l.mouse_filter = Control.MOUSE_FILTER_IGNORE
	parent.add_child(l)
	return l

func _on_go_pressed() -> void:
	if main != null and dest_option.item_count > 0:
		main.navigate_to_dest(dest_option.selected)

func _on_stop_pressed() -> void:
	if main != null:
		main.clear_route()
		show_message("Route cleared", 2.0)

func _on_night_pressed() -> void:
	if main != null:
		main.toggle_day_night()

func _on_enter_pressed() -> void:
	if main != null:
		main.toggle_vehicle()

func show_message(text: String, seconds: float = 3.0) -> void:
	msg_label.text = text
	msg_label.visible = true
	_msg_time = seconds

func update_hud(map_data: PPKMapData, car: PPKCar, walker: PPKWalker, nav: PPKNavigation,
		driving: bool, active_dest: Vector2, active_dest_name: String, delta: float) -> void:
	var pos: Vector3 = car.position if driving else walker.position
	if driving:
		speed_label.text = "%d km/h" % int(round(car.get_speed_kmh()))
		mode_label.text = "DRIVE"
		mode_label.add_theme_color_override("font_color", Color(0.55, 0.95, 1.0))
	else:
		speed_label.text = "WALK"
		mode_label.text = "ON FOOT"
		mode_label.add_theme_color_override("font_color", Color(1.0, 0.78, 0.45))

	minimap.map_data = map_data
	minimap.player_pos = Vector2(pos.x, pos.z)
	minimap.player_yaw = car.yaw if driving else walker.yaw
	minimap.route_points = nav.route_points
	minimap.dest_pos = active_dest

	if active_dest != Vector2.INF and nav.route_length > 1.0:
		var remain := Vector2(pos.x, pos.z).distance_to(active_dest)
		route_label.text = "%s\nRoute %.0f m  •  straight-line %.0f m" % [active_dest_name, nav.route_length, remain]
	else:
		route_label.text = "Pick a destination and press GO.\nRoutes follow real Phnom Penh streets."

	_accum += delta
	_fps_accum += delta
	if _fps_accum >= 0.25:
		_fps_value = Engine.get_frames_per_second()
		_fps_accum = 0.0
		fps_label.text = "FPS %d" % int(round(_fps_value))
	if _accum >= 0.18:
		_accum = 0.0
		var ll := map_data.lat_lon_from_world(pos.x, pos.z)
		street_label.text = map_data.nearest_road_name(pos.x, pos.z, 45.0)
		coord_label.text = "%.5f, %.5f" % [ll.x, ll.y]
		minimap.queue_redraw()
	if _msg_time > 0.0:
		_msg_time -= delta
		if _msg_time <= 0.0:
			msg_label.visible = false
