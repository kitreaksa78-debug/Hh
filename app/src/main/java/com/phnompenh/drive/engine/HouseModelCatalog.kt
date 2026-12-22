package com.phnompenh.drive.engine

/**
 * Catalogue of Phnom Penh 3D house models. Each id maps to a unique combination of
 * facade bay variant, wall paint, roof colour/material, trim finish, awning colour and
 * 3D feature bits (front porch, Khmer roof finials, corner quoins). The mixed-radix
 * first four fields are injective for every id in 0 until COUNT, so all 5,200 models
 * are different from each other.
 */
data class HouseModel(
    val id: Int,
    val facadeVariant: Int, // facade bay tile index 0..7 within the building category set
    val wallColor: Int,     // index into kKhmerWallPal (0..15)
    val roofStyle: Int,     // 0..9 roof colour/material palette
    val trimStyle: Int,     // 0..4 trim concrete / brick / ivory / grey
    val awningStyle: Int,   // 0..7 awning / shop sign canvas colour
    val featureMask: Int    // bit 0 porch, bit 1 Khmer roof finials, bit 2 corner quoins
)

object HouseModelCatalog {
    const val COUNT = 5200

    fun get(id: Int): HouseModel {
        val v = ((id % COUNT) + COUNT) % COUNT
        val facade = v % 8
        val wall = (v / 8) % 16
        val roof = (v / 128) % 10
        val trim = (v / 1280) % 5
        val awning = ((v * 3 + v / 16) % 8)
        val feature = ((v * 5 + v / 32) % 8)
        return HouseModel(v, facade, wall, roof, trim, awning, feature)
    }
}
