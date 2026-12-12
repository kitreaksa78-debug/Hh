package com.phnompenh.drive

import com.phnompenh.drive.engine.GlbKind
import com.phnompenh.drive.engine.GlbLibraryBuilder
import com.phnompenh.drive.engine.GlbParser
import com.phnompenh.drive.engine.VehicleModel
import com.phnompenh.drive.engine.vehicleDims
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GlbModelTest {

    /** One or more triangles (0,0,0) (1,0,0) (0,1,0), node translated by +1 on X. */
    private fun triangleGlb(triCount: Int = 1): ByteArray {
        val idxCount = triCount * 3
        val idxBytes = idxCount * 2
        val idxPadded = ((idxBytes + 3) / 4) * 4
        val totalBin = 36 + idxPadded
        val json = """
            {"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],
             "nodes":[{"mesh":0,"translation":[1,0,0]}],
             "meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1,"material":0}]}],
             "materials":[{"pbrMetallicRoughness":{"baseColorFactor":[1,0,0,1],"metallicFactor":0,"roughnessFactor":0.5}}],
             "accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},
                          {"bufferView":1,"componentType":5123,"count":$idxCount,"type":"SCALAR"}],
             "bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":$idxBytes}],
             "buffers":[{"byteLength":$totalBin}]}
        """.trimIndent()
        val bin = ByteBuffer.allocate(totalBin).order(ByteOrder.LITTLE_ENDIAN)
        val pos = floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f)
        for (f in pos) bin.putFloat(f)
        repeat(triCount) {
            bin.putShort(0); bin.putShort(1); bin.putShort(2)
        }
        return buildGlb(json, bin.array())
    }

    private fun buildGlb(json: String, bin: ByteArray): ByteArray {
        var jsonBytes = json.toByteArray(Charsets.UTF_8)
        val jsonPad = (4 - jsonBytes.size % 4) % 4
        jsonBytes = jsonBytes + ByteArray(jsonPad) { 0x20 }
        val binPad = (4 - bin.size % 4) % 4
        val binBytes = bin + ByteArray(binPad)
        val total = 12 + 8 + jsonBytes.size + 8 + binBytes.size
        val bb = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(0x46546C67); bb.putInt(2); bb.putInt(total)
        bb.putInt(jsonBytes.size); bb.putInt(0x4E4F534A); bb.put(jsonBytes)
        bb.putInt(binBytes.size); bb.putInt(0x004E4942); bb.put(binBytes)
        return bb.array()
    }

    @Test
    fun parsesTriangleWithNodeTranslationAndGeneratedNormals() {
        val model = GlbParser.parse(triangleGlb())
        assertEquals(1, model.parts.size)
        val part = model.parts[0]
        assertEquals(3, part.vertexCount)
        assertEquals(1f, part.positions[0], 1e-5f)   // translated by +1 on X
        assertEquals(2f, part.positions[3], 1e-5f)
        assertEquals(1f, part.normals[2], 1e-4f)     // +Z face normal generated
        assertEquals(1f, part.material.baseColor[0], 1e-5f)
        assertEquals(0f, part.material.metallic, 1e-5f)
        assertEquals(1f, model.boundsMin[0], 1e-5f)
        assertEquals(2f, model.boundsMax[0], 1e-5f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonGlbBytes() {
        GlbParser.parse(ByteArray(64) { 7 })
    }

    @Test
    fun scalesVehicleToSimulatedLengthAndGroundsIt() {
        val glb = triangleGlb(triCount = 1500)
        val manifest = """{"vehicles":[{"file":"models/mint/vehicle_01.glb","name":"Red Sedan","class":"sedan"}],
            "people":[{"file":"models/mint/person_01.glb","name":"Walker"}], "trees":[]}"""
        val lib = GlbLibraryBuilder.build(manifest) { glb }
        assertEquals(1, lib.vehicles[VehicleModel.SEDAN].size)
        assertEquals(1, lib.people.size)
        val car = lib.vehicles[VehicleModel.SEDAN][0]
        assertEquals(vehicleDims(VehicleModel.SEDAN).length, car.length, 1e-3f)
        val mesh = car.parts[0].mesh
        assertEquals(0f, mesh.boundsMin.y, 1e-4f)   // sits on the ground
        val person = lib.people[0]
        assertEquals(1.70f, person.height, 1e-3f)
        assertEquals(GlbKind.PERSON, person.kind)
        assertNotNull(lib.log)
    }

    @Test
    fun missingAssetIsLoggedNotFatal() {
        val manifest = """{"people":[{"file":"models/mint/person_01.glb","name":"Walker"}]}"""
        val lib = GlbLibraryBuilder.build(manifest) { null }
        assertTrue(lib.people.isEmpty())
        assertTrue(lib.log.any { it.contains("missing") })
    }

    @Test
    fun classifiesVehicleNames() {
        assertEquals(VehicleModel.TUKTUK, GlbLibraryBuilder.classifyVehicle(null, "Tuk Tuk"))
        assertEquals(VehicleModel.MOTO, GlbLibraryBuilder.classifyVehicle("moto", "Red thing"))
        assertEquals(VehicleModel.BUS, GlbLibraryBuilder.classifyVehicle("", "City Bus"))
        assertEquals(VehicleModel.PICKUP, GlbLibraryBuilder.classifyVehicle("", "Pickup Truck"))
        assertEquals(VehicleModel.SEDAN, GlbLibraryBuilder.classifyVehicle("", "Blue Car"))
        assertEquals(-1, GlbLibraryBuilder.classifyVehicle("", "Bicycle"))
    }
}
