package eu.darken.butler.common.files.mediastore

/** Hands finished files to the system's media scanner, so media apps see them. */
interface MediaScanner {

    /**
     * Suspends until every path called back or the scanner's own time limit passed.
     * Never throws, except [kotlinx.coroutines.CancellationException].
     */
    suspend fun scan(paths: List<String>): Result

    data class Result(
        val requested: Int,
        val completed: Int,
        val indexed: Int,
        val error: Throwable? = null,
    ) {
        val isComplete: Boolean
            get() = error == null && completed == requested
    }
}
