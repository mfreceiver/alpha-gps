package com.saschl.cameragps.service

import android.util.Log
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class FileTreeTest {
    @Test
    fun `persisted startup threshold filters buffered messages and later changes apply immediately`() = runBlocking {
        val tree = FileTree()
        FileTree.clearLogs()
        try {
            tree.d("startup-debug")
            tree.w("startup-warning")
            assertEquals(emptyList<String>(), messages())
            tree.setMinPriority(Log.WARN)
            tree.i("filtered-info")
            assertEquals(listOf("startup-warning"), messages())
            tree.setMinPriority(Log.DEBUG)
            tree.d("enabled-debug")
            assertEquals(setOf("startup-warning", "enabled-debug"), messages().toSet())
        } finally {
            FileTree.clearLogs()
        }
    }

    private suspend fun messages() = FileTree.logRepository.getRecentLogs().first().map { it.message }
}
