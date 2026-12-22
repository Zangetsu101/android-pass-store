// SPDX-License-Identifier: GPL-3.0-or-later
package com.zangetsu101.pass.passstore

import com.zangetsu101.pass.gitsync.RepositoryLocation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.commons.text.similarity.LevenshteinDistance
import java.io.File
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

@Singleton
class PassStoreImpl
    @Inject
    constructor(
        private val repository: RepositoryLocation,
        @Named("IoDispatcher") private val ioDispatcher: CoroutineDispatcher,
    ) : PassStore {
        private val indexLock = Mutex()
        private val _index = MutableStateFlow<List<PassEntry>>(emptyList())
        override val index: StateFlow<List<PassEntry>> = _index.asStateFlow()

        private val _folders = MutableStateFlow<Set<String>>(emptySet())
        override val folders: StateFlow<Set<String>> = _folders.asStateFlow()

        private val levenshtein = LevenshteinDistance.getDefaultInstance()

        override suspend fun readEntry(filePath: String): PassEntry? =
            withContext(ioDispatcher) {
                val path = EntryPath(filePath.removeSuffix(".gpg"))
                if (path.error != null || path.filePath != filePath) return@withContext null
                val root = repository.directory().canonicalFile
                val file = File(root, filePath)
                if (!file.isFile || file != file.canonicalFile) return@withContext null
                parseEntry(filePath, file)
            }

        override suspend fun buildIndex(): List<PassEntry> = withContext(ioDispatcher) { indexLock.withLock { readEntries() } }

        private fun readEntries(): List<PassEntry> {
            val repoDir = repository.directory()
            val entries = mutableListOf<PassEntry>()
            val directories = mutableSetOf<String>()
            repoDir.walkTopDown().forEach { file ->
                val relativePath = file.relativeTo(repoDir).invariantSeparatorsPath
                if (file.isFile && file.name.endsWith(".gpg")) {
                    entries.add(parseEntry(relativePath, file))
                } else if (relativePath.isNotEmpty() && !relativePath.startsWith('.') && "/." !in relativePath && file.isDirectory) {
                    directories.add(relativePath)
                }
            }
            _folders.value = directories
            _index.value = entries
            return entries
        }

        override fun search(query: String): List<PassEntry> {
            val q = query.lowercase()
            return _index.value
                .map { entry -> entry to entryScore(entry, q) }
                .sortedBy { (_, score) -> score }
                .map { (entry, _) -> entry }
        }

        override fun resolve(domain: String): List<PassEntry> {
            val q = domain.lowercase()
            val entries = _index.value

            val exact = entries.filter { it.domain?.lowercase() == q }
            if (exact.isNotEmpty()) return exact

            val subdomain =
                entries.filter { entry ->
                    entry.domain?.lowercase()?.let { d -> q.endsWith(".$d") || q == d } == true
                }
            if (subdomain.isNotEmpty()) return subdomain

            return emptyList()
        }

        override fun resolveByPackage(packageName: String): List<PassEntry> {
            // Reverse package → domain: com.github.android → android.github.com
            val reversed =
                packageName
                    .split(".")
                    .reversed()
                    .joinToString(".")
                    .lowercase()
            return _index.value
                .filter { entry ->
                    val d = entry.domain?.lowercase() ?: return@filter false
                    '.' in d && reversed.containsWholeLabels(d)
                }.sortedByDescending { it.domain?.length ?: 0 }
        }

        /** True when [domain] is in this name with a dot or the end of the name at each side. */
        private fun String.containsWholeLabels(domain: String) = ".$this.".contains(".$domain.")

        private fun parseEntry(
            relativePath: String,
            file: File,
        ): PassEntry {
            val pathNoExt = relativePath.removeSuffix(".gpg")
            val pathParts = pathNoExt.split("/")
            val cardMarkerIndex = cardFolderIndex(pathParts.dropLast(1))
            val isCard = cardMarkerIndex >= 0
            val parts = if (isCard) pathParts.drop(cardMarkerIndex + 1) else pathParts
            return when {
                parts.size >= 2 -> {
                    PassEntry(
                        path = relativePath,
                        domain = parts[parts.size - 2],
                        username = parts.last(),
                        encryptedFile = file,
                        isCard = isCard,
                    )
                }

                else -> {
                    PassEntry(
                        path = relativePath,
                        domain = null,
                        username = parts.last(),
                        encryptedFile = file,
                        isCard = isCard,
                    )
                }
            }
        }

        private fun fieldScore(
            query: String,
            field: String,
        ): Int =
            when {
                field == query -> 0
                field.startsWith(query) -> 1
                field.contains(query) -> 2
                else -> 1000 + levenshtein.apply(query, field)
            }

        private fun entryScore(
            entry: PassEntry,
            query: String,
        ): Int {
            val candidates =
                listOfNotNull(
                    entry.username.lowercase(),
                    entry.domain?.lowercase(),
                    entry.path.lowercase().removeSuffix(".gpg"),
                )
            return candidates.minOfOrNull { fieldScore(query, it) } ?: Int.MAX_VALUE
        }
    }
