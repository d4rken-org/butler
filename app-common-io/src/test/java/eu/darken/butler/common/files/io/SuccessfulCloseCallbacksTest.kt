package eu.darken.butler.common.files.io

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import okio.FileHandle
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import okio.buffer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import testhelpers.BaseTest
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream

class SuccessfulCloseCallbacksTest : BaseTest() {

    private class RecordingStream(
        private val closeFailure: (() -> IOException)? = null,
        private val writeFailure: (() -> IOException)? = null,
    ) : OutputStream() {
        val data = ByteArrayOutputStream()
        var closeCalls = 0
        var flushCalls = 0

        override fun write(b: Int) {
            writeFailure?.let { throw it() }
            data.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            writeFailure?.let { throw it() }
            data.write(b, off, len)
        }

        override fun flush() {
            flushCalls++
        }

        override fun close() {
            closeCalls++
            closeFailure?.let { throw it() }
        }
    }

    private class FailingCloseHandle(private val failure: IOException) : FileHandle(readWrite = true) {
        override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int): Int = -1
        override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) = Unit
        override fun protectedFlush() = Unit
        override fun protectedResize(size: Long) = Unit
        override fun protectedSize(): Long = 0L
        override fun protectedClose() = throw failure
    }

    private class FailingHandle(
        private val writeFailure: IOException? = null,
        private val resizeFailure: IOException? = null,
        private val flushFailure: IOException? = null,
    ) : FileHandle(readWrite = true) {
        override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int): Int = -1
        override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) {
            writeFailure?.let { throw it }
        }
        override fun protectedFlush() {
            flushFailure?.let { throw it }
        }
        override fun protectedResize(size: Long) {
            resizeFailure?.let { throw it }
        }
        override fun protectedSize(): Long = 0L
        override fun protectedClose() = Unit
    }

    @Test
    fun `stream notifies once after a successful close`() {
        val wrapped = RecordingStream()
        var notified = 0
        val stream = wrapped.afterSuccessfulClose { notified++ }

        stream.write(1)
        stream.write(byteArrayOf(2, 3, 4), 1, 2)
        stream.flush()
        notified shouldBe 0

        stream.close()
        notified shouldBe 1

        stream.close()
        notified shouldBe 1
        wrapped.closeCalls shouldBe 2
        wrapped.flushCalls shouldBe 1
        wrapped.data.toByteArray().toList() shouldBe listOf<Byte>(1, 3, 4)
    }

    @Test
    fun `stream does not notify when close fails and keeps the exception as is`() {
        val suppressed = IOException("suppressed")
        val failure = IOException("close failed").apply { addSuppressed(suppressed) }
        val wrapped = RecordingStream(closeFailure = { failure })
        var notified = 0
        val stream = wrapped.afterSuccessfulClose { notified++ }

        val thrown = shouldThrow<IOException> { stream.close() }
        thrown shouldBe failure
        thrown.suppressed.toList() shouldBe listOf(suppressed)
        notified shouldBe 0
    }

    @Test
    fun `stream does not notify on a later close after a failed one`() {
        var failClose = true
        val wrapped = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun close() {
                if (failClose) throw IOException("close failed")
            }
        }
        var notified = 0
        val stream = wrapped.afterSuccessfulClose { notified++ }

        shouldThrow<IOException> { stream.close() }
        failClose = false
        stream.close()

        notified shouldBe 0
    }

    @Test
    fun `stream does not notify when a write failed, even if close then succeeds`() {
        val failure = IOException("disk full")
        val wrapped = RecordingStream(writeFailure = { failure })
        var notified = 0
        val stream = wrapped.afterSuccessfulClose { notified++ }

        shouldThrow<IOException> { stream.write(1) } shouldBe failure
        shouldThrow<IOException> { stream.write(byteArrayOf(1, 2), 0, 2) } shouldBe failure
        stream.close()

        wrapped.closeCalls shouldBe 1
        notified shouldBe 0
    }

    @Test
    fun `stream does not notify when a flush failed`() {
        val wrapped = object : OutputStream() {
            override fun write(b: Int) = Unit
            override fun flush() = throw IOException("flush failed")
        }
        var notified = 0
        val stream = wrapped.afterSuccessfulClose { notified++ }

        stream.write(1)
        shouldThrow<IOException> { stream.flush() }
        stream.close()

        notified shouldBe 0
    }

    @Test
    fun `stream copied with use does not notify after a failed write`() {
        var notified = 0
        val stream = RecordingStream(writeFailure = { IOException("disk full") }).afterSuccessfulClose { notified++ }

        shouldThrow<IOException> { stream.use { it.write(ByteArray(8)) } }

        notified shouldBe 0
    }

    @Test
    fun `handle notifies once after a successful close and passes data through`(@TempDir dir: File) {
        val file = File(dir, "photo.jpg")
        val delegate = FileSystem.SYSTEM.openReadWrite(file.toOkioPath())
        var notified = 0
        val handle = delegate.afterSuccessfulClose { notified++ }

        handle.sink().buffer().use { it.writeUtf8("pixels") }
        notified shouldBe 0
        handle.size() shouldBe 6L

        handle.close()
        notified shouldBe 1
        handle.close()
        notified shouldBe 1
        file.readText() shouldBe "pixels"
    }

    @Test
    fun `handle notifies only once its last open stream closes`(@TempDir dir: File) {
        val file = File(dir, "photo.jpg")
        var notified = 0
        val handle = FileSystem.SYSTEM.openReadWrite(file.toOkioPath()).afterSuccessfulClose { notified++ }

        val sink = handle.sink().buffer()
        handle.close()
        notified shouldBe 0

        sink.writeUtf8("late")
        sink.close()
        notified shouldBe 1
    }

    @Test
    fun `handle does not notify when its close fails`() {
        val failure = IOException("close failed")
        var notified = 0
        val handle = FailingCloseHandle(failure).afterSuccessfulClose { notified++ }

        shouldThrow<IOException> { handle.close() } shouldBe failure
        notified shouldBe 0
    }

    @Test
    fun `handle does not notify when a write failed, even if close then succeeds`() {
        var notified = 0
        val handle = FailingHandle(writeFailure = IOException("disk full")).afterSuccessfulClose { notified++ }

        shouldThrow<IOException> { handle.sink().buffer().use { it.writeUtf8("pixels") } }
        handle.close()

        notified shouldBe 0
    }

    @Test
    fun `handle does not notify when a resize or flush failed`() {
        var resizeNotified = 0
        val resized = FailingHandle(resizeFailure = IOException("quota")).afterSuccessfulClose { resizeNotified++ }
        shouldThrow<IOException> { resized.resize(0) }
        resized.close()
        resizeNotified shouldBe 0

        var flushNotified = 0
        val flushed = FailingHandle(flushFailure = IOException("flush failed")).afterSuccessfulClose { flushNotified++ }
        shouldThrow<IOException> { flushed.flush() }
        flushed.close()
        flushNotified shouldBe 0
    }

    @Test
    fun `handle keeps the read-only flag of the wrapped handle`(@TempDir dir: File) {
        val file = File(dir, "photo.jpg").apply { writeText("x") }
        FileSystem.SYSTEM.openReadOnly(file.toOkioPath()).afterSuccessfulClose { }.use {
            it.readWrite shouldBe false
        }
    }
}
