package com.fivegmag.a5gmsmediastreamhandler.service

import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys as Keys
import com.fivegmag.a5gmscommonlibrary.models.ProtocolDescription
import com.fivegmag.a5gmscommonlibrary.models.RtpHeaderExtInfo
import com.fivegmag.a5gmscommonlibrary.models.RtpPayloadInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * "The Dynamic Policy invoker shall also populate the mediaTransportParameters property with the media transport protocol parameters [...] on the
 * application flow in question" (clause 5.3.3.2 of TS 26.510 V19.2.0). The application is the invoker of activatePolicy(): it gives the parameters, and the
 * Media Session Handler conveys them. Implementation choice (the specification is silent): the key MEDIA_TRANSPORT_PARAMETERS of the common library, a
 * ProtocolDescription. Cases c275ce8dcf46 and 2d13ece985f4 of ProjectTrackers issue 205, case 86447c0d012f of issue 109.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MediaTransportParametersPayloadUnitTest {
    private val parameters = ProtocolDescription(
        transportProto = "RTP",
        rtpHeaderExtInfo = RtpHeaderExtInfo("PDU_SET_MARKING", 5, false, true, true),
        rtpPayloadInfoList = arrayListOf(RtpPayloadInfo(arrayListOf(96), "H264"))
    )

    @Test
    fun case_c275ce8dcf46_activatePolicyCarriesTheMediaTransportParametersWhenGiven() {
        val request = DynamicPolicyPayloads.activatePolicyRequest("s1", "sop-1", null, "video", "6 Mbps", "1 Mbps", parameters)
        assertEquals(parameters, request[Keys.MEDIA_TRANSPORT_PARAMETERS])
        assertNull(DynamicPolicyPayloads.activatePolicyRequest("s1", "sop-1", null, null, null, null)[Keys.MEDIA_TRANSPORT_PARAMETERS])
    }

    // the payload is a bundle that carries the parameters (a Parcelable)
    @Test
    fun case_2d13ece985f4_theParametersFitInTheBundleOfTheMessage() {
        val bundle = DynamicPolicyPayloads.activatePolicyRequest("s1", "sop-1", null, null, null, null, parameters).toBundle()
        bundle.classLoader = ProtocolDescription::class.java.classLoader
        assertEquals(parameters, bundle.getParcelable<ProtocolDescription>(Keys.MEDIA_TRANSPORT_PARAMETERS))
        assertEquals("s1", bundle.getString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER))
    }

    @Test
    fun case_86447c0d012f_withoutParametersTheBundleHasNone() {
        val bundle = DynamicPolicyPayloads.activatePolicyRequest("s1", "sop-1", null, null, null, null).toBundle()
        assertFalse(bundle.containsKey(Keys.MEDIA_TRANSPORT_PARAMETERS))
    }
}
