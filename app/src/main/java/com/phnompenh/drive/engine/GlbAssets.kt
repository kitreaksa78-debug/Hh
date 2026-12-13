package com.phnompenh.drive.engine

import kotlin.math.max
import kotlin.math.min

/** Kinds beyond [VehicleModel] (0..6). A GLB vehicle's kind is the VehicleModel it stands in for. */
object GlbKind {
    const val PERSON = 100
    const val TREE = 101
    const val PALM = 102
    const val BUILDING = 103
    const val HOUSE = 104
    const val TOWER = 105
    const val SHOP = 106
    const val BENCH = 107
    const val LAMP = 108
    const val PARK_PROP = 109
    const val BOAT = 110
    const val SHRUB = 111
    const val GRASS = 112
    const val FLOWER = 113
    const val ROCK = 114
    const val FENCE = 115
    const val SIGN = 116
    const val TRAFFIC_LIGHT = 117
    const val STALL = 118
    const val MOD_WALL = 120
    const val MOD_WINDOW = 121
    const val MOD_ROOF = 122
    const val MOD_DOOR = 123
    const val MOD_DETAIL = 124
    const val POLICE_SUV = 125
    const val POLICE_PERSON = 126
    fun isBuilding(k: Int): Boolean = k in BUILDING..SHOP
    fun isProp(k: Int): Boolean = k in BENCH..STALL
    fun isModular(k: Int): Boolean = k in MOD_WALL..MOD_DETAIL
}

/**
 * Every build/source-dependent number for GLB models lives here.
 * Sizes are in metres and match the simulation: vehicles use [vehicleDims] length.
 */
object GlbConfig {
    const val PERSON_HEIGHT = 1.70f
    const val TREE_HEIGHT = 6.6f
    const val PALM_HEIGHT = 7.4f

    /** The PBR shader has no image-based lighting, so fully metallic paint renders near-black. */
    const val VEHICLE_MAX_METAL = 0.6f
    const val MIN_ROUGHNESS = 0.12f
    const val EMISSIVE_STRENGTH = 1.6f

    /** Largest side of a decoded texture on the GPU (larger images are subsampled while decoding). */
    const val MAX_TEXTURE_DIM = 512
    const val MAX_TEXTURE_DIM_BUILDING = 512
    const val MAX_TEXTURE_DIM_VEHICLE = 768

    fun maxTextureDimFor(kind: Int): Int = when {
        GlbKind.isBuilding(kind) -> MAX_TEXTURE_DIM_BUILDING
        kind in 0 until VehicleModel.COUNT || kind == GlbKind.POLICE_SUV -> MAX_TEXTURE_DIM_VEHICLE
        else -> MAX_TEXTURE_DIM
    }

    /**
     * Vehicle files (for example "vehicle_03.glb") whose front points to -Z after the length axis has been
     * aligned to Z. Vehicles are assumed to face +Z (glTF convention). If a car drives backwards in-game,
     * add its file name here. Build: Mint catalog at CI time, orientation not verified in-game.
     */
    val FLIP_FRONT_FILES: Set<String> = emptySet()
}

class GlbBuiltPart(
    @JvmField val mesh: MeshData,
    @JvmField val imageIndex: Int,   // -1 = untextured (vertex colours only)
    @JvmField val cutout: Boolean,   // textured with alpha test (foliage, fences)
    @JvmField val normalImageIndex: Int = -1,
    @JvmField val mrImageIndex: Int = -1,
    @JvmField val aoImageIndex: Int = -1,
    @JvmField val emissiveImageIndex: Int = -1,
    @JvmField val normalScale: Float = 1f
)

class GlbBuiltModel(
    @JvmField val kind: Int,
    @JvmField val file: String,
    @JvmField val name: String,
    @JvmField val parts: List<GlbBuiltPart>,
    @JvmField val images: List<ByteArray?>,
    @JvmField val width: Float,
    @JvmField val height: Float,
    @JvmField val length: Float
)

class GlbLibraryData(
    @JvmField val people: List<GlbBuiltModel>,
    @JvmField val trees: List<GlbBuiltModel>,
    @JvmField val palms: List<GlbBuiltModel>,
    @JvmField val vehicles: Array<List<GlbBuiltModel>>,   // indexed by VehicleModel
    @JvmField val log: List<String>,
    @JvmField val buildings: List<GlbBuiltModel> = emptyList(),
    @JvmField val props: List<GlbBuiltModel> = emptyList()
) {
    fun vehicleCount(): Int {
        var n = 0
        for (l in vehicles) n += l.size
        return n
    }
}

object GlbLibraryBuilder {

    /** Returns a VehicleModel, or -1 for models that must be skipped (bicycles). */
    fun classifyVehicle(classHint: String?, name: String): Int {
        val hint = tokens(classHint ?: "")
        val fromHint = matchVehicle(hint)
        if (fromHint != null) return fromHint
        val fromName = matchVehicle(tokens(name))
        return fromName ?: VehicleModel.SEDAN
    }

