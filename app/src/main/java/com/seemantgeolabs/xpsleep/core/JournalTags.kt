package com.seemantgeolabs.xpsleep.core

/** One count per entry, including naps and entries the owner left out of Trends. */
internal data class JournalTag(val name: String, val entries: Int, val favorite: Boolean)

internal fun Preferences.withFavorites(expected: List<String>, input: String): Preferences {
    require(favoriteTags == expected) { "Your favorite tags changed. Review them and try again." }
    return copy(favoriteTags = parseTags(input))
}

internal fun journalTags(favorites: List<String>, history: List<Night>): List<JournalTag> {
    val tags = linkedMapOf<String, JournalTag>()
    for (name in favorites) tags.putIfAbsent(name.lowercase(), JournalTag(name, 0, true))
    for (night in history) {
        for (name in night.tags.distinctBy(String::lowercase)) {
            val key = name.lowercase()
            val tag = tags.getOrPut(key) { JournalTag(name, 0, false) }
            tags[key] = tag.copy(entries = tag.entries + 1)
        }
    }
    return tags.values.toList()
}

/** A tag is a single label. Bulk edits never parse or rewrite note or dream text. */
internal fun String.validTagName() = length in 1..40 && this == trim() &&
    none { it == '#' || it == ',' || it.isISOControl() } && !last().isHighSurrogate()

internal data class TagChange(val source: String, val replacement: String?) {
    init {
        require(source.length in 1..40)
        require(replacement == null || replacement.validTagName() && replacement != source)
    }

    private val key = source.lowercase()
    private val target = replacement?.lowercase()

    /** Replace in place, merging only the two reviewed labels if both are present. */
    fun applyTo(labels: List<String>): List<String> {
        if (labels.none { it.lowercase() == key }) return labels
        var replaced = false
        return buildList {
            for (label in labels) {
                val match = label.lowercase()
                if (match != key && match != target) add(label)
                else if (!replaced && replacement != null) {
                    add(replacement)
                    replaced = true
                }
            }
        }
    }
}
