package io.github.alagga.gonesmart

/** Classify a previous operation only after its native jobs are terminal.
 * No decision here performs a file write. A subsequent edit starts from scratch. */
internal object TagRetryPolicy {
    enum class Outcome(val state:String) {
        ORIGINAL("reverted"), APPLIED("verified"), ARCHIVE("archived")
    }

    fun decide(fileBefore:Boolean,indexBefore:Boolean,fileAfter:Boolean,indexAfter:Boolean,
               peersMatch:Boolean,genreOnly:Boolean,explicit:Boolean):Outcome? {
        val original=fileBefore && indexBefore
        val applied=fileAfter && indexAfter
        if(!original && !applied) return null
        if(!peersMatch) {
            // A later track edit on the album invalidates the historical peer snapshot.
            // Never report a verified rollback or create an undo from this conflict.
            return if(explicit || (genreOnly && original)) Outcome.ARCHIVE else null
        }
        return if(original) Outcome.ORIGINAL else Outcome.APPLIED
    }
}
