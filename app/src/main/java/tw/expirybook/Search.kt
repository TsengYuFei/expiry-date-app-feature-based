package tw.expirybook

data class Filter(val query: String = "", val status: Int = 0,
    val from: String? = null, val to: String? = null, val tags: TagFilter = TagFilter())

data class TagFilter(
    val groupId: Long? = null,
    val tagIds: Set<Long> = emptySet(),
    val focusedGroup: Long? = null,
    val expanded: Boolean = false
) {
    val isEmpty get() = groupId == null && tagIds.isEmpty()

    fun clickGroup(id: Long, groupTags: List<Tag>): TagFilter {
        val hasExplicitTags = groupTags.any { it.id in tagIds }
        if (focusedGroup == id && (expanded || groupId == id || hasExplicitTags)) return copy(expanded = !expanded)
        return copy(
            groupId = id.takeUnless { hasExplicitTags },
            focusedGroup = id, expanded = false
        )
    }

    fun toggleTag(tag: Tag): TagFilter = copy(
        groupId = groupId.takeUnless { it == tag.groupId },
        tagIds = if (tag.id in tagIds) tagIds - tag.id else tagIds + tag.id
    )

    fun withAvailable(groups: List<TagGroup>, tags: List<Tag>): TagFilter {
        val ids = groups.map { it.id }.toSet()
        return copy(
            groupId = groupId?.takeIf { it in ids },
            tagIds = tagIds.intersect(tags.map { it.id }.toSet()),
            focusedGroup = focusedGroup?.takeIf { it in ids },
            expanded = expanded && focusedGroup in ids
        )
    }

    // Across groups, the first explicitly selected group defines the candidate items (TC25).
    fun scopeGroup(tags: List<Tag>): Long? {
        val groupsByTag = tags.associate { it.id to it.groupId }
        val selectedGroups = tagIds.mapNotNull(groupsByTag::get)
        val firstGroup = selectedGroups.firstOrNull()
        return firstGroup?.takeIf { selectedGroups.any { id -> id != it } || (groupId != null && groupId != it) }
    }
}

fun Rules.filter(items: List<Stuff>, f: Filter, tags: List<Tag> = emptyList()): List<Stuff> {
    val matchingTags = f.tags.tagIds + tags.filter { it.groupId == f.tags.groupId }.map { it.id }
    val scopeGroup = f.tags.scopeGroup(tags)
    val scopeTags = tags.filter { it.groupId == scopeGroup }.map { it.id }.toSet()
    val query = f.query.trim()
    return items.filter {
        it.status == f.status && (f.tags.isEmpty || it.tags.any { id -> id in matchingTags }) &&
            (scopeGroup == null || it.tags.any { id -> id in scopeTags }) &&
            (it.name.contains(query, true) || it.note.contains(query, true)) &&
            (f.from == null || it.expiry >= f.from) && (f.to == null || it.expiry <= f.to)
    }.sortedWith(compareBy<Stuff> { it.expiry }.thenBy { it.id })
}
