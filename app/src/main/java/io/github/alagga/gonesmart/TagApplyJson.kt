package io.github.alagga.gonesmart

import org.json.JSONArray
import org.json.JSONObject

/** The ordered-broadcast capability also binds the byte-for-byte request payload. */
internal object TagApplyJson {
    fun encode(edits: List<TagApplyPolicy.Edit>,restore:Boolean=false): String {
        val array=JSONArray()
        TagApplyPolicy.checked(edits,restore).forEach { edit ->
            array.put(JSONObject().put("id",edit.id).put("filename",edit.filename).put("digest",edit.digest)
                .put("indexed",JSONArray(edit.indexed)).put("replacements",JSONObject(edit.replacements)))
        }
        return array.toString().also { require(it.length<=TagApplyPolicy.MAX_PAYLOAD) }
    }
    fun decode(raw: String,restore:Boolean=false): List<TagApplyPolicy.Edit> {
        require(raw.length<=TagApplyPolicy.MAX_PAYLOAD)
        val array=JSONArray(raw)
        require(array.length() in 1..TagApplyPolicy.MAX_TRACKS)
        return TagApplyPolicy.checked((0 until array.length()).map { i ->
            val o=array.getJSONObject(i)
            require(o.keys().asSequence().toSet()==setOf("id","filename","digest","indexed","replacements"))
            val indexed=o.getJSONArray("indexed")
            val values=o.getJSONObject("replacements")
            TagApplyPolicy.Edit(o.getLong("id"),o.getString("filename"),o.getString("digest"),
                (0 until indexed.length()).map { indexed.get(it) as String },
                values.keys().asSequence().associateWith { values.get(it) as String })
        },restore)
    }
}
