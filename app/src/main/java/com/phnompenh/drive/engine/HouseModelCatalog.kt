package com.phnompenh.drive.engine

/**
 * Catalogue of Phnom Penh 3D house models.
 *
 * Every id maps to a unique combination of real 3D shape fields:
 *  - roofForm: 0 hip, 1 pyramid, 2 gable, 3 flat parapet, 4 mansard (two tier),
 *              5 cross-gable, 6 stepped Khmer tier, 7 mono-pitch shed, 8 dome
 *  - wallForm: 0 plain, 1 plinth + cornice, 2 corner tower, 3 bay windows, 4 floor belt courses
 *  - balconyStyle: 0 none, 1 concrete parapet, 2 iron rail, 3 parapet + planter
 *  - canopyStyle: 0 none, 1 flat canopy, 2 gable porch, 3 Khmer portico
 *  - ornament: 0..7 bitmask (bit 0 corner quoins, bit 1 Khmer finials, bit 2 gold eave trim)
 *
 * 9 * 5 * 4 * 4 * 8 = 5,760 distinct 3D geometry combinations. Ids 0 until 5,200 therefore
 * never share the same 3D shape; paint, facade tile, roof colour and awning add more variety.
 */
data class HouseModel(
    val id: Int,
    val roofForm: Int,
    val wallForm: Int,
    val balconyStyle: Int,
    val canopyStyle: Int,
    val ornament: Int,
    val facadeVariant: Int, // facade bay tile index 0..7 within the building category set
    val wallColor: Int,     // index into kKhmerWallPal (0..15)
    val roofStyle: Int,     // 0..9 roof colour/material palette
    val trimStyle: Int,     // 0..4 trim concrete / brick / ivory / grey / mint
    val awningStyle: Int    // 0..7 awning / shop sign canvas colour
) {
    /** Shape-only key: two models with the same key have the same 3D geometry. */
    val shapeKey: Int
        get() = ((((roofForm * 5 + wallForm) * 4 + balconyStyle) * 4 + canopyStyle) * 8 + ornament)
}

object HouseModelCatalog {
    const val COUNT = 5200
    const val ROOF_FORMS = 9
    const val WALL_FORMS = 5
    const val BALCONY_STYLES = 4
    const val CANOPY_STYLES = 4
    const val ORNAMENTS = 8
    const val SHAPE_COMBINATIONS = ROOF_FORMS * WALL_FORMS * BALCONY_STYLES * CANOPY_STYLES * ORNAMENTS // 5760

    fun get(id: Int): HouseModel {
        val v = ((id % COUNT) + COUNT) % COUNT
        val shape = v % SHAPE_COMBINATIONS
        var g = shape
        val ornament = g % ORNAMENTS; g /= ORNAMENTS
        val canopy = g % CANOPY_STYLES; g /= CANOPY_STYLES
        val balcony = g % BALCONY_STYLES; g /= BALCONY_STYLES
        val wallForm = g % WALL_FORMS; g /= WALL_FORMS
        val roofForm = g % ROOF_FORMS
        val facade = v % 8
        val wall = (v / 8) % 16
        val roof = (v / 128) % 10
        val trim = (v / 1280) % 5
        val awning = ((v * 3 + v / 16) % 8)
        return HouseModel(v, roofForm, wallForm, balcony, canopy, ornament, facade, wall, roof, trim, awning)
    }
}
