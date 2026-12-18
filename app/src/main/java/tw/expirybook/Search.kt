package tw.expirybook

data class Filter(
    val query: String = "",
    val tags: Set<Long> = emptySet(),
    val status: Int = 0,
    val from: String? = null,
    val to: String? = null
) {
    fun toggleTag(id: Long): Filter = copy(tags = if (id in tags) tags - id else tags + id)
    fun clearTags(): Filter = copy(tags = emptySet())
    fun selectOnlyTag(id: Long): Filter = copy(tags = setOf(id))
}

fun Rules.filter(items: List<Stuff>, f: Filter) = items.filter {
    it.status == f.status && it.tags.containsAll(f.tags) &&
        (it.name.contains(f.query.trim(), true) || it.note.contains(f.query.trim(), true)) &&
        (f.from == null || it.expiry >= f.from) && (f.to == null || it.expiry <= f.to)
}.sortedWith(compareBy<Stuff> { it.expiry }.thenBy { it.id })
