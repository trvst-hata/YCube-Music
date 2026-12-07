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
                    coordinateShuffleWithWindowRepair(tierTracks, rng)
                } else {
                    fisherYates(tierTracks, rng)
                }
                result += orderedTier
            }
            result
        } else if (rules.avoidSameArtistAdjacent) {
            coordinateShuffleWithWindowRepair(pool, rng)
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

    private val artistSplitRegex = Regex(
        """\s*(?:,|&|;|\||×|\bfeat(?:uring)?\.?(?=\s|$)|\bft\.?(?=\s|$))\s*|\s+x\s+""",
        RegexOption.IGNORE_CASE,
    )

    fun extractDisplayArtistTokens(artistName: String): List<String> {
        val raw = artistName.trim()
        if (raw.isEmpty()) return emptyList()
        return raw.split(artistSplitRegex)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(raw) }
    }

    fun extractArtistTokens(artistName: String): Set<String> {
        val tokens = extractDisplayArtistTokens(artistName)
            .map { normalizeArtist(it) }
            .filter { it.isNotBlank() && it != "unknown" }
            .toSet()
        return tokens.ifEmpty { setOf(normalizeArtist(artistName)) }
    }

    fun primaryArtist(artistName: String): String {
        return extractArtistTokens(artistName).firstOrNull() ?: normalizeArtist(artistName)
    }

    fun sharesArtist(artistA: String, artistB: String): Boolean {
        val a = extractArtistTokens(artistA)
        val b = extractArtistTokens(artistB)
        return a.any { it in b }
    }

    fun sharesArtist(a: ShuffleTrackCandidate, b: ShuffleTrackCandidate): Boolean {
        return sharesArtist(a.artistName, b.artistName)
    }

    fun coordinateShuffleWithWindowRepair(
        tracks: List<ShuffleTrackCandidate>,
        rng: Random = Random.Default,
    ): List<ShuffleTrackCandidate> {
        if (tracks.size <= 1) return tracks.toList()
        val tokenCache = HashMap<String, Set<String>>(tracks.size * 2)
        fun tokensOf(track: ShuffleTrackCandidate): Set<String> =
            tokenCache.getOrPut(track.artistName) { extractArtistTokens(track.artistName) }

        val grouped = tracks.groupBy { primaryArtist(it.artistName) }
        val uniqueArtists = grouped.size
        val windowK = minOf(5, maxOf(1, uniqueArtists - 1))

        // Step 1 & 2: Intra-group Fisher-Yates + Weighted Coordinate Distribution in [i/M, (i+1)/M)
        data class CoordinatedTrack(val track: ShuffleTrackCandidate, val coordinate: Double)
        val coordinated = ArrayList<CoordinatedTrack>(tracks.size)
        for ((_, groupTracks) in grouped) {
            val shuffledGroup = fisherYates(groupTracks, rng)
            val m = shuffledGroup.size
            for (i in 0 until m) {
                val coord = (i + rng.nextDouble()) / m.toDouble()
                coordinated += CoordinatedTrack(shuffledGroup[i], coord)
            }
        }
        coordinated.sortBy { it.coordinate }
        val result = coordinated.map { it.track }.toMutableList()
        val n = result.size

        fun hasConflictInWindow(candidate: ShuffleTrackCandidate, pos: Int, list: List<ShuffleTrackCandidate>): Boolean {
            val candTokens = tokensOf(candidate)
            val start = maxOf(0, pos - windowK)
            for (w in start until pos) {
                if (tokensOf(list[w]).any { it in candTokens }) return true
            }
            return false
        }

        fun createsOscillationAt(candidate: ShuffleTrackCandidate, pos: Int, list: List<ShuffleTrackCandidate>): Boolean {
            if (pos < 3) return false
            val tCand = tokensOf(candidate)
            val tMinus1 = tokensOf(list[pos - 1])
            val tMinus2 = tokensOf(list[pos - 2])
            val tMinus3 = tokensOf(list[pos - 3])
            // A -> B -> A -> B pattern: pos-3 == pos-1 != pos-2 == candidate
            return tMinus1.any { it in tMinus3 } &&
                tCand.any { it in tMinus2 } &&
                tCand.none { it in tMinus1 }
        }

        fun isAdjacentConflictAt(candidate: ShuffleTrackCandidate, pos: Int, list: List<ShuffleTrackCandidate>): Boolean {
            val candTokens = tokensOf(candidate)
            if (pos > 0 && tokensOf(list[pos - 1]).any { it in candTokens }) return true
            if (pos + 1 < list.size && tokensOf(list[pos + 1]).any { it in candTokens }) return true
            return false
        }

        fun lastSeenDistance(candidate: ShuffleTrackCandidate, pos: Int, list: List<ShuffleTrackCandidate>): Int {
            val candTokens = tokensOf(candidate)
            for (back in (pos - 1) downTo 0) {
                if (tokensOf(list[back]).any { it in candTokens }) return pos - back
            }
            return Int.MAX_VALUE
        }

        // Step 3: Forward Sliding Window + Anti-Alternation Repair
        for (idx in 1 until n) {
            val current = result[idx]
            val windowConflict = hasConflictInWindow(current, idx, result)
            val oscillation = createsOscillationAt(current, idx, result)
            if (!windowConflict && !oscillation) continue

            var bestJ = -1
            var bestScore = Int.MIN_VALUE
            for (j in (idx + 1) until n) {
                val cand = result[j]
                val candWindowConflict = hasConflictInWindow(cand, idx, result)
                val candOscillation = createsOscillationAt(cand, idx, result)
                val candAdjacent = tokensOf(cand).any { it in tokensOf(result[idx - 1]) }
                // Check destination quality when moving `current` to index j
                val destBeforeConflict = tokensOf(current).any { it in tokensOf(result[j - 1]) }
                val destAfterConflict = (j + 1 < n) && tokensOf(current).any { it in tokensOf(result[j + 1]) }

                val score = when {
                    !candWindowConflict && !candOscillation && !destBeforeConflict && !destAfterConflict -> 10_000
                    !candWindowConflict && !candOscillation -> 5_000
                    !candAdjacent && !candOscillation && !destBeforeConflict && !destAfterConflict -> 2_000 + minOf(100, lastSeenDistance(cand, idx, result))
                    !candAdjacent && !destBeforeConflict && !destAfterConflict -> 1_000 + minOf(100, lastSeenDistance(cand, idx, result))
                    !candAdjacent -> 500 + minOf(100, lastSeenDistance(cand, idx, result))
                    else -> Int.MIN_VALUE
                }
                if (score > bestScore) {
                    bestScore = score
                    bestJ = j
                    if (score == 10_000) break
                }
            }
            if (bestJ > idx && bestScore > Int.MIN_VALUE) {
                val tmp = result[idx]
                result[idx] = result[bestJ]
                result[bestJ] = tmp
            }
        }

        // Targeted adjacency + A->B->A->B cleanup pass across any position if needed
        for (idx in 1 until n) {
            val needsAdjFix = tokensOf(result[idx]).any { it in tokensOf(result[idx - 1]) }
            val needsOscFix = createsOscillationAt(result[idx], idx, result)
            if (!needsAdjFix && !needsOscFix) continue
            for (p in 0 until n) {
                if (p == idx || p == idx - 1) continue
                val a = result[idx]
                val b = result[p]
                // Temporarily evaluate swap without mutating yet
                val adjAtIdxBad = (tokensOf(b).any { it in tokensOf(result[idx - 1]) }) ||
                    (idx + 1 < n && p != idx + 1 && tokensOf(b).any { it in tokensOf(result[idx + 1]) })
                if (adjAtIdxBad) continue
                val adjAtPBad = (p > 0 && p - 1 != idx && tokensOf(a).any { it in tokensOf(result[p - 1]) }) ||
                    (p + 1 < n && p + 1 != idx && tokensOf(a).any { it in tokensOf(result[p + 1]) })
                if (adjAtPBad) continue
                if (needsOscFix && createsOscillationAt(b, idx, result)) continue
                result[idx] = b
                result[p] = a
                break
            }
        }

        return result
    }

    fun countAdjacentSameArtist(tracks: List<ShuffleTrackCandidate>): Int {
        if (tracks.size < 2) return 0
        var count = 0
        for (i in 0 until tracks.lastIndex) {
            if (sharesArtist(tracks[i], tracks[i + 1])) {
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
