package eu.darken.butler.common.files.mediastore

import eu.darken.butler.common.files.LocalPath
import eu.darken.butler.common.files.extensions.isDescendantOf
import eu.darken.butler.common.files.extensions.isDescendantOfOrSelf
import eu.darken.butler.common.files.operations.StagedReplace
import eu.darken.butler.common.files.write.AtomicFileWriter
import eu.darken.butler.common.storage.StorageEnvironment
import eu.darken.butler.common.storage.StorageManager2
import javax.inject.Inject

/**
 * Decides which written paths go to the media scanner: files on shared storage and removable
 * volumes, outside of app-private areas, that are not one of Butler's own in-flight artifacts.
 */
class MediaIndexPathFilter @Inject constructor(
    private val storageEnvironment: StorageEnvironment,
    private val storageManager: StorageManager2,
) {

    data class Roots(
        val volumes: List<LocalPath>,
        val primary: LocalPath?,
        val excluded: List<LocalPath>,
    )

    fun currentRoots(): Roots {
        val mounted = storageManager.storageVolumes.mapNotNull { volume ->
            volume.directory?.let { LocalPath.build(it) to volume.isPrimary }
        }
        return Roots(
            volumes = mounted.map { it.first },
            primary = mounted.firstOrNull { it.second }?.first,
            excluded = (storageEnvironment.ourPublicDirs + storageEnvironment.ourPrivateDirs).toList(),
        )
    }

    /** The cheap part of [scanPathOrNull], which needs no storage information. */
    fun isCandidate(path: LocalPath): Boolean = isCandidateName(path.name)

    /** The path to scan for [path], or null if it is not one to index. */
    fun scanPathOrNull(path: LocalPath, roots: Roots): LocalPath? {
        if (!isCandidate(path)) return null

        val normalized = normalize(path, roots)
        val root = roots.volumes.firstOrNull { normalized.isDescendantOf(it) } ?: return null
        val relative = normalized.segments.drop(root.segments.size)
        if (relative.size >= 2 && relative[0].equals("Android", ignoreCase = true)) {
            val area = relative[1]
            if (area.equals("data", ignoreCase = true) || area.equals("obb", ignoreCase = true)) return null
        }
        if (roots.excluded.any { normalized.isDescendantOfOrSelf(it) }) return null

        return normalized
    }

    private fun normalize(path: LocalPath, roots: Roots): LocalPath {
        val primary = roots.primary ?: return path
        val alias = PRIMARY_ALIASES.firstOrNull { path.isDescendantOf(it) } ?: return path
        return primary.child(*path.segments.drop(alias.segments.size).toTypedArray())
    }

    companion object {
        private val PRIMARY_ALIASES = listOf(
            LocalPath.build("/sdcard"),
            LocalPath.build("/storage/self/primary"),
        )

        private val ARTIFACT_NAMES = listOf(
            // AtomicFileWriter's temp and backup files
            Regex(
                "(" + Regex.escape(AtomicFileWriter.TEMP_INFIX) + "|" + Regex.escape(AtomicFileWriter.BACKUP_INFIX) + ")" +
                    "[0-9a-f]{8}$",
            ),
            // Explorer's extract, download and compress temp files
            Regex("""^\..+\.[0-9a-f]{8}\.part$"""),
            // GenericPathMove's case-only rename sibling
            Regex("""^\.[0-9a-f]{8}\.rename$"""),
        )

        fun isCandidateName(name: String): Boolean =
            !StagedReplace.isSiblingName(name) && ARTIFACT_NAMES.none { it.containsMatchIn(name) }
    }
}
