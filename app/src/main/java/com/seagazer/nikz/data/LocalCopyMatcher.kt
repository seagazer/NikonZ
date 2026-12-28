package com.seagazer.nikz.data

/**
 * O(1)-ish lookup of a published local file matching a camera object's display name (including the
 * "name (n).ext" duplicates created by [LocalGalleryRepository.uniqueDisplayName]) and exact byte size.
 * Built once per local listing so per-cell "already downloaded" checks stay cheap during composition
 * instead of scanning the whole gallery for every visible cell.
 */
class LocalCopyMatcher<T>(
    entries: List<T>,
    private val sizeAndName: (T) -> Pair<Long, String>,
) {
    private val exact: Map<Pair<Long, String>, T>
    private val bySize: Map<Long, List<T>>

    init {
        val exactMap = HashMap<Pair<Long, String>, T>(entries.size * 2)
        val sizeMap = HashMap<Long, MutableList<T>>()
        for (entry in entries) {
            val (size, name) = sizeAndName(entry)
            exactMap[size to name] = entry
            sizeMap.getOrPut(size) { ArrayList(1) }.add(entry)
        }
        exact = exactMap
        bySize = sizeMap
    }

    /** Returns the local copy of a camera file ([mediaSize], [mediaFileName]) or null when none exists. */
    fun find(mediaSize: Long, mediaFileName: String): T? {
        exact[mediaSize to mediaFileName]?.let { return it }
        val candidates = bySize[mediaSize] ?: return null
        val base = fileNameBase(mediaFileName)
        val ext = fileNameExt(mediaFileName)
        for (candidate in candidates) {
            val name = sizeAndName(candidate).second
            if (name == mediaFileName || matchesDuplicateName(name, base, ext)) return candidate
        }
        return null
    }

    companion object {
        fun fileNameBase(name: String): String {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) name.substring(0, dot) else name
        }

        fun fileNameExt(name: String): String {
            val dot = name.lastIndexOf('.')
            return if (dot > 0) name.substring(dot) else ""
        }

        /** True for rename-style duplicates such as "DSC_0001 (2).JPG" of "DSC_0001.JPG". */
        fun matchesDuplicateName(localName: String, base: String, ext: String): Boolean =
            localName.startsWith("$base (") && localName.endsWith(")" + ext)
    }
}
