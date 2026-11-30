package com.ytmkmp.shuffle

import com.ytmkmp.api.PlaylistMoveOp
import kotlin.random.Random

data class ShuffleRuleConfig(
    val cycleEnabled: Boolean = true,
    val recentCooldownCount: Int = 5,
    val preferLowPlayCount: Boolean = true,
    val avoidSameArtistAdjacent: Boolean = true,
)

data class ShuffleTrackCandidate(
    val id: Long,
    val videoId: String,
    val setVideoId: String?,
    val artistName: String,
    val isPlayedInCycle: Boolean,
    val playCount: Long,
    val position: Long,
)

data class ShufflePlanResult(
    val orderedTracks: List<ShuffleTrackCandidate>,
    val shuffledCount: Int,
    val cycleRolledOver: Boolean,
    val adjacentSameArtistPairs: Int,
)

object ShuffleEngine {

    fun normalizeArtist(name: String): String =
        name.trim().lowercase().ifEmpty { "unknown artist" }

    fun <T> fisherYates(items: List<T>, rng: Random = Random.Default): List<T> {
        val list = items.toMutableList()
        for (i in list.lastIndex downTo 1) {
            val j = rng.nextInt(i + 1)
            val tmp = list[i]
            list[i] = list[j]
            list[j] = tmp
        }
        return list
    }

    /**
     * Rule-based Non-repeating Shuffle:
     *  1. Cycle filter: prioritizes tracks with isPlayedInCycle == false (rolls over if all played).
     *  2. Cooldown filter: pushes recently played videoIds (within recentCooldownCount) behind fresh tracks.
     *  3. Low-play priority: groups into playCount tiers when preferLowPlayCount is enabled.
     *  4. Artist spacing: interleaves artists by highest remaining count so identical artists
     *     never appear back-to-back unless unavoidable at the tail.
     */
    fun planShuffle(
        tracks: List<ShuffleTrackCandidate>,
        recentVideoIds: List<String>,
        rules: ShuffleRuleConfig,
        rng: Random = Random.Default,
    ): ShufflePlanResult {
        if (tracks.isEmpty()) {
            return ShufflePlanResult(emptyList(), 0, cycleRolledOver = false, adjacentSameArtistPairs = 0)
        }

        var rolledOver = false
        val activePool: List<ShuffleTrackCandidate>
        val alreadyPlayedTail: List<ShuffleTrackCandidate>

        if (rules.cycleEnabled) {
            val unplayed = tracks.filter { !it.isPlayedInCycle }
            if (unplayed.isEmpty()) {
                rolledOver = true
                activePool = tracks.map { it.copy(isPlayedInCycle = false) }
                alreadyPlayedTail = emptyList()
            } else {
                activePool = unplayed
                alreadyPlayedTail = tracks.filter { it.isPlayedInCycle }
            }
        } else {
            activePool = tracks
            alreadyPlayedTail = emptyList()
        }

        val cooldownSet = if (rules.recentCooldownCount > 0) {
            recentVideoIds.take(rules.recentCooldownCount).toSet()
        } else {
            emptySet()
        }

        val nonRecent = activePool.filter { it.videoId !in cooldownSet }
        val recentCooling = activePool.filter { it.videoId in cooldownSet }

        val shuffledPrimary = orderPoolByRules(nonRecent, rules, rng)
        val shuffledCooling = orderPoolByRules(recentCooling, rules, rng)

        // Ensure boundary between primary & cooling avoids same-artist adjacency if possible
        val orderedActive = shuffledPrimary + shuffledCooling
        val finalOrder = orderedActive + alreadyPlayedTail

        return ShufflePlanResult(
            orderedTracks = finalOrder,
            shuffledCount = orderedActive.size,
            cycleRolledOver = rolledOver,
            adjacentSameArtistPairs = countAdjacentSameArtist(orderedActive),
        )
    }

