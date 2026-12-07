package com.telemetrydeck.sdk

import org.junit.Assert
import org.junit.Test

class TransmissionExceptionTest {

    private fun retryAfter(header: String?): Long? =
        (TransmissionException.fromResponse(503, header) as TransmissionException.Retryable).retryAfter

    @Test
    fun successStatusIsNotAFailure() {
        for (statusCode in 200..299) {
            Assert.assertNull(TransmissionException.fromResponse(statusCode, "5"))
        }
    }

    @Test
    fun rejectedStatusCodesAreClassifiedAsRejected() {
        for (statusCode in listOf(400, 401, 403, 404, 413, 422, 501, 505)) {
            val failure = TransmissionException.fromResponse(statusCode, "5")
            Assert.assertTrue("status=$statusCode", failure is TransmissionException.Rejected)
        }
    }

    @Test
    fun otherStatusCodesAreRetryable() {
        for (statusCode in listOf(100, 301, 402, 408, 429, 500, 502, 503, 504)) {
            val failure = TransmissionException.fromResponse(statusCode, null)
            Assert.assertTrue("status=$statusCode", failure is TransmissionException.Retryable)
        }
    }

    @Test
    fun retryAfterSecondsAreConvertedToMilliseconds() {
        Assert.assertEquals(5_000L, retryAfter("5"))
        Assert.assertEquals(5_000L, retryAfter(" 5 "))
        Assert.assertEquals(1_500L, retryAfter("1.5"))
        Assert.assertEquals(Long.MAX_VALUE, retryAfter("99999999999999999999999"))
    }

    @Test
    fun retryAfterIgnoresMissingOrInvalidValues() {
        for (header in listOf(null, "", "abc", "0", "-5", "1e400", "NaN", "Wed, 21 Oct 2015 07:28:00 GMT")) {
            Assert.assertNull("header=$header", retryAfter(header))
        }
    }
}
