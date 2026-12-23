package com.fivegmag.a5gmsmediastreamhandler.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TS 26.510 V19.2.0 clause 5.4.4: at the start of a media delivery session the Media Access Function invokes a method of the Media Session Handler
 * at M11 that determines the initial bit rate recommendation; the method of the client API is requestBitRateRecommendation() (clause 11.4.1.1).
 */
class InitialBitRateRecommendationUnitTest {
    private val requests = mutableListOf<Pair<String, String>>()
    private val recommendation = InitialBitRateRecommendation { sessionId, componentReference -> requests.add(sessionId to componentReference) }

    // case bb0726b26270
    @Test
    fun case_bb0726b26270_theStartOfAMediaDeliverySessionRequestsTheBitRateRecommendation() {
        recommendation.componentReference = "video"
        recommendation.onSessionStarted("session-1")
        assertEquals(listOf("session-1" to "video"), requests)
    }

    // the component reference is mandatory in table 11.4.1.1-1: without one that the application named, the string is empty and the Media Session Handler decides
    @Test
    fun case_bb0726b26270_withoutAComponentTheReferenceIsEmpty() {
        recommendation.onSessionStarted("session-1")
        assertEquals(listOf("session-1" to ""), requests)
    }

    // each media delivery session has its own start
    @Test
    fun case_bb0726b26270_eachSessionRequestsItsOwnRecommendation() {
        recommendation.onSessionStarted("session-1")
        recommendation.onSessionStarted("session-2")
        assertEquals(listOf("session-1", "session-2"), requests.map { it.first })
    }

    // a notification without the identifier of a media delivery session names nothing to request for
    @Test
    fun case_bb0726b26270_noSessionIdentifierRequestsNothing() {
        recommendation.onSessionStarted(null)
        recommendation.onSessionStarted("")
        assertTrue(requests.isEmpty())
    }
}
