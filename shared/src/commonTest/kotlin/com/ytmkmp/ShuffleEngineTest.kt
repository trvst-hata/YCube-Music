package com.ytmkmp

import com.ytmkmp.api.PlaylistMoveOp
import com.ytmkmp.shuffle.ShuffleEngine
import com.ytmkmp.shuffle.ShuffleRuleConfig
import com.ytmkmp.shuffle.ShuffleTrackCandidate
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShuffleEngineTest {
    private fun track(id: Long, artist: String, playCount: Long = 0, played: Boolean = false) =
        ShuffleTrackCandidate(
            id = id,
            videoId = "v$id",
            setVideoId = "s$id",
            artistName = artist,
            isPlayedInCycle = played,
            playCount = playCount,
            position = id,
        )

    @Test
    fun planShuffleRespectsCycleCooldownLowPlayAndArtistSpacing() {
        val tracks = listOf(
            track(1, "Artist A", playCount = 0),
            track(2, "Artist A", playCount = 0),
            track(3, "Artist B", playCount = 0),
            track(4, "Artist B", playCount = 0),
            track(5, "Artist C", playCount = 3),
            track(6, "Artist D", playCount = 0, played = true),
        )
        val rules = ShuffleRuleConfig(
            cycleEnabled = true,
            recentCooldownCount = 1,
            preferLowPlayCount = true,
            avoidSameArtistAdjacent = true,
        )
        val result = ShuffleEngine.planShuffle(
            tracks = tracks,
            recentVideoIds = listOf("v5"),
            rules = rules,
            rng = Random(42),
        )

        assertFalse(result.cycleRolledOver)
        assertEquals(5, result.shuffledCount)
        assertEquals(0, result.adjacentSameArtistPairs)
        // Low play count (0) and non-recent tracks appear before playCount=3 / cooling track v5, and played v6 stays at tail
        assertEquals("v6", result.orderedTracks.last().videoId)
        assertEquals("v5", result.orderedTracks[4].videoId)
    }

    @Test
    fun planShuffleRollsOverWhenAllTracksPlayed() {
        val tracks = listOf(
            track(1, "Artist A", played = true),
            track(2, "Artist B", played = true),
        )
        val result = ShuffleEngine.planShuffle(tracks, emptyList(), ShuffleRuleConfig(), Random(7))
        assertTrue(result.cycleRolledOver)
        assertEquals(2, result.shuffledCount)
        assertTrue(result.orderedTracks.none { it.isPlayedInCycle })
    }

    @Test
    fun computeMoveOperationsProducesExactTargetOrder() {
        val current = listOf("s1", "s2", "s3", "s4", "s5")
        val target = listOf("s4", "s1", "s5", "s2", "s3")
        val moves = ShuffleEngine.computeMoveOperations(current, target)

        val sim = current.toMutableList()
        for (op in moves) {
            when (op) {
                is PlaylistMoveOp.MoveToEnd -> {
                    sim.remove(op.setVideoId)
                    sim.add(op.setVideoId)
                }
                is PlaylistMoveOp.MoveBefore -> {
                    sim.remove(op.setVideoId)
                    sim.add(sim.indexOf(op.successorSetVideoId), op.setVideoId)
                }
            }
        }
        assertEquals(target, sim)
    }

    @Test
    fun fullPoolFisherYatesPreservesEveryTrackExactlyOnceWithoutRepetition() {
        // Arrange
        val tracks = (1L..50L).map { id ->
            track(id = id, artist = "Artist ${(id % 5) + 1}")
        }
        val rules = ShuffleRuleConfig(
            cycleEnabled = false,
            recentCooldownCount = 0,
            preferLowPlayCount = false,
            avoidSameArtistAdjacent = true,
        )

        // Act
        val result = ShuffleEngine.planShuffle(
            tracks = tracks,
            recentVideoIds = emptyList(),
            rules = rules,
            rng = Random(12345),
        )

        // Assert
        assertEquals(50, result.orderedTracks.size)
        assertEquals(tracks.map { it.videoId }.toSet(), result.orderedTracks.map { it.videoId }.toSet())
        assertTrue(result.orderedTracks.map { it.videoId } != tracks.map { it.videoId })
        assertEquals(0, ShuffleEngine.countAdjacentSameArtist(result.orderedTracks))
    }

    @Test
    fun closedQueuePrioritizesUnplayedTracksBeforeAlreadyPlayedInCurrentCycle() {
        // Arrange
        val tracks = listOf(
            track(1, "Artist A", played = true),
            track(2, "Artist B", played = true),
            track(3, "Artist C", played = false),
            track(4, "Artist D", played = false),
        )

        // Act
        val result = ShuffleEngine.planShuffle(
            tracks = tracks,
            recentVideoIds = emptyList(),
            rules = ShuffleRuleConfig(cycleEnabled = true),
            rng = Random(99),
        )

        // Assert
        assertFalse(result.cycleRolledOver)
        assertEquals(2, result.shuffledCount)
        assertEquals(setOf("v3", "v4"), result.orderedTracks.take(2).map { it.videoId }.toSet())
        assertEquals(setOf("v1", "v2"), result.orderedTracks.drop(2).map { it.videoId }.toSet())
    }

    @Test
    fun oneShotCoordinateShuffleSixtyTracksProducesZeroAdjacentSameArtistAcrossSeeds() {
        var nextId = 1L
        val pool = buildList {
            for (i in 1..20) {
                add(track(nextId++, "Cậu Phát"))
            }
            for (i in 1..20) {
                add(track(nextId++, "Hoàng Dũng"))
            }
            for (i in 1..20) {
                val artIdx = ((i - 1) % 10) + 1
                add(track(nextId++, "Artist $artIdx"))
            }
        }
        val expectedIds = pool.map { it.videoId }.toSet()

        for (seed in 1L..10L) {
            val result = ShuffleEngine.planShuffle(
                tracks = pool,
                recentVideoIds = emptyList(),
                rules = ShuffleRuleConfig(avoidSameArtistAdjacent = true, cycleEnabled = true),
                rng = Random(seed),
            )
            assertEquals(60, result.orderedTracks.size)
            assertEquals(expectedIds, result.orderedTracks.map { it.videoId }.toSet())
            assertEquals(
                0,
                ShuffleEngine.countAdjacentSameArtist(result.orderedTracks),
                "Seed $seed produced adjacent same-artist pair",
            )
        }
    }

    @Test
    fun splitsCollabArtistsAndPreventsAdjacentSharedArtistSpacing() {
        assertEquals(
            listOf("Hoàng Dũng", "Grey D"),
            ShuffleEngine.extractDisplayArtistTokens("Hoàng Dũng feat. Grey D"),
        )
        assertEquals(
            listOf("Cậu Phát", "Minh", "Trúc"),
            ShuffleEngine.extractDisplayArtistTokens("Cậu Phát, Minh x Trúc"),
        )
        assertTrue(ShuffleEngine.sharesArtist("Hoàng Dũng", "Hoàng Dũng feat. Grey D"))
        assertTrue(ShuffleEngine.sharesArtist("Grey D", "Hoàng Dũng ft. Grey D"))
        assertTrue(ShuffleEngine.sharesArtist("A & B", "B & C"))
        assertFalse(ShuffleEngine.sharesArtist("Sơn Tùng", "Hoàng Dũng"))

        val collabTracks = listOf(
            track(1L, "Hoàng Dũng"),
            track(2L, "Hoàng Dũng feat. Grey D"),
            track(3L, "Grey D"),
            track(4L, "Cậu Phát & Hoàng Dũng"),
            track(5L, "Đen Vâu"),
            track(6L, "Vũ"),
            track(7L, "Mỹ Tâm"),
            track(8L, "Hà Anh Tuấn"),
        )
        for (seed in 1L..5L) {
            val res = ShuffleEngine.planShuffle(
                tracks = collabTracks,
                recentVideoIds = emptyList(),
                rules = ShuffleRuleConfig(avoidSameArtistAdjacent = true, cycleEnabled = false),
                rng = Random(seed),
            )
            assertEquals(0, ShuffleEngine.countAdjacentSameArtist(res.orderedTracks))
        }
    }
}