    private fun tokens(s: String): List<String> =
        s.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }

    private fun matchVehicle(t: List<String>): Int? {
        fun has(vararg w: String): Boolean = w.any { t.contains(it) }
        return when {
            has("bicycle", "bmx", "cycle", "unicycle") -> -1
            has("tuk", "tuktuk", "rickshaw") -> VehicleModel.TUKTUK
            has("moto", "motorcycle", "motorbike", "scooter", "moped", "motocross", "chopper") -> VehicleModel.MOTO
            has("bike") && has("motor", "sport", "dirt", "racing") -> VehicleModel.MOTO
            has("bike") -> -1
            has("bus", "minibus", "coach") -> VehicleModel.BUS
            has("pickup") || (has("pick") && has("up")) -> VehicleModel.PICKUP
            has("truck", "lorry", "semi", "trailer", "dumptruck") -> VehicleModel.TRUCK
            has("suv", "jeep", "van", "minivan", "crossover", "offroad", "4x4") -> VehicleModel.SUV
            has("sedan", "car", "hatchback", "coupe", "taxi", "police", "wagon", "limousine") -> VehicleModel.SEDAN
            else -> null
        }
    }

    fun build(manifestText: String, readAsset: (String) -> ByteArray?): GlbLibraryData {
        val people = ArrayList<GlbBuiltModel>()
        val trees = ArrayList<GlbBuiltModel>()
        val palms = ArrayList<GlbBuiltModel>()
        val buildings = ArrayList<GlbBuiltModel>()
        val props = ArrayList<GlbBuiltModel>()
        val vehicles = Array(VehicleModel.COUNT) { ArrayList<GlbBuiltModel>() }
        val log = stream(manifestText, readAsset) { built ->
            when {
                built.kind == GlbKind.PERSON -> people.add(built)
                built.kind == GlbKind.TREE -> trees.add(built)
                built.kind == GlbKind.PALM -> palms.add(built)
                GlbKind.isBuilding(built.kind) -> buildings.add(built)
                GlbKind.isProp(built.kind) -> props.add(built)
                else -> vehicles[built.kind].add(built)
            }
        }
        val veh: Array<List<GlbBuiltModel>> = Array(VehicleModel.COUNT) { vehicles[it] }
        return GlbLibraryData(people, trees, palms, veh, log, buildings, props)
    }

    /**
     * Parses and converts one GLB model at a time and passes it to [onModel] so the caller can
     * upload to OpenGL and immediately release CPU mesh/texture byte arrays without OOM on 6GB devices.
     */
    fun stream(
        manifestText: String,
        readAsset: (String) -> ByteArray?,
        onModel: (GlbBuiltModel) -> Unit
    ): List<String> {
        val log = ArrayList<String>()

        val root: Map<String, Any?>? = try {
            MiniJson.parse(manifestText).asObj()
        } catch (e: Exception) {
            log.add("manifest parse failed: ${e.message}")
            null
        }
        if (root != null) {
            for (group in listOf("people", "vehicles", "trees", "buildings", "props")) {
                val records = root[group].asArr() ?: continue
                for (r in records) {
                    val rec = r.asObj() ?: continue
                    val file = rec["file"] as? String ?: continue
                    val name = rec["name"] as? String ?: file
                    val classHint = rec["class"] as? String

                    if (group == "people") {
                        val pTokens = tokens((classHint ?: "") + " " + name)
                        val badPerson = pTokens.any {
                            it in setOf(
                                "anatomy", "anatomical", "organ", "organs", "eye", "eyeball", "eyes", "iris", "pupil",
                                "heart", "cardiac", "mouth", "teeth", "tooth", "jaw", "tongue", "lip", "lips",
                                "hand", "hands", "finger", "fingers", "thumb", "palm", "fist", "wrist",
                                "foot", "feet", "toe", "toes", "ankle", "arm", "arms", "leg", "legs", "knee",
                                "head", "heads", "face", "faces", "skull", "cranium", "brain", "ear", "ears", "nose",
                                "lung", "lungs", "liver", "kidney", "kidneys", "stomach", "intestine", "colon",
                                "pancreas", "spleen", "bladder", "thyroid", "spine", "vertebra", "rib", "ribcage",
                                "pelvis", "femur", "bone", "bones", "muscle", "muscles", "vein", "veins",
                                "artery", "arteries", "nerve", "nerves", "blood", "cell", "dna", "embryo", "fetus",
                                "bust", "torso", "mannequin", "statue", "sculpture", "corpse",
                                "mask", "helmet", "shoe", "shoes", "boot", "boots", "glove", "gloves", "hat",
                                "chibi", "voxel", "blocky", "minecraft", "pixel",
                                "anime", "toy", "lego", "cute", "kid", "child", "baby", "robot", "cyborg",
                                "zombie", "skeleton", "mummy", "ghost", "monster", "alien", "mascot", "plush",
                                "dress", "gown", "skirt", "robe", "trench", "cape", "cloak", "bridal", "wedding"
                            )
                        }
                        if (badPerson) {
                            log.add("$file ($name): skipped anatomy/body-part/non-realistic person")
                            continue
                        }
                    }
                    if (group == "trees") {
                        val tTokens = tokens((classHint ?: "") + " " + name)
                        val badPlant = tTokens.any {
                            it in setOf(
                                "crystal", "gem", "agave", "aloe", "cactus", "succulent",
                                "mushroom", "fungus", "rock", "stone", "coral", "flower",
                                "pot", "potted", "planter", "vase", "stump", "log", "dead",
                                "bush", "shrub", "grass", "fern",
                                "surgeon", "worker", "climber", "lumberjack", "arborist",
                                "gardener", "farmer", "ranger", "forester", "cutter",
                                "man", "woman", "person", "people", "human", "character",
                                "guy", "girl", "boy", "doctor", "nurse", "officer", "guard",
                                "pilot", "driver", "rider", "avatar", "npc"
                            )
                        }
                        if (badPlant) {
                            log.add("$file ($name): skipped non-tree plant/crystal")
                            continue
                        }
                    }
                    if (group == "vehicles") {
                        val vTokens = tokens((classHint ?: "") + " " + name)
                        val vLower = ((classHint ?: "") + " " + name).lowercase()
                        val badVehPhrase = listOf("bel air", "hot rod", "rat rod", "model a", "model t", "tail fin", "tailfin").any { vLower.contains(it) }
                        val badVeh = badVehPhrase || vTokens.any {
                            (it.length == 4 && (it.startsWith("19") || it.endsWith("0s"))) ||
                            it in setOf(
                                "mail", "postal", "post", "usps", "ups", "fedex", "gift", "present",
                                "santa", "christmas", "icecream", "hotdog", "cartoon",
                                "chibi", "retro", "classic", "vintage", "antique",
                                "old", "rusty", "wreck", "1920", "1930", "1940", "1950", "1960", "1970", "1980",
                                "cadillac", "belair", "eldorado", "chevy", "chevrolet", "buick", "pontiac",
                                "oldsmobile", "packard", "studebaker", "hudson", "desoto", "plymouth",
                                "impala", "fairlane", "thunderbird", "hotrod", "ratrod", "oldtimer",
                                "beetle", "trabant", "lada", "delorean", "50s", "60s", "70s", "80s",
                                "40s", "30s", "20s", "carriage", "cart", "tractor", "forklift",
                                "bulldozer", "excavator", "crane", "tank", "military", "army",
                                "formula", "f1", "kart", "gokart", "rover",
                                "convertible", "cabriolet", "saloon", "tudor", "phaeton",
                                "limo", "limousine", "hearse", "carriage", "buggy"
                            )
                        }
                        if (badVeh) {
                            log.add("$file ($name): skipped retro/cartoon/non-street vehicle")
                            continue
                        }
                    }
                    if (group == "buildings") {
                        val bTokens = tokens((classHint ?: "") + " " + name)
                        val badBld = bTokens.any {
                            it in setOf(
                                "ruin", "ruins", "castle", "fortress", "dungeon", "medieval", "fantasy",
                                "scifi", "cyberpunk", "futuristic", "space", "alien", "interior", "room",
                                "furniture", "chair", "table", "bed", "sofa", "dollhouse", "birdhouse", "doghouse", "treehouse",
                                "cutaway", "section", "cross", "open", "floorplan", "living", "bedroom",
                                "kitchen", "bathroom", "stair", "stairs", "spiral", "diagram", "exploded",
                                "unfinished", "construction", "scaffold", "pavilion", "gazebo", "tent",
                                "shed", "shack", "barn", "stable", "scan", "photogrammetry", "raw",
                                "stilt", "stilts", "carport", "parking", "garage", "victorian", "gothic", "farmhouse", "silo", "igloo", "ai", "generated", "meshy", "tripo", "luma", "rodin", "scanned", "lidar", "polycam", "monument", "statue", "sculpture", "stage", "platform",
                                "booth", "kiosk", "billboard", "sign", "signboard",
                                "hoarding", "banner", "poster", "wall", "fence",
                                "gate", "chimney", "container", "crate", "box",
                                "bench", "lamp", "balcony", "terrace", "facade",
                                "helicopter", "helipad", "chopper", "aircraft", "airplane", "plane",
                                "abstract", "diorama", "isometric", "cartoon",
                                "rock", "cliff", "cave", "boulder", "stone", "mountain", "hill",
                                "abandoned", "derelict", "damaged", "broken", "moss", "overgrown",
                                "dirty", "grunge", "rust", "rusty", "slum", "shanty", "hut", "cabin",
                                "stall", "stand", "vendor", "cart", "awning", "door", "entrance",
                                "arch", "pillar", "column", "prop", "asset"
                            )
                        }
                        if (badBld) {
                            log.add("$file ($name): skipped non-urban building")
                            continue
                        }
                    }
                    val kind: Int = when (group) {
                        "people" -> if ((classHint ?: "").contains("police", ignoreCase = true)) GlbKind.POLICE_PERSON else GlbKind.PERSON
                        "vehicles" -> if ((classHint ?: "").equals("police_suv", ignoreCase = true)) GlbKind.POLICE_SUV else classifyVehicle(classHint, name)
                        "buildings" -> {
                            val bt = tokens((classHint ?: "") + " " + name)
                            when {
                                bt.any { it in setOf("tower", "skyscraper", "office", "apartment", "condo", "hotel", "bank") } -> GlbKind.TOWER
                                bt.any { it in setOf("shop", "store", "cafe", "restaurant", "market", "shophouse") } -> GlbKind.SHOP
                                bt.any { it in setOf("house", "villa", "cottage", "townhouse", "mansion", "residence") } -> GlbKind.HOUSE
                                else -> GlbKind.BUILDING
                            }
                        }
                        "props" -> {
                            val pt = tokens((classHint ?: "") + " " + name)
                            val badProp = pt.any {
                                it in setOf(
                                    "pumpkin", "jack", "halloween", "lantern", "candle", "bowl",
                                    "cup", "mug", "plate", "food", "fruit", "spooky", "skull", "ghost",
                                    "cube", "furniture", "sofa",
                                    "oil", "genie", "aladdin", "teapot", "magic",
                                    "helicopter", "helipad", "chopper", "aircraft", "airplane", "plane"
                                )
                            }
                            if (badProp || (pt.contains("traffic") && !pt.contains("stoplight") && !pt.contains("light"))) {
                                log.add("$file ($name): skipped non-urban/halloween prop")
                                continue
                            }
                            when {
                                pt.any { it in setOf("boat", "speedboat", "yacht", "ferry", "kayak", "canoe") } -> GlbKind.BOAT
                                (pt.contains("traffic") && pt.contains("light")) || pt.contains("stoplight") -> GlbKind.TRAFFIC_LIGHT
                                pt.any { it in setOf("sign", "signpost") } || (pt.contains("road") && pt.contains("sign")) -> GlbKind.SIGN
                                pt.any { it in setOf("streetlight", "lamppost") } || (pt.contains("street") && pt.contains("lamp")) -> GlbKind.LAMP
                                pt.contains("bench") -> GlbKind.BENCH
                                pt.any { it in setOf("bush", "shrub") } -> GlbKind.SHRUB
                                pt.any { it in setOf("flower", "petal") } -> GlbKind.FLOWER
                                pt.contains("modular") && pt.contains("wall") -> GlbKind.MOD_WALL
                                pt.contains("modular") && pt.contains("window") -> GlbKind.MOD_WINDOW
                                pt.contains("modular") && pt.contains("roof") -> GlbKind.MOD_ROOF
                                pt.contains("modular") && pt.contains("door") -> GlbKind.MOD_DOOR
                                pt.contains("modular") && pt.contains("detail") -> GlbKind.MOD_DETAIL
                                pt.any { it in setOf("stall", "kiosk", "mart", "market", "booth", "shop", "store", "stand", "minimart") } -> GlbKind.STALL
                                pt.any { it in setOf("fence", "railing", "gate", "wall", "barrier", "guardrail") } -> GlbKind.FENCE
                                pt.any { it in setOf("rock", "stone", "boulder", "pebble") } -> GlbKind.ROCK
                                pt.any { it in setOf("grass", "fern", "clover", "plant") } -> GlbKind.GRASS
                                else -> GlbKind.PARK_PROP
                            }
                        }
                        else -> {
                            val tt = tokens((classHint ?: "") + " " + name)
                            val badTree = tt.any {
                                it in setOf(
                                    "frog", "toad", "lizard", "gecko", "snake", "turtle", "bird",
                                    "fish", "crab", "insect", "bug", "butterfly", "spider", "animal",
                                    "creature", "monster", "dinosaur", "dragon", "gnome", "fairy",
                                    "cone", "pylon", "lamp", "lantern", "helicopter", "chopper",
                                    "crystal", "gem", "mushroom", "fungus", "stump", "log",
                                    "rock", "stone", "flower", "pot", "potted", "vase", "bonsai",
                                    "christmas", "snowman", "person", "man", "woman",
                                    "leaf", "leaves", "foliage", "frond", "branch", "twig",
                                    "voxel",
                                    "cube", "block", "blocky", "icon", "symbol", "flat",
                                    "stalk", "cane", "reed", "umbrella",
                                    "blob", "sphere", "ball", "cloud", "coconut", "acorn", "seed", "boulder", "pebble", "icosphere"
                                )
                            }
                            if (badTree) {
                                log.add("$file ($name): skipped non-tree asset")
                                continue
                            }
                            if (tt.contains("palm")) GlbKind.PALM else GlbKind.TREE
                        }
                    }
                    if (kind < 0) {
                        log.add("$file ($name): skipped, not a road vehicle")
                        continue
                    }

                    try {
                        val rt = Runtime.getRuntime()
                        val used = rt.totalMemory() - rt.freeMemory()
                        if (used > (rt.maxMemory() * 0.80).toLong()) {
                            System.gc()
                        }
                        val bytes = readAsset(file)
                        if (bytes == null) {
                            log.add("$file: asset missing from APK")
                            continue
                        }
                        if (bytes.size > 16 * 1024 * 1024) {
                            log.add("$file: skipped oversized GLB (${bytes.size / (1024 * 1024)} MB)")
                            continue
                        }
                        val glb = GlbParser.parse(bytes)
                        for (w in glb.warnings) log.add("$file: $w")
                        if (glb.isEmpty()) {
                            log.add("$file: no triangles found")
                            continue
                        }
                        val built = convert(glb, kind, file, name)
                        if (built == null) {
                            log.add("$file: degenerate bounds, skipped")
                            continue
                        }
                        if ((kind == GlbKind.TREE || kind == GlbKind.PALM) && kotlin.math.min(built.width, built.length) < 0.16f) {
                            log.add("$file ($name): skipped flat/leaf-like tree")
                            continue
                        }
                        var tris = 0
                        for (p in built.parts) tris += p.mesh.idxCount / 3
                        if (GlbKind.isBuilding(kind) && tris < 16) {
                            log.add("$file ($name): skipped low-detail/untextured/scan building (parts=${built.parts.size}, imgs=${built.images.size}, tris=$tris)")
                            continue
                        }
                        if (kind in 0 until VehicleModel.COUNT && tris < 80) {
                            log.add("$file ($name): skipped low-poly/boxy vehicle ($tris tris)")
                            continue
                        }
                        if (GlbKind.isProp(kind) && tris < 12) {
                            log.add("$file ($name): skipped low-detail prop ($tris tris)")
                            continue
                        }
                        log.add(
                            "$file ($name): kind=$kind parts=${built.parts.size} tris=$tris " +
                                "size=${fmt(built.width)}x${fmt(built.height)}x${fmt(built.length)} m"
                        )
                        onModel(built)
                    } catch (t: Throwable) {
                        log.add("$file: skipped (${t.javaClass.simpleName}: ${t.message})")
                    }
                }
            }
        }
        return log
    }

    private fun fmt(v: Float): String = ((v * 100f).toInt() / 100f).toString()

    private class PartKey(val imageIndex: Int, val cutout: Boolean, val normalImageIndex: Int, val mrImageIndex: Int, val aoImageIndex: Int, val emissiveImageIndex: Int, val normalScale: Float)

    private fun convert(glb: GlbModel, kind: Int, file: String, name: String): GlbBuiltModel? {
        val isVehicle = (kind in 0 until VehicleModel.COUNT) || kind == GlbKind.POLICE_SUV
        val bmin = glb.boundsMin
        val bmax = glb.boundsMax
        val dx = bmax[0] - bmin[0]
        val dz = bmax[2] - bmin[2]
        val dy = bmax[1] - bmin[1]
        if (dy < 1e-5f || (dx < 1e-5f && dz < 1e-5f)) return null
        if (GlbKind.isBuilding(kind)) {
            val minHoriz = min(dx, dz)
            val maxHoriz = max(dx, dz)
            if (minHoriz < maxHoriz * 0.22f || minHoriz < dy * 0.14f) return null
        }

        val swap = isVehicle && dx > dz * 1.15f
        val flip = isVehicle && GlbConfig.FLIP_FRONT_FILES.contains(file.substringAfterLast('/'))

        // Rotations are multiples of 90 degrees, so two opposite corners give the new bounds.
        fun rx(x: Float, z: Float): Float {
            var a = x
            var b = z
            if (swap) {
                val na = -b
                val nb = a
                a = na
                b = nb
            }
            if (flip) {
                a = -a
                b = -b
            }
            return a
        }

        fun rz(x: Float, z: Float): Float {
            var a = x
            var b = z
            if (swap) {
                val na = -b
                val nb = a
                a = na
                b = nb
            }
            if (flip) {
                a = -a
                b = -b
            }
            return b
        }

        val cx0 = rx(bmin[0], bmin[2]); val cz0 = rz(bmin[0], bmin[2])
        val cx1 = rx(bmax[0], bmax[2]); val cz1 = rz(bmax[0], bmax[2])
        val bx0 = min(cx0, cx1); val bx1 = max(cx0, cx1)
        val bz0 = min(cz0, cz1); val bz1 = max(cz0, cz1)

        val isBld = GlbKind.isBuilding(kind)
        val isModular = GlbKind.isModular(kind)
        val scale: Float = when {
            isModular -> 1.0f
            isVehicle -> {
                val ext = bz1 - bz0
                if (ext < 1e-5f) return null
                val dimKind = if (kind == GlbKind.POLICE_SUV) VehicleModel.SUV else kind
                vehicleDims(dimKind).length / ext
            }
            isBld -> 1f / dy
            kind == GlbKind.PERSON || kind == GlbKind.POLICE_PERSON -> GlbConfig.PERSON_HEIGHT / dy
            kind == GlbKind.PALM -> GlbConfig.PALM_HEIGHT / dy
            kind == GlbKind.BENCH -> 0.90f / dy
            kind == GlbKind.LAMP -> {
                val horiz = max(bx1 - bx0, bz1 - bz0)
                if (dy < horiz * 2.4f) return null
                4.6f / dy
            }
            kind == GlbKind.SHRUB -> 1.35f / dy
            kind == GlbKind.GRASS -> 0.72f / dy
            kind == GlbKind.FLOWER -> 0.58f / dy
            kind == GlbKind.ROCK -> 1.15f / dy
            kind == GlbKind.FENCE -> 1.15f / max(dy, 0.3f)
            kind == GlbKind.STALL -> 2.85f / max(dy, 0.6f)
            kind == GlbKind.PARK_PROP -> 0.90f / dy
            kind == GlbKind.BOAT -> 5.6f / max(1e-4f, bz1 - bz0)
            else -> GlbConfig.TREE_HEIGHT / dy
        }
        val scaleX = if (isBld) 1f / max(1e-4f, bx1 - bx0) else scale
        val scaleY = scale
        val scaleZ = if (isBld) 1f / max(1e-4f, bz1 - bz0) else scale

        var ox = if (isModular) 0f else -(bx0 + bx1) * 0.5f
        var oz = if (isModular) 0f else -(bz0 + bz1) * 0.5f
        val isPlant = kind == GlbKind.TREE || kind == GlbKind.PALM
        if (isPlant && bx0 <= 0f && bx1 >= 0f && bz0 <= 0f && bz1 >= 0f) {
            // Plant models normally have the trunk on the origin; keep it there.
            ox = 0f
            oz = 0f
        }
        val oy = if (isModular) 0f else -bmin[1]

        val groups = LinkedHashMap<String, MeshData>()
        val keys = HashMap<String, PartKey>()

        for (part in glb.parts) {
            val mat = part.material
            val image = if (mat.imageIndex >= 0) glb.images.getOrNull(mat.imageIndex) else null
            val textured = image != null
            val cutout = textured && mat.alphaMode != "OPAQUE"
            val normIdx = if (mat.normalImageIndex >= 0 && glb.images.getOrNull(mat.normalImageIndex) != null) mat.normalImageIndex else -1
            val mrIdx = if (mat.metallicRoughnessImageIndex >= 0 && glb.images.getOrNull(mat.metallicRoughnessImageIndex) != null) mat.metallicRoughnessImageIndex else -1
            val aoIdx = if (mat.occlusionImageIndex >= 0 && glb.images.getOrNull(mat.occlusionImageIndex) != null) mat.occlusionImageIndex else -1
            val emIdx = if (mat.emissiveImageIndex >= 0 && glb.images.getOrNull(mat.emissiveImageIndex) != null) mat.emissiveImageIndex else -1
            val imgIdx = if (textured) mat.imageIndex else -1
            val gkey = "$imgIdx:$cutout:$normIdx:$mrIdx"
            val mesh = groups.getOrPut(gkey) { MeshData() }
            if (!keys.containsKey(gkey)) keys[gkey] = PartKey(imgIdx, cutout, normIdx, mrIdx, aoIdx, emIdx, mat.normalScale)

            var rough = max(mat.roughness, GlbConfig.MIN_ROUGHNESS)
            if (rough > 1f) rough = 1f
            var metal = when {
                isVehicle -> min(mat.metallic, GlbConfig.VEHICLE_MAX_METAL)
                isBld -> min(mat.metallic, 0.35f)
                else -> 0f
            }
            if (isVehicle && rough < 0.58f && metal < 0.85f && (mat.baseColor[0] + mat.baseColor[1] + mat.baseColor[2]) > 0.24f) {
                rough = min(rough, 0.20f)
            }
            var tint = 1f
            var glassOverride = false
            val bcR = mat.baseColor[0]; val bcG = mat.baseColor[1]; val bcB = mat.baseColor[2]
            val bcLum = bcR * 0.299f + bcG * 0.587f + bcB * 0.114f
            val bcSat = max(bcR, max(bcG, bcB)) - min(bcR, min(bcG, bcB))
            if (!textured && ((mat.alphaMode == "BLEND" && mat.baseColor[3] < 0.95f) ||
                    (isVehicle && mat.roughness < 0.42f && bcLum in 0.03f..0.32f && bcSat < 0.16f && bcB >= bcR * 0.95f))) {
                // Opaque pass only: show vehicle windows as deep glossy reflective tinted glass.
                glassOverride = true
                rough = 0.03f
                metal = 0.28f
            }
            val emMax = max(mat.emissive[0], max(mat.emissive[1], mat.emissive[2]))
            val emissive = if (emMax > 0.02f) GlbConfig.EMISSIVE_STRENGTH else 0f

            val base = mesh.vertCount
            val vc = part.vertexCount
            val col = part.colors
            for (i in 0 until vc) {
                val px = part.positions[i * 3]
                val py = part.positions[i * 3 + 1]
                val pz = part.positions[i * 3 + 2]
                val nx = part.normals[i * 3]
                val ny = part.normals[i * 3 + 1]
                val nz = part.normals[i * 3 + 2]
                var r = if (glassOverride) 0.03f else mat.baseColor[0] * tint
                var g = if (glassOverride) 0.05f else mat.baseColor[1] * tint
                var b = if (glassOverride) 0.08f else mat.baseColor[2] * tint
                if (col != null && !glassOverride) {
                    r *= col[i * 4]; g *= col[i * 4 + 1]; b *= col[i * 4 + 2]
                }
                if (isBld && textured && max(r, max(g, b)) < 0.22f) {
                    r = max(r, 0.72f); g = max(g, 0.72f); b = max(b, 0.72f)
                }
                mesh.addVertex(
                    (rx(px, pz) + ox) * scaleX, (py + oy) * scaleY, (rz(px, pz) + oz) * scaleZ,
                    rx(nx, nz), ny, rz(nx, nz),
                    part.uvs[i * 2], part.uvs[i * 2 + 1],
                    r, g, b, rough, metal, 1f, emissive
                )
            }
            var k = 0
            while (k + 2 < part.indices.size) {
                mesh.addTriIndices(base + part.indices[k], base + part.indices[k + 1], base + part.indices[k + 2])
                k += 3
            }
        }

        val outParts = ArrayList<GlbBuiltPart>()
        for ((gkey, mesh) in groups) {
            if (mesh.empty()) continue
            mesh.computeBounds()
            val pk = keys[gkey] ?: continue
            outParts.add(GlbBuiltPart(mesh, pk.imageIndex, pk.cutout, pk.normalImageIndex, pk.mrImageIndex, pk.aoImageIndex, pk.emissiveImageIndex, pk.normalScale))
        }
        if (outParts.isEmpty()) return null
        return GlbBuiltModel(
            kind, file, name, outParts, glb.images,
            (bx1 - bx0) * scale, dy * scale, (bz1 - bz0) * scale
        )
    }
}

