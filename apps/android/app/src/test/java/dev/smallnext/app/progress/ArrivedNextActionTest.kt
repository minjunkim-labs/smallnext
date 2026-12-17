package dev.smallnext.app.progress

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 다음 행동 도착 햅틱을 낼지 본다. 대기 화면에서 새 행동이 왔을 때만 울린다. */
class ArrivedNextActionTest {
    private val held = ActionCard(id = 1, task = "보류한 행동", doneWhen = "끝", estimatedMinutes = 5)
    private val next = ActionCard(id = 2, task = "새 행동", doneWhen = "끝", estimatedMinutes = 5)
    private val awaiting = ProgressScreen.AwaitingNextAction(null)
    private val holdWaiting = ProgressScreen.OnHold(listOf(held), HoldStatus.Waiting)

    @Test
    fun arrivalAfterAwaitingNextActionFires() {
        assertTrue(arrivedNextAction(sameGoal = true, shown = awaiting, shownDeferred = emptyList(), new = next))
    }

    @Test
    fun newActionAfterHoldWaitingFires() {
        assertTrue(arrivedNextAction(sameGoal = true, shown = holdWaiting, shownDeferred = listOf(held), new = next))
    }

    @Test
    fun resumingHeldActionDoesNotFire() {
        assertFalse(arrivedNextAction(sameGoal = true, shown = holdWaiting, shownDeferred = listOf(held), new = held))
    }

    @Test
    fun switchingGoalsDoesNotFire() {
        assertFalse(arrivedNextAction(sameGoal = false, shown = awaiting, shownDeferred = emptyList(), new = next))
        assertFalse(arrivedNextAction(sameGoal = false, shown = holdWaiting, shownDeferred = listOf(held), new = next))
    }

    @Test
    fun nonWaitingPreviousScreenDoesNotFire() {
        assertFalse(arrivedNextAction(sameGoal = true, shown = ProgressScreen.CurrentAction(held), shownDeferred = emptyList(), new = next))
        assertFalse(arrivedNextAction(sameGoal = true, shown = ProgressScreen.OnHold(listOf(held), HoldStatus.NoAction), shownDeferred = listOf(held), new = next))
        assertFalse(arrivedNextAction(sameGoal = true, shown = awaiting, shownDeferred = emptyList(), new = null))
    }
}
