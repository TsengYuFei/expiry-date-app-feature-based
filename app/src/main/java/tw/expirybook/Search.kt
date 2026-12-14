package tw.expirybook

data class Filter(val query: String = "", val tag: Long? = null, val status: Int = 0,
    val from: String? = null, val to: String? = null)

fun Rules.filter(items: List<Stuff>, f: Filter) = items.filter {
    it.status == f.status && (f.tag == null || f.tag in it.tags) &&
        (it.name.contains(f.query.trim(), true) || it.note.contains(f.query.trim(), true)) &&
        (f.from == null || it.expiry >= f.from) && (f.to == null || it.expiry <= f.to)
}.sortedWith(compareBy<Stuff> { it.expiry }.thenBy { it.id })
