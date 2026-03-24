package com.qleex.packages

import com.qleex.common.scheduling.JobConfig
import com.qleex.common.scheduling.JobResult
import com.qleex.common.scheduling.ScheduledJobExecutor
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.*
import org.mockito.quality.Strictness

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PackageExpirySchedulerTest {

    @Mock lateinit var packageService: PackageService
    @Mock lateinit var executor: ScheduledJobExecutor

    private lateinit var scheduler: PackageExpiryScheduler

    @BeforeEach
    fun setUp() {
        whenever(executor.execute<Unit>(any(), any())).thenAnswer { invocation ->
            @Suppress("UNCHECKED_CAST")
            val work = invocation.arguments[1] as () -> Unit
            work.invoke()
            JobResult.Completed(Unit, 0)
        }
        scheduler = PackageExpiryScheduler(packageService, executor)
    }

    @Test
    fun `expirePackages delegates to service`() {
        whenever(packageService.expirePackages()).thenReturn(5)

        scheduler.expirePackages()

        verify(packageService).expirePackages()
    }

    @Test
    fun `expirePackages does nothing when service returns zero`() {
        whenever(packageService.expirePackages()).thenReturn(0)

        scheduler.expirePackages()

        verify(packageService).expirePackages()
    }

    @Test
    fun `expirePackages skips when lock not acquired`() {
        whenever(executor.execute<Unit>(any(), any())).thenReturn(JobResult.Skipped("lock_held"))

        scheduler.expirePackages()

        verify(packageService, never()).expirePackages()
    }
}
