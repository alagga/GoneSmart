package io.github.alagga.gonesmart

import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/** A local, play-weighted reminiscence-bump approximation, never an actual age. */
internal data class WrappedMusicAge(val years: Int, val startYear: Int, val coveragePercent: Int) {
    val freshness: Float get() = (1f - (years - 20) / 50f).coerceIn(0f, 1f)

    data class Assessment(val age: WrappedMusicAge?, val status: String)

    companion object {
        const val CAPTURE_VERSION = 2
        private fun valid(year: Int, reference: Int) = year in 1901..reference
        private fun index(snapshot: WrappedSnapshot?): Map<String, WrappedTrack> =
            snapshot?.tracks.orEmpty().filter { it.path.isNotBlank() }
                .groupBy { it.path }.filterValues { it.size == 1 }.mapValues { it.value.single() }

        private fun yearOf(track: WrappedTrack, index: Map<String, WrappedTrack>, reference: Int): Int {
            if (valid(track.releaseYear, reference)) return track.releaseYear
            val match = index[track.path] ?: return 0
            return match.releaseYear.takeIf {
                valid(it, reference) && match.title == track.title && match.artist == track.artist
            } ?: 0
        }

        fun enrichSnapshot(previous: WrappedSnapshot, current: WrappedSnapshot): WrappedSnapshot {
            val matches = index(current)
            val counts = previous.tracks.groupingBy { it.path }.eachCount()
            val reference = Instant.ofEpochMilli(current.capturedAt).atZone(ZoneId.systemDefault()).year
            return previous.copy(tracks = previous.tracks.map { track ->
                if (counts[track.path] != 1) track else
                    track.copy(releaseYear = yearOf(track, matches, reference))
            }, releaseYearsCaptured = previous.releaseYearsCaptured || current.releaseYearsCaptured,
                releaseYearCaptureVersion = current.releaseYearCaptureVersion)
        }

        fun assess(counted: List<Pair<WrappedTrack, Long>>, period: WrappedPeriod,
                   metadata: WrappedSnapshot? = null): Assessment {
            val reference = when {
                period.key.startsWith("year:") -> period.key.removePrefix("year:").toIntOrNull()
                period.key.startsWith("month:") -> period.key.removePrefix("month:").take(4).toIntOrNull()
                else -> null
            } ?: Instant.ofEpochMilli(period.end.capturedAt).atZone(ZoneId.systemDefault()).year
            if (reference !in 1905..9999) return Assessment(null, "Invalid recap year.")
            val matches = index(metadata)
            val counts = counted.groupingBy { it.first.path }.eachCount()
            val played = counted.filter { it.second > 0L }
            val total = played.sumOf { it.second }
            if (total <= 0L) return Assessment(null, "No counted plays in this period.")
            val yearPlays = LongArray(reference - 1900)
            val yearTracks = IntArray(reference - 1900)
            val distinctSongs = mutableSetOf<Triple<String, String, Int>>()
            for ((track, plays) in played) {
                val year = yearOf(track, if (counts[track.path] == 1) matches else emptyMap(), reference)
                if (!valid(year, reference)) continue
                yearPlays[year - 1901] += plays
                if (distinctSongs.add(Triple(track.artist.trim().lowercase(java.util.Locale.ROOT),
                        track.title.trim().lowercase(java.util.Locale.ROOT), year))) yearTracks[year - 1901]++
            }
            val known = yearPlays.sum()
            val coverage = (known.toDouble() / total * 100).roundToInt().coerceIn(0, 100)
            val detail = "${yearTracks.sum()} distinct dated songs · $coverage% of plays dated."
            if (known == 0L) return Assessment(null, "No valid release years for played songs.")
            if (yearTracks.sum() < 5) return Assessment(null, "$detail At least 5 songs required.")
            val mean = yearPlays.indices.sumOf { (it + 1901).toDouble() * yearPlays[it] } / known
            var best = -1
            var bestPlays = -1L
            var bestDistance = Double.POSITIVE_INFINITY
            for (offset in 0..(yearPlays.size - 5)) {
                if ((offset..offset + 4).sumOf { yearTracks[it] } < 5) continue
                val plays = (offset..offset + 4).sumOf { yearPlays[it] }
                val distance = abs(offset + 1903 - mean)
                if (plays > bestPlays || plays == bestPlays && distance <= bestDistance) {
                    best = offset
                    bestPlays = plays
                    bestDistance = distance
                }
            }
            if (best < 0) return Assessment(null, "$detail No five-year era contains 5 songs.")
            val start = best + 1901
            return Assessment(WrappedMusicAge(reference - (start + 2) + 18, start, coverage), detail)
        }
    }
}
