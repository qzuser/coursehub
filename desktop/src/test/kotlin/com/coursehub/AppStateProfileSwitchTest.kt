package com.coursehub

import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 切换操作账号必须先递增刷新代数并清空上一账号的勾选/数据，避免旧异步刷新覆盖新账号。 */
class AppStateProfileSwitchTest {
    private fun generationOf(state: AppState): AtomicLong {
        val f = AppState::class.java.getDeclaredField("refreshGeneration")
        f.isAccessible = true
        return f.get(state) as AtomicLong
    }

    @Test
    fun selectProfileIncrementsGenerationAndResetsScopedData() {
        val state = AppState()
        val gen = generationOf(state)
        val before = gen.get()

        state.selectedProfile = "alpha"
        state.selectedCourses = setOf("zhs:1")
        state.selectedHomework = setOf("hw1")

        state.selectProfile("beta")

        assertEquals("beta", state.selectedProfile)
        assertTrue(gen.get() > before)
        assertEquals(emptySet<String>(), state.selectedCourses)
        assertEquals(emptySet<String>(), state.selectedHomework)
    }

    @Test
    fun selectingSameAccountIsNoOp() {
        val state = AppState()
        val gen = generationOf(state)
        state.selectedProfile = "alpha"
        val before = gen.get()
        state.selectProfile("alpha")
        assertEquals(before, gen.get())
        assertEquals("alpha", state.selectedProfile)
    }

    @Test
    fun switchingBackToCurrentAccountAlsoIncrementsGeneration() {
        val state = AppState()
        val gen = generationOf(state)
        state.selectedProfile = "alpha"
        val before = gen.get()
        state.selectProfile("")
        assertTrue(gen.get() > before)
        assertEquals("", state.selectedProfile)
    }
}
