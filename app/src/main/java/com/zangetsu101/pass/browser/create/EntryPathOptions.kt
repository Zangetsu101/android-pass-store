// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.browser.create

import com.zangetsu101.pass.passstore.EntryPath
import com.zangetsu101.pass.passstore.PassEntry

internal class EntryPathOptions(
    private val paths: List<String>,
    private val folders: Set<String>,
) {
    private val folderCounts =
        paths
            .flatMap { path ->
                generateSequence(path.substringBeforeLast('/', "")) { it.substringBeforeLast('/', "") }
                    .takeWhile { it.isNotEmpty() }
                    .toList()
            }.groupingBy { it }
            .eachCount()

    private val pathSet = paths.toSet()

    operator fun contains(path: EntryPath) = path.value in pathSet

    fun hint(path: EntryPath): String {
        val count = folderCounts[path.folder]
        return when {
            path.value.isEmpty() -> "name it like your store · ${paths.size} entries"
            path.folder.isEmpty() -> "new entry · ${paths.size} in store"
            path.folder in folders -> "new in ${path.folder}/ · ${count ?: 0} entries there"
            else -> "new · creates folder ${path.folder}/"
        }
    }

    fun suggestions(path: EntryPath): List<PathSuggestion> {
        if (path.value.isEmpty()) return emptyList()
        val folderMatches =
            folders.sorted().filter { it.startsWith(path.value, ignoreCase = true) }.map {
                PathSuggestion(it, folder = true, match = (path.value.length - path.name.length) until path.value.length)
            }
        val entries =
            if (path.name.length < 2) {
                emptyList()
            } else {
                paths.sorted().mapNotNull { candidate ->
                    val name = candidate.substringAfterLast('/')
                    val nameMatch = name.indexOf(path.name, ignoreCase = true)
                    if (nameMatch < 0) return@mapNotNull null
                    val start = candidate.length - name.length + nameMatch
                    PathSuggestion(candidate, folder = false, match = start until (start + path.name.length))
                }
            }
        return folderMatches + entries
    }
}

internal data class PathSuggestion(
    val path: String,
    val folder: Boolean,
    val match: IntRange,
)

/** The path options of [entries], as paths without `.gpg`. */
internal fun entryPathOptions(
    entries: Iterable<PassEntry>,
    folders: Set<String>,
) = EntryPathOptions(entries.map { it.path.removeSuffix(".gpg") }, folders)