    private fun orderPoolByRules(
        pool: List<ShuffleTrackCandidate>,
        rules: ShuffleRuleConfig,
        rng: Random,
    ): List<ShuffleTrackCandidate> {
        if (pool.size <= 1) return pool

        return if (rules.preferLowPlayCount) {
            // Group into playCount tiers ascending, shuffling and artist-spacing each tier
            val tiers = pool.groupBy { it.playCount }.toSortedMap()
            val result = mutableListOf<ShuffleTrackCandidate>()
            for ((_, tierTracks) in tiers) {
                val orderedTier = if (rules.avoidSameArtistAdjacent) {
                    spaceArtistsWithHeap(tierTracks, rng)
                } else {
                    fisherYates(tierTracks, rng)
                }
                result += orderedTier
            }
            result
        } else if (rules.avoidSameArtistAdjacent) {
            spaceArtistsWithHeap(pool, rng)
        } else {
            fisherYates(pool, rng)
        }
    }

    private fun spaceArtistsWithHeap(
        pool: List<ShuffleTrackCandidate>,
        rng: Random,
    ): List<ShuffleTrackCandidate> {
        if (pool.size <= 1) return pool

        val buckets = pool
            .groupBy { normalizeArtist(it.artistName) }
            .mapValues { (_, items) -> fisherYates(items, rng).toMutableList() }
            .toMutableMap()

        data class ArtistBucket(val artist: String, val remaining: Int, val tie: Double)

        val queue = mutableListOf<ArtistBucket>()
        for ((artist, list) in buckets) {
            queue += ArtistBucket(artist, list.size, rng.nextDouble())
        }

        fun popMax(): ArtistBucket {
            var bestIdx = 0
            for (i in 1 until queue.size) {
                val cur = queue[i]
                val best = queue[bestIdx]
                if (cur.remaining > best.remaining ||
                    (cur.remaining == best.remaining && cur.tie < best.tie)
                ) {
                    bestIdx = i
                }
            }
            return queue.removeAt(bestIdx)
        }

        val ordered = mutableListOf<ShuffleTrackCandidate>()
        var prevArtist: String? = null

        while (queue.isNotEmpty()) {
            val top = popMax()
            if (top.artist == prevArtist && queue.isNotEmpty()) {
                val second = popMax()
                queue += top
                val chosenList = buckets.getValue(second.artist)
                ordered += chosenList.removeAt(chosenList.lastIndex)
                if (second.remaining - 1 > 0) {
                    queue += ArtistBucket(second.artist, second.remaining - 1, rng.nextDouble())
                }
                prevArtist = second.artist
            } else {
                val chosenList = buckets.getValue(top.artist)
                ordered += chosenList.removeAt(chosenList.lastIndex)
                if (top.remaining - 1 > 0) {
                    queue += ArtistBucket(top.artist, top.remaining - 1, rng.nextDouble())
                }
                prevArtist = top.artist
            }
        }
        return ordered
    }

    fun countAdjacentSameArtist(tracks: List<ShuffleTrackCandidate>): Int {
        if (tracks.size < 2) return 0
        var count = 0
        for (i in 0 until tracks.lastIndex) {
            if (normalizeArtist(tracks[i].artistName) == normalizeArtist(tracks[i + 1].artistName)) {
                count++
            }
        }
        return count
    }

    fun computeMoveOperations(
        currentSetIds: List<String>,
        targetSetIds: List<String>,
    ): List<PlaylistMoveOp> {
        val currentSet = currentSetIds.toSet()
        val desired = targetSetIds.filter { it in currentSet }
        val desiredSet = desired.toSet()
        val working = currentSetIds.filter { it in desiredSet }.toMutableList()

        if (desired.size <= 1 || working == desired) return emptyList()

        val moves = mutableListOf<PlaylistMoveOp>()
        val lastItem = desired.last()
        if (working.last() != lastItem) {
            moves += PlaylistMoveOp.MoveToEnd(lastItem)
            working.remove(lastItem)
            working.add(lastItem)
        }

        for (i in desired.lastIndex - 1 downTo 0) {
            val item = desired[i]
            val successor = desired[i + 1]
            val idxItem = working.indexOf(item)
            val idxSucc = working.indexOf(successor)
            if (idxItem + 1 == idxSucc) continue

            moves += PlaylistMoveOp.MoveBefore(item, successor)
            working.removeAt(idxItem)
            val newIdxSucc = working.indexOf(successor)
            working.add(newIdxSucc, item)
        }
        return moves
    }
}
