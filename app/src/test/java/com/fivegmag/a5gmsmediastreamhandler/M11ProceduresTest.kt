package com.fivegmag.a5gmsmediastreamhandler

import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys as Keys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmsmediastreamhandler.service.BdtInfoReply
import com.fivegmag.a5gmsmediastreamhandler.service.DeliveryBoostReply
import com.fivegmag.a5gmsmediastreamhandler.service.DynamicPolicyListener
import com.fivegmag.a5gmsmediastreamhandler.service.NetworkAssistanceListener
import com.fivegmag.a5gmsmediastreamhandler.service.PolicyActivationReply
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The procedures between the Media Player and the Media Session Handler at reference point M11d, as a Media Stream Handler embedded in an application
 * carries them out: the method goes to the Media Session Handler with its input parameters and the return value arrives at the listener of the
 * application (see MediaSessionHandlerHarness for the stand-in of the Media Session Handler).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class M11ProceduresTest {
    private val harness = MediaSessionHandlerHarness().start()
    private val adapter = harness.adapter

    @After
    fun tearDown() = harness.stop()

    // TS 26.512 clause 4.9.3: "These procedures are used between a Media Player and a Media Session Handler at reference point M11." The Dynamic Policy
    // procedures of TS 26.510 clause 11.3: each method of the Media Player is sent to the Media Session Handler, whose return value reaches the application
    @Test
    fun case_25ea8a6e08c9_theDynamicPolicyMethodsGoToTheMediaSessionHandlerAndTheirReturnValuesComeBack() {
        val bdt = ArrayList<BdtInfoReply>()
        val activation = ArrayList<PolicyActivationReply>()
        val deactivation = ArrayList<Triple<String?, Boolean, String?>>()
        adapter.dynamicPolicyListener = object : DynamicPolicyListener {
            override fun onBdtInfo(reply: BdtInfoReply) { bdt.add(reply) }
            override fun onPolicyActivation(reply: PolicyActivationReply) { activation.add(reply) }
            override fun onPolicyDeactivation(mediaDeliverySessionId: String?, succeeded: Boolean, reason: String?) { deactivation.add(Triple(mediaDeliverySessionId, succeeded, reason)) }
        }

        // getBDTInfo(): sessionId and the external reference of the Service Operation Point (table 11.3.1.1-1)
        adapter.getBDTInfo("s1", "sop-bdt")
        harness.sent(SessionHandlerMessageTypes.GET_BDT_INFO).single().let {
            assertEquals("s1", it.getString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
            assertEquals("sop-bdt", it.getString(Keys.SERVICE_OPERATION_POINT_REFERENCE))
        }
        harness.send(SessionHandlerMessageTypes.GET_BDT_INFO_REPLY, Bundle().apply {
            putString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER, "s1")
            putString(Keys.SERVICE_OPERATION_POINT_REFERENCE, "sop-bdt")
            putBoolean(Keys.SUCCEEDED, true)
            putString(Keys.WINDOW_START, "2026-12-27T20:00:00Z")
            putString(Keys.WINDOW_END, "2026-12-27T22:00:00Z")
        })
        assertEquals(listOf(BdtInfoReply("s1", "sop-bdt", true, "2026-12-27T20:00:00Z", "2026-12-27T22:00:00Z", null)), bdt)

        // activatePolicy(): sessionId and the external reference (table 11.3.1.2-1); the return value of table 11.3.1.2-2
        adapter.activatePolicy("s1", "sop-qos", componentReference = "video", targetDownlinkBitRate = "6000000")
        harness.sent(SessionHandlerMessageTypes.ACTIVATE_POLICY).single().let {
            assertEquals("s1", it.getString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
            assertEquals("sop-qos", it.getString(Keys.SERVICE_OPERATION_POINT_REFERENCE))
            assertEquals("video", it.getString(Keys.COMPONENT_REFERENCE))
            assertEquals("6000000", it.getString(Keys.TARGET_DOWNLINK_BIT_RATE))
        }
        harness.send(SessionHandlerMessageTypes.ACTIVATE_POLICY_REPLY, Bundle().apply {
            putString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER, "s1")
            putString(Keys.SERVICE_OPERATION_POINT_REFERENCE, "sop-qos")
            putBoolean(Keys.SUCCEEDED, true)
            putBoolean(Keys.QOS_MONITORING_ENABLED, true)
        })
        assertEquals(1, activation.size)
        assertTrue(activation[0].succeeded)
        assertEquals("sop-qos", activation[0].serviceOperationPointReference)

        // deactivatePolicy(): the session (table 11.3.1.3-1); the return value says whether it succeeded
        adapter.deactivatePolicy("s1")
        assertEquals("s1", harness.sent(SessionHandlerMessageTypes.DEACTIVATE_POLICY).single().getString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
        harness.send(SessionHandlerMessageTypes.DEACTIVATE_POLICY_REPLY, Bundle().apply {
            putString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER, "s1")
            putBoolean(Keys.SUCCEEDED, true)
        })
        assertEquals(listOf(Triple<String?, Boolean, String?>("s1", true, null)), deactivation)
    }

    // TS 26.510 clause 11.4.1.2: "The requestDeliveryBoost() method is invoked to request a temporary boost to the bit rate of a service component of a
    // media delivery session that is known to the Media Session Handler." The request cites the session and the service component (table 11.4.1.2-1),
    // and the return value (table 11.4.1.2-2: true if the delivery boost is granted) reaches the application
    @Test
    fun case_d94e5cf08de2_14fd56492efe_d2eb5bdf970c_aDeliveryBoostIsRequestedAtM11AndTheAnswerReachesTheApplication() {
        val answers = ArrayList<DeliveryBoostReply>()
        adapter.networkAssistanceListener = object : NetworkAssistanceListener {
            override fun onDeliveryBoost(reply: DeliveryBoostReply) { answers.add(reply) }
        }
        adapter.requestDeliveryBoost("s1", "video")
        val request = harness.sent(SessionHandlerMessageTypes.REQUEST_DELIVERY_BOOST).single()
        assertEquals("s1", request.getString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
        assertEquals("video", request.getString(Keys.COMPONENT_REFERENCE))

        harness.send(SessionHandlerMessageTypes.REQUEST_DELIVERY_BOOST_REPLY, Bundle().apply {
            putString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER, "s1")
            putString(Keys.COMPONENT_REFERENCE, "video")
            putBoolean(Keys.SUCCEEDED, true)
        })
        harness.send(SessionHandlerMessageTypes.REQUEST_DELIVERY_BOOST_REPLY, Bundle().apply {
            putString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER, "s1")
            putString(Keys.COMPONENT_REFERENCE, "video")
            putBoolean(Keys.SUCCEEDED, false)
            putString(Keys.ERROR_REASON, "not granted")
        })
        assertEquals(2, answers.size)
        assertTrue(answers[0].granted)
        assertEquals("video", answers[0].componentReference)
        assertFalse(answers[1].granted)
        assertEquals("not granted", answers[1].reason)
    }
}