/**
 * Emits a posed/animated copy of a [GlbBuiltPart] (normalized to 0..1.70m height) into [out]
 * using lightweight CPU limb-zone deformation for realistic walking, running, jumping, and swimming.
 */
fun emitAnimatedGlbPart(
    src: MeshData,
    out: MeshData,
    rootMat: M4,
    state: CharAnimState,
    phase: Float,
    speed: Float = 0f
) {
    if (src.empty()) return
    val baseVert = out.vertCount
    val vCount = src.vertCount
    val iCount = src.idxCount
    val sv = src.verts
    if (NativeEngine.available) {
        val stateCode = when (state) {
            CharAnimState.IDLE -> 0
            CharAnimState.WALK -> 1
            CharAnimState.RUN -> 2
            CharAnimState.JUMP -> 3
            CharAnimState.DRIVE -> 4
            CharAnimState.SWIM -> 5
        }
        val outVertOffset = out.vertCount * 15
        val outIdxOffset = out.idxCount
        out.ensureVertCapacity(out.vertCount + vCount)
        out.ensureIndexCapacity(out.idxCount + iCount)
        NativeEngine.animateGlbPersonNative(
            sv, src.indices, vCount, iCount, rootMat.m, stateCode, phase, speed,
            out.verts, out.indices, baseVert, outVertOffset, outIdxOffset
        )
        out.vertCount += vCount
        out.idxCount += iCount
        return
    }

    val isSwim = (state == CharAnimState.SWIM)
    val isDrive = (state == CharAnimState.DRIVE)
    val isRun = (state == CharAnimState.RUN)
    val isWalk = (state == CharAnimState.WALK)
    val isJump = (state == CharAnimState.JUMP)

    val amp = when {
        isRun -> 0.68f
        isWalk -> 0.44f
        isSwim -> 0.52f
        isJump -> 0.30f
        else -> 0.03f
    }
    val swing = kotlin.math.sin(phase) * amp
    val bob = when {
        isWalk || isRun -> kotlin.math.abs(kotlin.math.sin(phase)) * (if (isRun) 0.055f else 0.028f)
        isSwim -> kotlin.math.sin(phase * 1.5f) * 0.045f
        else -> kotlin.math.sin(phase * 0.8f) * 0.008f
    }
    val torsoLean = when {
        isRun -> 0.16f
        isWalk -> 0.06f
        else -> 0f
    }

    var maxArmSpan = 0f
    for (vi in 0 until vCount) {
        val y = sv[vi * 15 + 1]
        if (y in 1.15f..1.54f) {
            maxArmSpan = kotlin.math.max(maxArmSpan, kotlin.math.abs(sv[vi * 15]))
        }
    }
    val isTPose = maxArmSpan > 0.40f

    for (vi in 0 until vCount) {
        val o = vi * 15
        var lx = sv[o]
        var ly = sv[o + 1]
        var lz = sv[o + 2]
        var nx = sv[o + 3]
        var ny = sv[o + 4]
        var nz = sv[o + 5]
        val u = sv[o + 6]
        val v = sv[o + 7]
        val cr = sv[o + 8]
        val cg = sv[o + 9]
        val cb = sv[o + 10]
        val rough = sv[o + 11]
        val metal = sv[o + 12]
        val ao = sv[o + 13]
        val emissive = sv[o + 14]

        if (isTPose && ly in 1.16f..1.54f && kotlin.math.abs(lx) > 0.16f) {
            val armSide = if (lx >= 0f) 1f else -1f
            val armW = kotlin.math.min(1f, (kotlin.math.abs(lx) - 0.16f) / 0.10f)
            val sx = armSide * 0.17f
            val sy = 1.38f
            val dx = lx - sx
            val dy = ly - sy
            val downAng = -1.32f * armSide * armW
            val cd = kotlin.math.cos(downAng); val sd = kotlin.math.sin(downAng)
            lx = sx + dx * cd - dy * sd
            ly = sy + dx * sd + dy * cd
            val rnx = nx * cd - ny * sd
            val rny = nx * sd + ny * cd
            nx = rnx; ny = rny
        }

        if (isDrive) {
            // Seated driving pose: bend thighs forward (+Z) at hips, lower legs down at knees, arms forward (+Z)
            if (ly < 0.86f) {
                val thighW = kotlin.math.min(1f, (0.86f - ly) / 0.14f)
                val dy = ly - 0.86f
                val hipAng = 1.18f * thighW
                val ch = kotlin.math.cos(hipAng); val sh = kotlin.math.sin(hipAng)
                var nz2 = lz * ch - dy * sh
                var ny2 = 0.86f + (lz * sh + dy * ch)
                lx += (if (lx >= 0f) 0.09f else -0.09f) * thighW
                if (ly < 0.46f) {
                    val kneeW = kotlin.math.min(1f, (0.46f - ly) / 0.10f)
                    val kAng = -1.28f * kneeW
                    val ck = kotlin.math.cos(kAng); val sk = kotlin.math.sin(kAng)
                    val kdz = nz2 - 0.36f; val kdy = ny2 - 0.72f
                    nz2 = 0.36f + (kdz * ck - kdy * sk)
                    ny2 = 0.72f + (kdz * sk + kdy * ck)
                }
                lz = nz2; ly = ny2 - 0.42f
            } else {
                if (ly in 0.86f..1.44f && kotlin.math.abs(lx) > 0.14f) {
                    val armW = kotlin.math.min(1f, (kotlin.math.abs(lx) - 0.14f) / 0.10f)
                    val dy = ly - 1.38f
                    val armAng = 0.92f * armW
                    val ca = kotlin.math.cos(armAng); val sa = kotlin.math.sin(armAng)
                    val nz2 = lz * ca - dy * sa
                    val ny2 = 1.38f + (lz * sa + dy * ca)
                    lz = nz2
                    ly = ny2
                }
                ly -= 0.42f
            }
        } else if (isSwim) {
            // Horizontal freestyle swimming pose
            if (ly < 0.84f) {
                val kick = kotlin.math.sin(phase * 2.2f + (if (lx >= 0f) 0f else PI_F)) * 0.34f
                val dy = ly - 0.84f
                val c = kotlin.math.cos(kick); val s = kotlin.math.sin(kick)
                val nz2 = lz * c - dy * s
                val ny2 = lz * s + dy * c
                lz = nz2; ly = 0.84f + ny2
            } else if (ly in 0.88f..1.44f && kotlin.math.abs(lx) > 0.15f) {
                val strokePhase = phase * 1.4f + (if (lx >= 0f) 0f else PI_F)
                val ang = kotlin.math.sin(strokePhase) * 1.15f
                val dy = ly - 1.36f
                val c = kotlin.math.cos(ang); val s = kotlin.math.sin(ang)
                val nz2 = lz * c - dy * s
                val ny2 = lz * s + dy * c
                lz = nz2; ly = 1.36f + ny2
            }
            // Pitch body horizontal around center (0, 0.85, 0)
            val py = ly - 0.85f
            val pitch = 1.38f
            val cp = kotlin.math.cos(pitch); val sp = kotlin.math.sin(pitch)
            val ry = py * cp - lz * sp
            val rz = py * sp + lz * cp
            ly = 0.25f + ry + bob
            lz = rz
            val rny = ny * cp - nz * sp
            val rnz = ny * sp + nz * cp
            ny = rny; nz = rnz
        } else {
            // Upright walk / run / jump / idle
            if (ly < 0.84f) {
                // Legs: left (lx >= 0) vs right (lx < 0)
                val legSign = if (lx >= 0f) 1f else -1f
                val hipAng = swing * legSign
                val hipW = kotlin.math.min(1f, (0.84f - ly) / 0.18f)
                val ang = hipAng * hipW
                val dy = ly - 0.84f
                val c = kotlin.math.cos(ang); val s = kotlin.math.sin(ang)
                val nz2 = lz * c - dy * s
                val ny2 = lz * s + dy * c
                lz = nz2; ly = 0.84f + ny2
                val nnz = nz * c - ny * s
                val nny = nz * s + ny * c
                nz = nnz; ny = nny
                // Subtle knee bend on trailing/lifted leg
                if (ly < 0.44f && (isWalk || isRun)) {
                    val kneeBend = kotlin.math.max(0f, -hipAng) * 0.55f
                    val kdy = ly - 0.44f
                    val kc = kotlin.math.cos(kneeBend); val ks = kotlin.math.sin(kneeBend)
                    val knz = lz * kc - kdy * ks
                    val kny = lz * ks + kdy * kc
                    lz = knz; ly = 0.44f + kny
                }
            } else if (ly in 0.86f..1.44f && kotlin.math.abs(lx) > 0.22f) {
                // Arms: swing opposite to legs without clipping wide shirts/torso
                val armSign = if (lx >= 0f) -1f else 1f
                val armW = kotlin.math.min(1f, (kotlin.math.abs(lx) - 0.22f) / 0.12f)
                val ang = swing * 0.78f * armSign * armW
                val dy = ly - 1.38f
                val c = kotlin.math.cos(ang); val s = kotlin.math.sin(ang)
                val nz2 = lz * c - dy * s
                val ny2 = lz * s + dy * c
                lz = nz2; ly = 1.38f + ny2
                val nnz = nz * c - ny * s
                val nny = nz * s + ny * c
                nz = nnz; ny = nny
            }
            if (torsoLean > 0.001f && ly > 0.84f) {
                val dy = ly - 0.84f
                val c = kotlin.math.cos(torsoLean); val s = kotlin.math.sin(torsoLean)
                val nz2 = lz * c - dy * s
                val ny2 = lz * s + dy * c
                lz = nz2; ly = 0.84f + ny2
            }
            ly += bob
        }

        val rm = rootMat.m
        val wx = rm[0] * lx + rm[4] * ly + rm[8] * lz + rm[12]
        val wy = rm[1] * lx + rm[5] * ly + rm[9] * lz + rm[13]
        val wz = rm[2] * lx + rm[6] * ly + rm[10] * lz + rm[14]
        val wnx = rm[0] * nx + rm[4] * ny + rm[8] * nz
        val wny = rm[1] * nx + rm[5] * ny + rm[9] * nz
        val wnz = rm[2] * nx + rm[6] * ny + rm[10] * nz
        val wn = normalize(V3(wnx, wny, wnz))
        out.addVertex(wx, wy, wz, wn.x, wn.y, wn.z, u, v, cr, cg, cb, rough, metal, ao, emissive)
    }

    val si = src.indices
    for (ii in 0 until iCount) {
        out.addIndex(baseVert + si[ii])
    }
}
