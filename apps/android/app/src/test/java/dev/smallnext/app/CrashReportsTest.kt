package dev.smallnext.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** iOS `CrashReportingTests`의 보낼지 고르기와 같은 기대 결과다. SDK 대신 가짜를 쓴다. */
class CrashReportsTest {
    private class Store(var value: Boolean? = null, var failing: Boolean = false) : CrashReportStore {
        override fun read() = value
        override fun write(allowed: Boolean): Boolean {
            if (failing) return false
            value = allowed
            return true
        }
    }

    private class Reporter(private val hasReports: Boolean = false) : CrashReporter {
        val calls = mutableListOf<String>()
        override fun check(found: () -> Unit) {
            calls += "check"
            if (hasReports) found()
        }
        override fun send() { calls += "send" }
        override fun delete() { calls += "delete" }
    }

    private var opened = 0

    /** 앱을 새로 켠 것과 같다. 선택은 [store]에만 남는다. */
    private fun launch(store: Store, reporter: Reporter): CrashReports {
        opened = 0
        return CrashReports(store) {
            opened += 1
            reporter
        }
    }

    @Test
    fun nothingIsAskedOrSentWithoutACrash() {
        val reporter = Reporter()
        val reports = launch(Store(), reporter)
        assertFalse(reports.asking)
        assertFalse(reports.allowed)
        assertEquals(listOf("check"), reporter.calls)
    }

    @Test
    fun agreeingSendsThisReportAndLaterOnesWithoutAsking() {
        val store = Store()
        val reporter = Reporter(hasReports = true)
        val reports = launch(store, reporter)
        assertTrue(reports.asking)
        // 고르기 전에는 보내지 않는다.
        assertEquals(listOf("check"), reporter.calls)
        reports.answer(true)
        reports.answer(true)
        assertFalse(reports.asking)
        assertTrue(reports.allowed)
        assertEquals(listOf("check", "send"), reporter.calls)

        val next = Reporter(hasReports = true)
        assertFalse(launch(store, next).asking)
        assertEquals(listOf("send"), next.calls)
    }

    @Test
    fun decliningDeletesTheReportAndNeverStartsTheSDKAgain() {
        val store = Store()
        val reporter = Reporter(hasReports = true)
        launch(store, reporter).answer(false)
        assertEquals(listOf("check", "delete"), reporter.calls)

        val next = Reporter(hasReports = true)
        val reports = launch(store, next)
        assertFalse(reports.asking)
        assertFalse(reports.allowed)
        assertEquals(0, opened)

        // 설정에서 켜면 그전에 남은 기록은 지우고 이후의 기록부터 보낸다.
        assertTrue(reports.set(true))
        assertTrue(reports.allowed)
        assertEquals(listOf("delete"), next.calls)
    }

    @Test
    fun turningOffInSettingsStopsLaterReports() {
        val store = Store(value = true)
        val reporter = Reporter()
        val reports = launch(store, reporter)
        assertTrue(reports.set(false))
        assertFalse(reports.allowed)
        assertEquals(listOf("send", "delete"), reporter.calls)
        launch(store, Reporter(hasReports = true))
        assertEquals(0, opened)
    }

    @Test
    fun closingWithoutChoosingKeepsTheReportAndAsksNextLaunch() {
        val store = Store()
        val reporter = Reporter(hasReports = true)
        val reports = launch(store, reporter)
        reports.postpone()
        assertFalse(reports.asking)
        assertEquals(listOf("check"), reporter.calls)
        assertTrue(launch(store, Reporter(hasReports = true)).asking)
    }

    @Test
    fun aChoiceThatCannotBeStoredDoesNotLookSaved() {
        val store = Store(failing = true)
        val reporter = Reporter(hasReports = true)
        val reports = launch(store, reporter)
        reports.answer(true)
        // 이번 기록에는 동의했으므로 보내지만 켜진 것으로 보이지 않는다.
        assertEquals(listOf("check", "send"), reporter.calls)
        assertFalse(reports.allowed)
        assertFalse(reports.set(true))
        assertFalse(reports.allowed)
        assertEquals(listOf("check", "send"), reporter.calls)
    }
}
