package online.liukoushuiblog.hub.core.datastore

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NoticeManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `prunes oldest tracked notice keys when exceeding max limit`() = runTest {
        val dataStoreFile = File(tempFolder.root, "test_hub_notices.preferences_pb")
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { dataStoreFile }
        )
        val manager = NoticeManager.createForTest(dataStore, maxTrackedNotices = 3)

        manager.recordNoticeInteraction("notice_1", currentVersionCode = 80, isPermanentDismiss = true)
        manager.recordNoticeInteraction("notice_2", currentVersionCode = 81, isPermanentDismiss = true)
        manager.recordNoticeInteraction("notice_3", currentVersionCode = 81, isPermanentDismiss = false)
        // Re-touch notice_1 to promote it to MRU, then insert notice_4 -> notice_2 must be evicted
        manager.recordNoticeShown("notice_1", currentVersionCode = 82)
        manager.recordNoticeInteraction("notice_4", currentVersionCode = 82, isPermanentDismiss = true)

        assertEquals(listOf("notice_3", "notice_1", "notice_4"), manager.getTrackedIds())

        val prefs = dataStore.data.first()
        assertNull(prefs[booleanPreferencesKey("dismissed_notice_2")])
        assertNull(prefs[stringPreferencesKey("last_date_notice_2")])
        assertNull(prefs[intPreferencesKey("version_notice_2")])

        assertEquals(true, prefs[booleanPreferencesKey("dismissed_notice_1")])
        assertFalse(manager.shouldShowNotice("notice_4", "ONCE", currentVersionCode = 82))
        assertTrue(manager.shouldShowNotice("notice_2", "ONCE", currentVersionCode = 82))
    }
}
