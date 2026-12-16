package eu.darken.butler.common.files.io

import okio.FileHandle
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs [onClosed] once, after the first [OutputStream.close] returned normally and no write or flush
 * before it failed: a caller's `use {}` closes normally after a failed write, which leaves a partial
 * file. Failures propagate unchanged, and a failing close never runs it, unlike [SinkWithCallbacks],
 * which runs in a finally.
 */
private class SuccessfulCloseOutputStream(
    private val wrapped: OutputStream,
    private val onClosed: () -> Unit,
) : OutputStream() {

    private val closeAttempted = AtomicBoolean(false)

    @Volatile private var failed = false

    private inline fun <T> tracked(block: () -> T): T = try {
        block()
    } catch (e: Throwable) {
        failed = true
        throw e
    }

    override fun write(b: Int) = tracked { wrapped.write(b) }

    override fun write(b: ByteArray) = tracked { wrapped.write(b) }

    override fun write(b: ByteArray, off: Int, len: Int) = tracked { wrapped.write(b, off, len) }

    override fun flush() = tracked { wrapped.flush() }

    override fun close() {
        if (!closeAttempted.compareAndSet(false, true)) {
            wrapped.close()
            return
        }
        wrapped.close()
        if (!failed) onClosed()
    }
}

/** [FileHandle] counterpart of [SuccessfulCloseOutputStream]; okio calls [protectedClose] once. */
private class SuccessfulCloseFileHandle(
    private val wrapped: FileHandle,
    private val onClosed: () -> Unit,
) : FileHandle(wrapped.readWrite) {

    @Volatile private var failed = false

    private inline fun <T> tracked(block: () -> T): T = try {
        block()
    } catch (e: Throwable) {
        failed = true
        throw e
    }

    override fun protectedFlush() = tracked { wrapped.flush() }

    override fun protectedResize(size: Long) = tracked { wrapped.resize(size) }

    override fun protectedSize(): Long = wrapped.size()

    override fun protectedRead(
        fileOffset: Long,
        array: ByteArray,
        arrayOffset: Int,
        byteCount: Int,
    ): Int = wrapped.read(fileOffset, array, arrayOffset, byteCount)

    override fun protectedWrite(
        fileOffset: Long,
        array: ByteArray,
        arrayOffset: Int,
        byteCount: Int,
    ) = tracked { wrapped.write(fileOffset, array, arrayOffset, byteCount) }

    override fun protectedClose() {
        wrapped.close()
        if (!failed) onClosed()
    }
}

fun OutputStream.afterSuccessfulClose(onClosed: () -> Unit): OutputStream = SuccessfulCloseOutputStream(this, onClosed)

fun FileHandle.afterSuccessfulClose(onClosed: () -> Unit): FileHandle = SuccessfulCloseFileHandle(this, onClosed)
