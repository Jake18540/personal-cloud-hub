package online.liukoushuiblog.hub.core.util

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class CoroutinesUtilsTest {

    @Test
    fun testRunCatchingCancellableReturnsSuccess() {
        val result = runCatchingCancellable { "Hello Hub" }
        assertTrue(result.isSuccess)
        assertEquals("Hello Hub", result.getOrNull())
    }

    @Test
    fun testRunCatchingCancellableCatchesStandardExceptions() {
        val ioException = IOException("Network timeout")
        val result = runCatchingCancellable { throw ioException }
        assertTrue(result.isFailure)
        assertEquals(ioException, result.exceptionOrNull())
    }

    @Test
    fun testRunCatchingCancellableRethrowsCancellationException() {
        val cancellation = CancellationException("Coroutine scope cancelled")
        try {
            runCatchingCancellable {
                throw cancellation
            }
            fail("Expected CancellationException to be rethrown, but was swallowed!")
        } catch (e: CancellationException) {
            assertEquals("Coroutine scope cancelled", e.message)
        }
    }
}
