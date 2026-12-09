package io.leancast.app

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageTaskExecutorTest {
    @Test
    fun `latest request can run while an old request is blocked`() {
        val executor = newImageExecutor()
        val oldStarted = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val latestStarted = CountDownLatch(1)
        try {
            executor.execute {
                oldStarted.countDown()
                unblock.await(5, TimeUnit.SECONDS)
            }
            assertTrue(oldStarted.await(2, TimeUnit.SECONDS))
            executor.execute { latestStarted.countDown() }
            assertTrue(latestStarted.await(2, TimeUnit.SECONDS))
        } finally {
            unblock.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `newest queued request replaces the older queued request`() {
        val executor = newImageExecutor()
        val started = CountDownLatch(2)
        val unblock = CountDownLatch(1)
        val oldQueuedRan = CountDownLatch(1)
        val latestRan = CountDownLatch(1)
        try {
            repeat(2) {
                executor.execute {
                    started.countDown()
                    unblock.await(5, TimeUnit.SECONDS)
                }
            }
            assertTrue(started.await(2, TimeUnit.SECONDS))
            executor.execute { oldQueuedRan.countDown() }
            executor.execute { latestRan.countDown() }
            unblock.countDown()
            assertTrue(latestRan.await(2, TimeUnit.SECONDS))
            assertFalse(oldQueuedRan.await(100, TimeUnit.MILLISECONDS))
        } finally {
            unblock.countDown()
            executor.shutdownNow()
        }
    }
}
