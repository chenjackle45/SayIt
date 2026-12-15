package tw.jackle.sayit.core.sync

import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopSnapshotTest {
    @get:Rule val temp = TemporaryFolder(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)

    @Test fun roundTripWithPlatformJson() {
        val files = SyncFiles(temp.root)
        val terms = listOf(
            SyncBundle.Term("詞彙😄", 1001, "ai", 2, null, listOf("辭彙", "詞會")),
            SyncBundle.Term("SayIt", 1, "manual", 0, 1, emptyList()),
        )
        files.stage(terms)
        files.publish()
        assertEquals(terms, DesktopVocabularySnapshot(temp.root).read())
    }
}
