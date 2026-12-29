class_name PPKModelLib
extends RefCounted
## Loads imported .glb models, normalises their pivot to the ground, and caches bounds.

static var _aabb_cache: Dictionary = {}

static func instantiate_model(path: String, target_height: float = 0.0, uniform_scale: float = 1.0,
		center_xz: bool = true, ground_y: bool = true) -> Node3D:
	if not ResourceLoader.exists(path):
		return null
	var packed := load(path) as PackedScene
	if packed == null:
		return null
	var root := packed.instantiate()
	if not (root is Node3D):
		root.queue_free()
		return null
	var inst := root as Node3D
	var bb: AABB
	if _aabb_cache.has(path):
		bb = _aabb_cache[path]
	else:
		var acc: Array = []
		_collect_aabb(inst, Transform3D.IDENTITY, acc)
		if acc.is_empty():
			bb = AABB(Vector3(-1, -1, -1), Vector3(2, 2, 2))
		else:
			bb = acc[0]
			for i in range(1, acc.size()):
				bb = bb.merge(acc[i])
		_aabb_cache[path] = bb
	var s := uniform_scale
	if target_height > 0.0 and bb.size.y > 0.001:
		s = target_height / bb.size.y
	var holder := Node3D.new()
	holder.name = path.get_file().get_basename()
	holder.add_child(inst)
	inst.scale = Vector3(s, s, s)
	var off := Vector3.ZERO
	if center_xz:
		off.x = -bb.get_center().x * s
		off.z = -bb.get_center().z * s
	if ground_y:
		off.y = -bb.position.y * s
	inst.position = off
	return holder

static func model_size(path: String) -> Vector3:
	if not ResourceLoader.exists(path):
		return Vector3.ZERO
	if _aabb_cache.has(path):
		return _aabb_cache[path].size
	var packed := load(path) as PackedScene
	if packed == null:
		return Vector3.ZERO
	var inst := packed.instantiate()
	var acc: Array = []
	_collect_aabb(inst, Transform3D.IDENTITY, acc)
	var size := Vector3.ZERO
	if not acc.is_empty():
		var bb: AABB = acc[0]
		for i in range(1, acc.size()):
			bb = bb.merge(acc[i])
		size = bb.size
		_aabb_cache[path] = bb
	inst.free()
	return size

static func _collect_aabb(node: Node, xf: Transform3D, out: Array) -> void:
	var local := xf
	if node is Node3D:
		local = xf * (node as Node3D).transform
	if node is MeshInstance3D:
		var mi := node as MeshInstance3D
		if mi.mesh != null:
			out.append(_xform_aabb(local, mi.get_aabb()))
	for c in node.get_children():
		_collect_aabb(c, local, out)

static func _xform_aabb(xf: Transform3D, bb: AABB) -> AABB:
	var p := bb.position
	var e := bb.end
	var corners := [
		Vector3(p.x, p.y, p.z), Vector3(e.x, p.y, p.z), Vector3(p.x, e.y, p.z), Vector3(e.x, e.y, p.z),
		Vector3(p.x, p.y, e.z), Vector3(e.x, p.y, e.z), Vector3(p.x, e.y, e.z), Vector3(e.x, e.y, e.z),
	]
	var q0: Vector3 = xf * corners[0]
	var mn := q0
	var mx := q0
	for i in range(1, 8):
		var q: Vector3 = xf * corners[i]
		mn = mn.min(q)
		mx = mx.max(q)
	return AABB(mn, mx - mn)

static func apply_shadows(node: Node, enabled: bool) -> void:
	if node is GeometryInstance3D:
		(node as GeometryInstance3D).cast_shadow = (
			GeometryInstance3D.SHADOW_CASTING_SETTING_ON if enabled
			else GeometryInstance3D.SHADOW_CASTING_SETTING_OFF)
	for c in node.get_children():
		apply_shadows(c, enabled)

static func set_visibility_range(node: Node, end: float) -> void:
	if node is GeometryInstance3D:
		(node as GeometryInstance3D).visibility_range_end = end
		(node as GeometryInstance3D).visibility_range_end_margin = 20.0
	for c in node.get_children():
		set_visibility_range(c, end)
