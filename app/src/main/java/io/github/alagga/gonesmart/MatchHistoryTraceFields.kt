package io.github.alagga.gonesmart

internal fun MatchHistoryTrace.match(type: String, match: LocalRecommendationMatch, rank: Int?) {
    row(type, rank, match.track.id, match.track.artist, match.track.title,
        match.recommendation.artist, match.recommendation.title,
        match.recommendation.contributions.joinToString(",") { it.provider.name + ":" + it.seed.track.id + ":" + it.weightedScore },
        match.matchScore, match.titleScore, match.artistScore, match.versionScore,
        match.finalScore, match.rankingScore, match.ratingStars,
        match.ratingMultiplier, match.eraMultiplier, match.recentAddedMultiplier, match.liveMultiplier)
}
