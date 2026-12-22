package mirror

/** Session-only FIFO. Call from one UI thread; no storage or network access. */
data class TryOnRequest<T>(
    val id: Long, val person: T, val garment: T, val category: String, val photoType: String
) {
    fun sameInputs(other: TryOnRequest<T>): Boolean =
        person === other.person && garment === other.garment &&
            category == other.category && photoType == other.photoType
}
data class TryOnResult<T>(val request: TryOnRequest<T>, val image: T)

class TryOnQueue<T> {
    private var nextId = 0L
    var pending: List<TryOnRequest<T>> = emptyList()
        private set
    var active: TryOnRequest<T>? = null
        private set
    var history: List<TryOnResult<T>> = emptyList()
        private set
    private var discardActive = false

    fun newRequest(person: T, garment: T, category: String, photoType: String) =
        TryOnRequest(++nextId, person, garment, category, photoType)

    // Keep a maximum of 3 outstanding jobs and 4 completed images in memory.
    fun cached(request: TryOnRequest<T>) = history.firstOrNull { it.request.sameInputs(request) }
    fun contains(request: TryOnRequest<T>) =
        (!discardActive && active?.sameInputs(request) == true) || pending.any { it.sameInputs(request) }
    fun enqueue(request: TryOnRequest<T>): Boolean {
        if (cached(request) != null || contains(request) || pending.size + (if (active == null) 0 else 1) >= 3) return false
        pending = pending + request
        return true
    }
    fun startNext(): TryOnRequest<T>? {
        if (active != null || pending.isEmpty()) return null
        return pending.first().also { active = it; pending = pending.drop(1); discardActive = false }
    }
    fun finish(id: Long, image: T?): TryOnResult<T>? {
        val job = active?.takeIf { it.id == id } ?: return null
        active = null
        val result = if (!discardActive && image != null) TryOnResult(job, image) else null
        discardActive = false
        if (result != null) history = (listOf(result) + history).take(4)
        return result
    }
    fun isDiscarded(id: Long) = active?.id != id || discardActive
    fun removePending(id: Long) { pending = pending.filterNot { it.id == id } }
    fun removeResult(id: Long) { history = history.filterNot { it.request.id == id } }
    fun clear() { pending = emptyList(); history = emptyList(); discardActive = active != null }
}
