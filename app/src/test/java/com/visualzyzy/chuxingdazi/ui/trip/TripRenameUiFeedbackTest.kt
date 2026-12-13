package com.visualzyzy.chuxingdazi.ui.trip

import com.visualzyzy.chuxingdazi.ui.common.RenameResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 行程改名结果到界面反馈的映射：冲突/失败保持对话框与输入，成功/不存在才关闭。 */
class TripRenameUiFeedbackTest {

    @Test
    fun `成功关闭对话框且不提示`() {
        val feedback = tripRenameUiFeedback(RenameResult.Success)
        assertNull(feedback.message)
        assertTrue(feedback.closeDialog)
    }

    @Test
    fun `版本冲突保持对话框并给出重试提示`() {
        val feedback = tripRenameUiFeedback(RenameResult.VersionConflict)
        assertTrue(feedback.message!!.contains("其他操作修改"))
        assertFalse(feedback.closeDialog)
    }

    @Test
    fun `名称冲突在对话框内显示最新名称`() {
        val feedback = tripRenameUiFeedback(RenameResult.NameChanged("外部名称"))
        assertTrue(feedback.conflictMessage!!.contains("外部名称"))
        assertFalse(feedback.closeDialog)
        assertNull(feedback.message)
    }

    @Test
    fun `失败保持对话框并给出失败提示`() {
        val feedback = tripRenameUiFeedback(RenameResult.Failed)
        assertEquals("改名失败，请重试", feedback.message)
        assertFalse(feedback.closeDialog)
    }

    @Test
    fun `行程不存在提示后关闭对话框`() {
        val feedback = tripRenameUiFeedback(RenameResult.NotFound)
        assertTrue(feedback.message!!.contains("不存在"))
        assertTrue(feedback.closeDialog)
    }
}
