package dev.smallnext.app.progress

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 삭제·철회의 진행 상태와 결과는 화면이 아니라 이 모델이 갖는다. 화면을 다시 만든다는 것은 모델을 그대로 두고 새 화면이
 * [ConsentModel.state]를 다시 읽는 것이므로, 아래 테스트는 새 화면이 읽는 값이 어떠한지를 확인한다(회전 등).
 */
class ConsentModelTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After
    fun tearDown() = scope.cancel()

    private class FakeAccount(private val failures: Int = 0) : AccountDeletion {
        val events = CopyOnWriteArrayList<String>()
        private val calls = AtomicInteger()

        override fun exists() = true

        override suspend fun delete() {
            events.add("account")
            if (calls.incrementAndGet() <= failures) throw SuggestionException(SuggestionFailure.UNAVAILABLE)
        }
    }

    private fun model(restored: ConsentState = ConsentState(), onChange: (ConsentState) -> Unit = {}) = ConsentModel(scope, restored, onChange)

    private fun await(model: ConsentModel, condition: (ConsentState) -> Boolean) = runBlocking {
        withTimeout(5_000) { model.state.first(condition) }
    }

    @Test
    fun deletionInProgressIsSeenByTheScreenThatIsCreatedAfterwards() {
        val model = model()
        val release = CompletableDeferred<Unit>()
        val deleted = AtomicInteger()
        assertTrue(model.delete(withAccount = false, account = null) { deleted.incrementAndGet(); release.await() })
        // 화면을 다시 만든다: 새 화면은 모델의 값을 처음부터 읽는다.
        assertTrue(model.state.value.deleting)
        assertNull(model.state.value.message)
        // 새 화면에서 삭제를 다시 눌러도 겹치지 않는다.
        assertFalse(model.delete(withAccount = false, account = null) { deleted.incrementAndGet() })
        assertEquals(1, deleted.get())

        release.complete(Unit)
        val done = await(model) { !it.deleting }
        assertEquals(ConsentMessage.DEVICE_DATA_DELETED, done.message)
        assertEquals(1, done.messageSerial)
        assertEquals(1, deleted.get())
    }

    @Test
    fun theResultReachesTheModelEvenIfNoScreenIsLeftToShowIt() {
        val model = model()
        val release = CompletableDeferred<Unit>()
        model.delete(withAccount = false, account = null) { release.await() }
        // 화면과 ViewModel의 범위가 닫혀도 시작한 삭제는 끝까지 실행한다.
        scope.cancel()
        release.complete(Unit)
        val done = await(model) { !it.deleting }
        assertEquals(ConsentMessage.DEVICE_DATA_DELETED, done.message)
    }

    @Test
    fun accountIsDeletedOnlyAfterTheDeviceRecords() {
        val model = model()
        val account = FakeAccount()
        model.delete(withAccount = true, account = account) { account.events.add("device") }
        val done = await(model) { !it.deleting }
        assertEquals(listOf("device", "account"), account.events.toList())
        assertEquals(ConsentMessage.ACCOUNT_DELETED, done.message)
        assertTrue(done.accountDeleted)
    }

    @Test
    fun deviceVariantNeverTouchesTheAccount() {
        val model = model()
        val account = FakeAccount()
        model.delete(withAccount = false, account = account) {}
        val done = await(model) { !it.deleting }
        assertEquals(ConsentMessage.DEVICE_DATA_DELETED, done.message)
        assertFalse(done.accountDeleted)
        assertTrue(account.events.isEmpty())
    }

    @Test
    fun failingToDeleteTheDeviceRecordsKeepsTheAccount() {
        val model = model()
        val account = FakeAccount()
        model.delete(withAccount = true, account = account) { throw IllegalStateException("저장소 오류") }
        val done = await(model) { !it.deleting }
        assertEquals(ConsentMessage.DELETION_FAILED, done.message)
        assertFalse(done.accountDeleted)
        assertTrue(account.events.isEmpty())
    }

    @Test
    fun failingToDeleteTheAccountKeepsTheButtonAndCanBeRetried() {
        val model = model()
        val account = FakeAccount(failures = 1)
        model.delete(withAccount = true, account = account) {}
        val failed = await(model) { !it.deleting }
        assertEquals(ConsentMessage.ACCOUNT_DELETION_FAILED, failed.message)
        assertFalse(failed.accountDeleted)

        assertTrue(model.delete(withAccount = true, account = account) {})
        val deleted = await(model) { !it.deleting }
        assertEquals(ConsentMessage.ACCOUNT_DELETED, deleted.message)
        assertTrue(deleted.accountDeleted)
        // 같은 문구가 아니더라도, 같은 문구가 이어져도 번호가 올라 초점을 다시 옮긴다.
        assertEquals(2, deleted.messageSerial)
    }

    @Test
    fun theSameMessageInARowStillCountsAsANewOne() {
        val model = model()
        repeat(2) {
            assertTrue(model.delete(withAccount = false, account = null) { throw IllegalStateException("저장소 오류") })
            await(model) { !it.deleting }
        }
        assertEquals(ConsentMessage.DELETION_FAILED, model.state.value.message)
        assertEquals(2, model.state.value.messageSerial)
    }

    @Test
    fun cancellationEndsTheDeletionWithoutAMessage() {
        val model = model()
        model.delete(withAccount = false, account = null) { throw CancellationException("취소") }
        val done = await(model) { !it.deleting }
        assertNull(done.message)
        assertEquals(0, done.messageSerial)
    }

    @Test
    fun resultAndAccountDeletionSurviveRestartButProgressDoesNot() {
        val saved = ConsentState(
            deleting = true,
            message = ConsentMessage.ACCOUNT_DELETION_FAILED,
            messageSerial = 3,
            accountDeleted = true,
            withdrawing = true,
            withdrawalFailed = true,
        )
        val model = model(restored = saved)
        assertEquals(ConsentState(message = ConsentMessage.ACCOUNT_DELETION_FAILED, messageSerial = 3, accountDeleted = true), model.state.value)
        // 되살린 모델에서 삭제를 다시 시작할 수 있다.
        assertTrue(model.delete(withAccount = false, account = null) {})
    }

    @Test
    fun everyChangeIsReportedForSaving() {
        val seen = CopyOnWriteArrayList<ConsentState>()
        val model = model(onChange = { seen.add(it) })
        model.delete(withAccount = false, account = null) {}
        await(model) { !it.deleting && it.message != null }
        assertTrue(seen.first().deleting)
        assertEquals(ConsentMessage.DEVICE_DATA_DELETED, seen.last().message)
        assertFalse(seen.last().deleting)
    }

    @Test
    fun closingTheGoalSheetClearsTheDeletionResult() {
        val model = model(restored = ConsentState(message = ConsentMessage.ACCOUNT_DELETED, messageSerial = 4, accountDeleted = true))
        model.clearResult()
        assertEquals(ConsentState(), model.state.value)
    }

    @Test
    fun withdrawalDoesNotOverlapAndItsFailureIsKept() {
        val model = model()
        assertTrue(model.beginWithdrawal())
        assertFalse(model.beginWithdrawal())
        assertTrue(model.state.value.withdrawing)

        model.endWithdrawal(failed = true)
        assertFalse(model.state.value.withdrawing)
        assertTrue(model.state.value.withdrawalFailed)

        // 다시 시도하면 이전 실패 표시를 지우고 시작한다.
        assertTrue(model.beginWithdrawal())
        assertFalse(model.state.value.withdrawalFailed)
        model.endWithdrawal(failed = false)
        assertEquals(ConsentState(), model.state.value)
    }

    @Test
    fun closingTheListClearsTheWithdrawalFailure() {
        val model = model()
        model.beginWithdrawal()
        model.endWithdrawal(failed = true)
        model.clearWithdrawalFailure()
        assertEquals(ConsentState(), model.state.value)
    }
}
