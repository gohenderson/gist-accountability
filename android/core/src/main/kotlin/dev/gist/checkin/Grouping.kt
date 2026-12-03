package dev.gist.checkin

/**
 * How the start page lists check-ins: in your order ([UNGROUPED]), or under a heading per
 * category ([BY_CATEGORY]; check-ins without one come last, under "Other"). Within a group
 * they keep your order, which you change by dragging.
 */
object Grouping {
    const val UNGROUPED = "ungrouped"
    const val BY_CATEGORY = "category"
    const val OTHER = "Other"

    /** How check-ins are ordered on the start page (within each group when grouped). */
    const val SORT_CUSTOM = "custom"       // My order: as dragged
    const val SORT_NEXT = "next"           // Next alarm: soonest ring first
    const val SORT_ATTENTION = "attention" // Needs attention: lowest on-track score first
    const val SORT_NAME = "name"           // Name, A–Z
    val SORTS = listOf(SORT_CUSTOM, SORT_NEXT, SORT_ATTENTION, SORT_NAME)

    fun sortName(how: String) = when (how) {
        SORT_NEXT -> "Next alarm"
        SORT_ATTENTION -> "Needs attention"
        SORT_NAME -> "Name"
        else -> "My order"
    }

    /**
     * [checkins] (in your order) sorted [how]. [next] is a check-in's next ring (epoch ms) and
     * [score] its on-track score; check-ins without one (switched off, only place or run
     * triggers, no history) go last. Ties, and everything at the end, keep your order.
     */
    fun sort(
        checkins: List<Checkin>,
        how: String,
        next: (Checkin) -> Long?,
        score: (Checkin) -> Double?,
    ): List<Checkin> {
        // Each check-in's next ring or score, worked out once.
        val n = if (how == SORT_NEXT) checkins.indices.associateWith { next(checkins[it]) } else emptyMap()
        val s = if (how == SORT_ATTENTION) checkins.indices.associateWith { score(checkins[it]) } else emptyMap()
        val order = GoCore.pick(GoCore.NUMBERS, { "groupSort $how ${checkins.size}" }, { sortKotlin(checkins, how, n, s) }) {
            it.groupSort(checkins, how, n, s)
        }
        return order.map { checkins[it] }
    }

    /** Positions in [checkins], sorted. */
    private fun sortKotlin(checkins: List<Checkin>, how: String, next: Map<Int, Long?>, score: Map<Int, Double?>): List<Int> =
        when (how) {
            SORT_NEXT -> checkins.indices.sortedWith(compareBy(nullsLast()) { next[it] })
            SORT_ATTENTION -> checkins.indices.sortedWith(compareBy(nullsLast()) { score[it] })
            SORT_NAME -> checkins.indices.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { checkins[it].name.trim() })
            else -> checkins.indices.toList()
        }

    /**
     * Expand all / Collapse all (groups only): all folded when every group in [groups] is.
     * Then the button expands them all; otherwise it folds them all.
     */
    fun allFolded(groups: Set<String>, foldedGroups: Set<String>): Boolean =
        GoCore.pick(GoCore.NUMBERS, { "allFolded ${groups.size} ${foldedGroups.size}" }, { foldedGroups.containsAll(groups) }) {
            it.groupAllFolded(groups, foldedGroups)
        }

    /** The key for remembering a group's position and collapsed state ("Health" = "health "). */
    fun key(category: String): String =
        GoCore.pick(GoCore.NUMBERS, { "groupKey" }, { keyKotlin(category) }) { it.groupKey(category) }

    private fun keyKotlin(category: String): String = category.trim().lowercase()

    /**
     * (category, its check-ins in your order). Groups follow [order] (keys, see [key]); groups
     * not in it come after, A–Z, with uncategorized ("Other") last.
     */
    fun byCategory(checkins: List<Checkin>, order: List<String> = emptyList()): List<Pair<String, List<Checkin>>> =
        GoCore.pick(GoCore.NUMBERS, { "groupByCategory ${checkins.size} ${order.size}" }, { byCategoryKotlin(checkins, order) }) {
            it.groupByCategory(checkins, order)
        }.map { (name, positions) -> name to positions.map { checkins[it] } }

    /** (heading, positions in [checkins]). */
    private fun byCategoryKotlin(checkins: List<Checkin>, order: List<String>): List<Pair<String, List<Int>>> {
        // "Health" and "health " are the same category, shown as first written.
        val named = checkins.indices.filter { checkins[it].category.isNotBlank() }
            .groupBy { checkins[it].category.trim().lowercase() }
            .map { (_, v) -> checkins[v.first()].category.trim() to v }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.first })
        val rest = checkins.indices.filter { checkins[it].category.isBlank() }
        val all = if (rest.isEmpty()) named else named + (OTHER to rest)
        if (order.isEmpty()) return all
        val pos = order.withIndex().associate { (i, k) -> k to i }
        // Stable sort: groups you've placed first, in your order; the rest keep A–Z / Other last.
        return all.sortedBy { pos[keyKotlin(it.first)] ?: Int.MAX_VALUE }
    }

    /** The group order after dragging the group at [from] to [to] (in [shown], the order on screen). */
    fun moveGroup(shown: List<String>, from: Int, to: Int): List<String> =
        GoCore.pick(GoCore.NUMBERS, { "groupMove ${shown.size} $from $to" }, { moveGroupKotlin(shown, from, to) }) { it.groupMove(shown, from, to) }

    private fun moveGroupKotlin(shown: List<String>, from: Int, to: Int): List<String> {
        val keys = shown.map { keyKotlin(it) }.toMutableList()
        if (from !in keys.indices || to !in keys.indices) return keys
        keys.add(to, keys.removeAt(from))
        return keys
    }

    /** The categories in use, A–Z. */
    fun categories(checkins: List<Checkin>): List<String> =
        GoCore.pick(GoCore.NUMBERS, { "groupCategories ${checkins.size}" }, { categoriesKotlin(checkins) }) { it.groupCategories(checkins) }

    private fun categoriesKotlin(checkins: List<Checkin>): List<String> =
        checkins.map { it.category.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)

    /**
     * The whole list's order after moving item [from] to [to] within [group] (ids, in their
     * current order). Everything outside the group stays where it was.
     */
    fun reorderWithin(all: List<String>, group: List<String>, from: Int, to: Int): List<String> =
        GoCore.pick(GoCore.NUMBERS, { "groupReorderWithin ${all.size} ${group.size} $from $to" }, { reorderWithinKotlin(all, group, from, to) }) {
            it.groupReorderWithin(all, group, from, to)
        }

    private fun reorderWithinKotlin(all: List<String>, group: List<String>, from: Int, to: Int): List<String> {
        if (from !in group.indices || to !in group.indices || from == to) return all
        val moved = group.toMutableList().apply { add(to, removeAt(from)) }
        val members = group.toSet()
        var k = 0
        return all.map { if (it in members) moved[k++] else it }
    }
}
