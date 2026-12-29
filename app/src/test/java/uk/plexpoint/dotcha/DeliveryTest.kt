package uk.plexpoint.dotcha

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class DeliveryTest {
    private val dot = Dot("workspace", "dot", "thread", "Luna")
    private val jpeg = byteArrayOf(-1, -40, -1, 0, 10, -1, -39)
    private val events = mutableListOf<String>()
    private var uploaded = Uploaded("room", "file", null)
    private var accepted = Receipt("room", "message", true, null)
    private var onUpload: suspend () -> Unit = {}
    private var onPost: suspend () -> Unit = {}
    private var active = true
    private val service = object : Photos {
        override suspend fun upload(dot: Dot, operation: String, jpeg: ByteArray, expires: Long?): Uploaded {
            events += "upload $operation"
            assertSame(this@DeliveryTest.dot, dot)
            assertArrayEquals(this@DeliveryTest.jpeg, jpeg)
            onUpload()
            return uploaded
        }
        override suspend fun send(dot: Dot, operation: String, photo: Uploaded, prompt: String, expires: Long?): Receipt {
            events += "send $operation"
            assertSame(this@DeliveryTest.dot, dot)
            assertEquals("What is on the sign?", prompt)
            assertEquals(uploaded, photo)
            onPost()
            return accepted
        }
        override suspend fun reply(dot: Dot, operation: String, receipt: Receipt) = error("Unrequested reply")
        override fun cancelPhoto(operation: String) { events += "cancel $operation" }
    }
    private val operation = PhotoDelivery(service, dot, "op-one")
    private suspend fun deliver(op: PhotoDelivery = operation, bytes: ByteArray = jpeg, expiry: Long? = null,
                                question: String = " What is on the sign? ", after: () -> Unit = {}) =
        op.deliver(bytes, question, expiry, { active }) { after() }

    @Test fun onePhotoOneQuestionOneDestination() = runTest {
        val receipt = deliver()
        assertEquals(accepted, receipt)
        assertTrue(receipt.verified && operation.submitted)
        assertTrue(runCatching { deliver() }.exceptionOrNull() is IllegalStateException)
        assertEquals(listOf("upload op-one", "send op-one"), events)
    }

    @Test fun invalidPhotosQuestionsOrExpiredRequestsMakeNoRequests() = runTest {
        fun request() = PhotoDelivery(service, dot)
        for (bad in listOf("", " ", "x".repeat(2001)))
            assertTrue(runCatching { deliver(request(), question = bad) }.exceptionOrNull() is Failure)
        for (bad in listOf(ByteArray(0), byteArrayOf(-1, -40), byteArrayOf(1, 2, 3), ByteArray(4500001)))
            assertTrue(runCatching { deliver(request(), bytes = bad) }.exceptionOrNull() is Failure)
        assertTrue(runCatching { deliver(expiry = System.currentTimeMillis() - 1) }.exceptionOrNull() is Failure)
        assertTrue(events.isEmpty())
    }

    @Test fun noSendAfterAccountOrAudioChangesDuringUpload() = runTest {
        onUpload = { active = false }
        assertTrue(runCatching { deliver() }.isFailure)
        assertFalse(operation.submitted)
        assertEquals(listOf("upload op-one"), events)
    }

    @Test fun cancellationFromProgressCallbackPreventsPosting() = runTest {
        val result = runCatching { deliver { operation.cancel() } }
        assertTrue(result.isFailure)
        operation.cancel()
        assertFalse(operation.submitted)
        assertEquals(listOf("upload op-one", "cancel op-one"), events)
    }

    @Test fun unsafeUploadReplyCannotReachThePostingEndpoint() = runTest {
        uploaded = uploaded.copy(file = "../other")
        assertTrue(runCatching { deliver() }.isFailure)
        assertFalse(operation.submitted)
        assertEquals(listOf("upload op-one"), events)
    }

    @Test fun mismatchedRoomOrUnknownMessageIsUncertainAndNeverRetried() = runTest {
        for (receipt in listOf(accepted.copy(room = "other"), accepted.copy(id = ""))) {
            accepted = receipt
            val op = PhotoDelivery(service, dot, "op-one")
            assertTrue(runCatching { deliver(op) }.exceptionOrNull() is Uncertain)
            assertTrue(op.submitted)
            assertTrue(runCatching { deliver(op) }.isFailure)
        }
        assertEquals(2, events.count { it == "send op-one" })
    }

    @Test fun acknowledgmentDoesNotClaimFileVerification() = runTest {
        accepted = accepted.copy(verified = false)
        val result = deliver()
        assertFalse(result.verified)
        assertEquals(2, events.size)
    }

    @Test fun communicationLostAfterPostNeverAutomaticallyResends() = runTest {
        onPost = { throw IOException("transport closed") }
        assertTrue(runCatching { deliver() }.exceptionOrNull() is Uncertain)
        assertTrue(operation.submitted)
        assertTrue(runCatching { deliver() }.isFailure)
        assertEquals(listOf("upload op-one", "send op-one"), events)
    }

    @Test fun coroutineCancellationPropagatesEvenAfterPostStarted() = runTest {
        val posted = CompletableDeferred<Unit>()
        onPost = { posted.complete(Unit); awaitCancellation() }
        val job = launch { deliver() }
        posted.await()
        operation.cancel()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertTrue(operation.submitted)
        assertEquals(listOf("upload op-one", "send op-one", "cancel op-one"), events)
    }
}
