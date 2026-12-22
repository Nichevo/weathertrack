package app.weathertrack.core.util

/** Reads what Dropbox's error answers mean, so a passing problem is never taken for a lost sign-in or a missing file. */
object DropboxAnswers {
    /** True only when Dropbox says the sign-in itself is dead (revoked or unlinked), not for other errors. */
    fun signInEnded(code: Int, body: String): Boolean = (code == 400 || code == 401) && "invalid_grant" in body

    /** True when the asked-for file isn't there. Dropbox answers 409 for several other things too. */
    fun notFound(code: Int, body: String): Boolean = code == 409 && "not_found" in body
}
