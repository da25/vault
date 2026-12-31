package vault.medialibrary.concurrency

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.CancellationException
import kotlin.test.assertFailsWith

internal class ReleaseOnFailureTests {
    @Test
    fun `cleanup rethrowing the same cancellation preserves it`() {
        val cancellation = CancellationException()
        var released = false
        val thrown = assertFailsWith<CancellationException> {
            releaseOnFailure(release = {
                released = true
                throw cancellation
            }) { throw cancellation }
        }
        assertThat(released).isTrue()
        assertThat(thrown).isSameAs(cancellation)
        assertThat(thrown.suppressed).isEmpty()
    }

    @Test
    fun `success passes through without releasing twice`() {
        val result = releaseOnFailure(release = { error("unexpected release") }) { 42 }
        assertThat(result).isEqualTo(42)
    }

    @Test
    fun `releaseOnFailure preserves primary failure and attaches cleanup failure as suppressed`() {
        val primary = IllegalStateException("primary")
        val cleanup = RuntimeException("cleanup")
        val thrown =
            assertFailsWith<IllegalStateException> {
                releaseOnFailure(release = { throw cleanup }) {
                    throw primary
                }
            }
        assertThat(thrown).isSameAs(primary)
        assertThat(thrown.suppressed).containsExactly(cleanup)
    }
}
