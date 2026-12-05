package org.oregonlandexplorer

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class SignedOwnershipRulesTest {
    @Test fun installsSignedRulesAndRejectsAlteredOrRepeatedRevisions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val update = File(context.filesDir, "acceptance.olerules").readBytes()
        val initial = OwnershipRules.revision
        val tampered = update.toString(Charsets.UTF_8).replace("\"revision\":17", "\"revision\":18")
        assertNotEquals(update.toString(Charsets.UTF_8), tampered)
        assertThrows(IllegalArgumentException::class.java) {
            OwnershipRules.install(context, tampered.byteInputStream())
        }
        assertEquals(initial, OwnershipRules.revision)
        OwnershipRules.install(context, update.inputStream())
        assertEquals(17L, OwnershipRules.revision)
        assertEquals("us:forest-siuslaw", OwnershipRules.resolver.recognize("Siuslaw National Forest").id)
        assertThrows(IllegalArgumentException::class.java) {
            OwnershipRules.install(context, update.inputStream())
        }
    }
}
