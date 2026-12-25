package io.github.alagga.gonesmart

import org.junit.Assert.*
import org.junit.Test

class AudioTreePathTest {
    @Test fun resolvesRemovableMusicFoldersAndLiteralCharacters() {
        val roots = listOf("ABCD-1234:Musik", "ABCD-1234:Download/Musik")
        for (root in roots) {
            val suffix = root.substringAfter(':') + "/DJ + Mix/01 – A #2 (50%).mp3"
            assertEquals("ABCD-1234:$suffix", AudioTreePath.documentId(root, "/storage/abcd-1234/$suffix"))
        }
        assertNull(AudioTreePath.documentId(roots[0], "/storage/ABCD-1234/Download/Musik/file.mp3"))
    }

    @Test fun rejectsSiblingFolderWrongVolumeAndTraversal() {
        val root = "ABCD-1234:Musik"
        for (path in listOf("Musik", "Musik 2/x.mp3", "Musik/../file.mp3", "Musik//x.mp3", "Musik/./x.mp3"))
            assertNull(AudioTreePath.documentId(root, "/storage/ABCD-1234/$path"))
        assertNull(AudioTreePath.documentId(root, "/storage/1234-ABCD/Musik/x.mp3"))
        assertNull(AudioTreePath.documentId(root, "/storage/emulated/0/Musik/x.mp3"))
    }

    @Test fun handlesPrimaryStorageAliases() {
        for (base in listOf("/storage/emulated/0/", "/sdcard/"))
            assertEquals("primary:Music/file.flac", AudioTreePath.documentId("primary:Music", base + "Music/file.flac"))
    }
}
