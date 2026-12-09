package com.phnompenh.drive

import com.phnompenh.drive.engine.CharacterRig
import com.phnompenh.drive.engine.EnvironmentMeshLibrary
import com.phnompenh.drive.engine.Game
import com.phnompenh.drive.engine.InputState
import com.phnompenh.drive.engine.LandmarkLibrary
import com.phnompenh.drive.engine.PropKind
import com.phnompenh.drive.engine.VehicleMeshLibrary
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EngineSimulationTest {

    private fun resolveAsset(relPath: String): File {
        val candidates = listOf(
            File("src/main/assets/$relPath"),
            File("app/src/main/assets/$relPath")
        )
        return candidates.first { it.exists() }
    }

    @Test
    fun loadsRealMapAndSimulatesCleanly() {
        val mapBytes = resolveAsset("map.ppmap").readBytes()
        val game = Game()
        assertTrue("MapData should load valid map.ppmap", game.init(mapBytes))
        assertTrue("Should load roads", game.map.roads.isNotEmpty())
        assertTrue("Should load buildings", game.map.buildings.isNotEmpty())
        assertTrue("Should load water polygons", game.map.waters.isNotEmpty())
        assertTrue("Should spawn traffic", game.traffic.isNotEmpty())
        assertTrue("Should spawn pedestrians", game.peds.isNotEmpty())

        val input = InputState(throttle = 1f, steer = 0.25f)
        repeat(120) {
            game.update(1f / 30f, input)
            assertFalse("Player X must stay finite", game.px.isNaN() || game.px.isInfinite())
            assertFalse("Player Z must stay finite", game.pz.isNaN() || game.pz.isInfinite())
            assertFalse("Camera Y must stay finite", game.camY.isNaN() || game.camY.isInfinite())
        }
        assertTrue("Vehicle should move under throttle", game.distanceDriven > 0f)
    }

    @Test
    fun loadsRealHumanMeshAndBuildsProceduralLibraries() {
        val mapBytes = resolveAsset("map.ppmap").readBytes()
        val game = Game()
        assertTrue(game.init(mapBytes))

        val meshBytes = resolveAsset("human_real.ppmesh").readBytes()
        val rig = CharacterRig()
        rig.build()
        assertTrue("Should parse human_real.ppmesh", rig.loadRealMesh(meshBytes))
        assertTrue("Rig should report real mesh loaded", rig.hasRealMesh())

        val playerMesh = com.phnompenh.drive.engine.MeshData()
        rig.emitPosedMesh(
            playerMesh,
            com.phnompenh.drive.engine.MeshLODLevel.LOD0,
            com.phnompenh.drive.engine.CharAnimState.IDLE,
            0f,
            com.phnompenh.drive.engine.M4.identity(),
            variantId = 0,
            preferArticulated = true
        )
        playerMesh.computeBounds()
        assertFalse("Articulated hero mesh must not be empty", playerMesh.empty())
        assertTrue("Hero height should be realistic human stature", playerMesh.boundsMax.y > 1.55f && playerMesh.boundsMax.y < 1.95f)
        for (i in 0 until playerMesh.vertCount * 15) {
            assertFalse("Character vertex floats must be finite", playerMesh.verts[i].isNaN() || playerMesh.verts[i].isInfinite())
        }

        val pedMesh = com.phnompenh.drive.engine.MeshData()
        rig.emitPosedMesh(
            pedMesh,
            com.phnompenh.drive.engine.MeshLODLevel.LOD1,
            com.phnompenh.drive.engine.CharAnimState.WALK,
            1.2f,
            com.phnompenh.drive.engine.M4.identity(),
            variantId = 5,
            preferArticulated = true
        )
        assertFalse("Articulated pedestrian mesh must not be empty", pedMesh.empty())

        val vehicles = VehicleMeshLibrary().apply { buildAll() }
        assertTrue("Should build 14 vehicle archetypes", vehicles.count() >= 14)
        val tuktuk = vehicles.get(com.phnompenh.drive.engine.VehicleModel.TUKTUK)
        assertTrue("Tuk-Tuk must have 3 wheels", tuktuk.wheels.size == 3)
        assertFalse("Tuk-Tuk LOD0 body must not be empty", tuktuk.body.lods[0].empty())

        val landmarks = LandmarkLibrary().apply { buildAll(game) }
        assertTrue("Should build 30+ Phnom Penh landmarks & skyline towers", landmarks.instances.size >= 30)
        val monument = landmarks.instances.first().lodGroup.lods[0]
        assertTrue("Independence Monument should stand tall (~28-35m)", monument.boundsMax.y > 26f)
        val tallest = landmarks.instances.maxOf { it.lodGroup.lods[0].boundsMax.y }
        assertTrue("Phnom Penh skyline should include 200m+ towers (The Peak / Morgan Tower)", tallest > 200f)

        val env = EnvironmentMeshLibrary().apply { buildAll() }
        assertTrue("Should build environmental props", env.getProp(PropKind.TREE).lods[0].indices.isNotEmpty())
        assertTrue("Should build palm tree props", env.getProp(PropKind.PALM_TREE).lods[0].indices.isNotEmpty())

        val roadPt = FloatArray(3)
        assertTrue("Preah Norodom Blvd should resolve near (15, 88)", game.map.nearestRoadPoint(15f, 88f, 40f, roadPt))
        assertTrue("Spawn point must be on drivable asphalt", game.map.isOnRoad(roadPt[0], roadPt[1], 0f))

        val roadsVec = com.phnompenh.drive.gl.WorldGeometryBuilder.buildRoadVertices(game)
        assertTrue("Road geometry should build non-empty vertices", roadsVec.vertCount8 > 10_000)
        assertTrue("Road vertex buffer must stay compact (< 7.5M floats) to avoid mobile OOM", roadsVec.size < 7_500_000)
        roadsVec.clearAndRelease()
    }

    @Test
    fun buildsAllMapBuildingChunksCleanly() {
        val mapBytes = resolveAsset("map.ppmap").readBytes()
        val game = Game()
        assertTrue(game.init(mapBytes))

        val grid = game.map.grid
        assertFalse("Spatial grid must not be empty", grid.empty)

        val scratch = com.phnompenh.drive.gl.FloatVec(16384)
        var totalBuildingsBuilt = 0
        var maxChunkFloats = 0

        for (cz in 0 until grid.cellsZ) {
            for (cx in 0 until grid.cellsX) {
                scratch.clear()
                val count = com.phnompenh.drive.gl.WorldGeometryBuilder.buildChunkVertices(game.map, cx, cz, scratch)
                totalBuildingsBuilt += count
                if (scratch.size > maxChunkFloats) maxChunkFloats = scratch.size
                assertTrue("Chunk float size must remain multiple of 8", scratch.size % 8 == 0)
                for (i in 0 until scratch.size) {
                    val v = scratch.data[i]
                    assertFalse("Chunk vertex float must be finite at ($cx,$cz)", v.isNaN() || v.isInfinite())
                }
            }
        }
        scratch.clearAndRelease()

        assertTrue("Expected > 10,000 buildings built across Phnom Penh grid, got $totalBuildingsBuilt", totalBuildingsBuilt > 10_000)
        assertTrue("Single chunk must remain well under 2 MB cap, got $maxChunkFloats floats", maxChunkFloats < 1_000_000)
    }
}
