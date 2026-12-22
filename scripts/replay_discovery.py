"""Export a private temporary test fixture from a read-only GMMP backup. No network."""
import json
from pathlib import Path
import sqlite3
import sys

db = sqlite3.connect(Path(sys.argv[1]).resolve().as_uri() + "?mode=ro", uri=True)
cursor = db.execute("""
SELECT t.song_id, t.track_name, t.track_year, t.song_rating,
    (SELECT json_group_array(a.artist) FROM artist_tracks l JOIN artists a USING(artist_id)
     WHERE l.song_id = t.song_id),
    (SELECT json_group_array(g.genre) FROM genre_tracks l JOIN genres g USING(genre_id)
     WHERE l.song_id = t.song_id),
    (SELECT json_group_array(c.composer) FROM composer_tracks l JOIN composers c USING(composer_id)
     WHERE l.song_id = t.song_id)
FROM tracks t WHERE t.track_placeholder = 0 ORDER BY t.song_id
""")
for ident, title, year, rating, artists, genres, composers in cursor:
    print(json.dumps([ident, title or "", year or 0, rating or 0, json.loads(artists), json.loads(genres), json.loads(composers)]))
