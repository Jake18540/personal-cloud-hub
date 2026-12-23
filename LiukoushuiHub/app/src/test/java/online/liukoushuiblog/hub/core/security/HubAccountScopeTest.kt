package online.liukoushuiblog.hub.core.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HubAccountScopeTest {
    @Test
    fun sanitize_stripsUnsafeChars() {
        assertEquals("friend1", HubAccountScope.sanitize(" friend1 "))
        assertEquals("a_b-c", HubAccountScope.sanitize("a_b-c"))
        assertEquals("LiuKoushui", HubAccountScope.sanitize("  "))
        assertEquals("x", HubAccountScope.sanitize("../x"))
    }

    @Test
    fun databaseNameFor_isolatesCaseVariantsAndSanitizeCollisions() {
        assertEquals("liukoushui_hub.db", HubAccountScope.databaseNameFor("LiuKoushui"))
        val lowerMain = HubAccountScope.databaseNameFor("liukoushui")
        assertNotEquals("liukoushui_hub.db", lowerMain)
        assertTrue(lowerMain.startsWith("liukoushui_hub_liukoushui_"))

        val dotName = HubAccountScope.databaseNameFor("a.b")
        val plainName = HubAccountScope.databaseNameFor("ab")
        assertNotEquals(dotName, plainName)
        assertTrue(dotName.startsWith("liukoushui_hub_ab_"))
        assertTrue(plainName.startsWith("liukoushui_hub_ab_"))
    }
}
