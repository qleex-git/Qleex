package com.qleex.users

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*

@ExtendWith(MockitoExtension::class)
class AccountDeletionFinalizerTest {

    @Mock lateinit var svc: AccountDeletionService

    @Mock lateinit var executor: ScheduledJobExecutor

    private lateinit var finalizer: AccountDeletionFinalizer

    @BeforeEach
    fun setUp() {
        finalizer = AccountDeletionFinalizer(svc, executor)
    }

    @Test
    fun `run delegates to executor with proper JobConfig and invokes service`() {
        // Capture the work lambda and execute it manually
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            val work = invocation.arguments[1] as () -> Unit
            work()
            JobResult.Completed(Unit, 0L)
        }

        finalizer.run()

        // Verify executor invoked with config named 'account-deletion'
        argumentCaptor<JobConfig>().apply {
            verify(executor).execute<Unit>(capture(), any())
            assertEquals("account-deletion", firstValue.name)
        }
        // Verify the actual deletion work happened
        verify(svc).finalizeExpiredDeletions()
    }

    private fun assertEquals(expected: String, actual: String) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, actual)
    }
}
