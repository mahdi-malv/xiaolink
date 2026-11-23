package wtf.mahdi.glassesconnect.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslatorPromptTest {
    @Test fun insertsTargetLanguage() {
        val p = TranslatorPrompt.build("Danish")
        assertTrue(p.contains("into Danish"))
        // Echo filter: own translations come back through the glasses mic.
        assertTrue(p.contains("already in Danish, say nothing"))
        assertFalse(p.contains(TranslatorPrompt.FALLBACK_TARGET))
    }

    @Test fun trimsTarget() = assertTrue(TranslatorPrompt.build("  Persian \n").contains("into Persian and"))

    @Test fun blankTargetFallsBack() {
        assertTrue(TranslatorPrompt.build("").contains("into ${TranslatorPrompt.FALLBACK_TARGET}"))
        assertTrue(TranslatorPrompt.build("   ").contains("into ${TranslatorPrompt.FALLBACK_TARGET}"))
    }
}
