package top.niunaijun.blackboxa.update

import org.junit.Assert.assertEquals
import org.junit.Test

class UpdateDialogNotesTest {
    @Test fun `notes separated by semicolons or newlines become bullet lines`() {
        assertEquals(
            "•  优化应用内更新：线路竞速、断点续传\n•  修复重装失败丢包",
            UpdateDialog.formatNotes("优化应用内更新：线路竞速、断点续传；修复重装失败丢包。"),
        )
        assertEquals("•  a\n•  b", UpdateDialog.formatNotes("a\n\n b ;"))
    }

    @Test fun `a single sentence is shown as it is and blank notes get a default`() {
        assertEquals("首个版本", UpdateDialog.formatNotes("首个版本。"))
        assertEquals("修复已知问题，优化使用体验", UpdateDialog.formatNotes("  "))
    }
}
