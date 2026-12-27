package com.redisense.rediscan.core.sync

import com.redisense.rediscan.core.storage.sanitize

private const val MAX_DEPTH = 8 // SPEC §3 — defensive only; Materializer's cycle rejection already guarantees no surviving cycle

/**
 * SPEC.md §8.6 — path is derived, so every device replaying the same ops
 * computes the same path string; nobody negotiates, nobody races. Folder/
 * Document only — Page filenames come from the existing `buildPageFileName`
 * in `:core:storage`, untouched here.
 *
 * `id.take(4)` (not a 5-char slice) matches `ScanLibraryRepository`'s
 * existing folder-naming convention exactly, so Phase 3 can swap that ad
 * hoc per-request path walk for this with zero output-format drift.
 */
object PathReconciler {

    fun computePaths(state: MaterializedState): Map<String, String> {
        val entities = state.entities.values.filter {
            (it.entityType == EntityType.folder || it.entityType == EntityType.document) && !it.deleted
        }
        val childrenByParent = entities.groupBy { it.effectiveParentId ?: it.fields["parentId"].asNullableString() }

        val paths = mutableMapOf<String, String>()

        fun visit(entity: MaterializedEntity, parentPath: String?, depth: Int) {
            if (depth > MAX_DEPTH) return
            val safeIdPrefix = entity.id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(4).ifEmpty { "0000" }
            val segment = sanitize(entity.fields["name"].asNullableString() ?: "") + " ~$safeIdPrefix"
            val path = if (parentPath == null) segment else "$parentPath/$segment"
            paths[entity.id] = path
            for (child in childrenByParent[entity.id].orEmpty()) {
                visit(child, path, depth + 1)
            }
        }

        for (root in childrenByParent[null].orEmpty()) {
            visit(root, null, 0)
        }
        // Entities whose parentId points at something outside this filtered
        // set (e.g. a deleted parent that orphan-reparenting hasn't run for
        // in this particular call, or a genuinely dangling reference) never
        // get visited from a root — leave them pathless rather than guess;
        // Materializer's own orphan reparenting is what's supposed to
        // prevent this in the normal pipeline.
        return paths
    }
}
