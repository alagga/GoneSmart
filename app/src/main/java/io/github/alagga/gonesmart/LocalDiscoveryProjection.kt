package io.github.alagga.gonesmart

/** Keep entity boundaries. A comma in a single artist name must not create a new artist. */
internal fun readDiscoveryTags(host: Any): Map<Long, DiscoveryTags> =
    GmmpReadOnlySql.query(host, """
        SELECT at.song_id, a.artist, NULL AS genre, NULL AS composer
        FROM artist_tracks at JOIN artists a ON a.artist_id = at.artist_id
        UNION ALL
        SELECT gt.song_id, NULL, g.genre, NULL
        FROM genre_tracks gt JOIN genres g ON g.genre_id = gt.genre_id
        UNION ALL
        SELECT ct.song_id, NULL, NULL, c.composer
        FROM composer_tracks ct JOIN composers c ON c.composer_id = ct.composer_id
    """.trimIndent()) { cursor ->
        val tags = hashMapOf<Long, DiscoveryTags>()
        var count = 0
        while (cursor.moveToNext()) {
            check(++count <= 400000)
            val row = tags.getOrPut(cursor.getLong(0)) { DiscoveryTags() }
            if (!cursor.isNull(1)) row.addArtist(cursor.getString(1))
            if (!cursor.isNull(3)) row.addComposer(cursor.getString(3))
            if (!cursor.isNull(2)) row.addGenre(cursor.getString(2))
        }
        tags
    }
