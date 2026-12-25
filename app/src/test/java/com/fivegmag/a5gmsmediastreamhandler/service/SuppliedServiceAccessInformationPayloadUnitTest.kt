package com.fivegmag.a5gmsmediastreamhandler.service

import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys
import com.fivegmag.a5gmscommonlibrary.models.ServiceAccessInformation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A 5GMSu-Aware Application that "has already acquired all necessary Service Access Information via private means at reference point M8" may supply it
 * "directly to the Media Session Handler at reference point M6u as additional parameters" (clause 5.1 of TS 26.512 V19.3.0). Implementation choice (the
 * specification is silent): the additional parameter is the key SERVICE_ACCESS_INFORMATION of the common library. Cases e8c4e2ff9a2a of ProjectTrackers
 * issue 443 and cf9a911a6a4d of issue 186.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class SuppliedServiceAccessInformationPayloadUnitTest {
    private val information = ServiceAccessInformation("ps1", "MS_UPLINK", null, null, null)

    @Test
    fun case_e8c4e2ff9a2a_theCreateMessageCarriesTheInformationThatTheApplicationSupplies() {
        val bundle = OutgoingMessageHandler.createMediaDeliverySessionBundle("ps1", null, null, null, null, information)
        bundle.classLoader = ServiceAccessInformation::class.java.classLoader
        assertEquals("ps1", bundle.getString(SessionHandlerBundleKeys.SERVICE_ID))
        assertEquals(information, bundle.getParcelable<ServiceAccessInformation>(SessionHandlerBundleKeys.SERVICE_ACCESS_INFORMATION))
    }

    @Test
    fun case_cf9a911a6a4d_withoutInformationTheMessageIsAsBefore() {
        val bundle = OutgoingMessageHandler.createMediaDeliverySessionBundle("ps1", "c1", "http://as.example/m.mpd", listOf("as.example"), "token", null)
        assertFalse(bundle.containsKey(SessionHandlerBundleKeys.SERVICE_ACCESS_INFORMATION))
        assertEquals("c1", bundle.getString(SessionHandlerBundleKeys.CONTENT_ID))
        assertEquals("http://as.example/m.mpd", bundle.getString(SessionHandlerBundleKeys.ENTRY_POINT))
        assertEquals(listOf("as.example"), bundle.getStringArrayList(SessionHandlerBundleKeys.DOMAIN_NAMES))
        assertEquals("token", bundle.getString(SessionHandlerBundleKeys.ACCESS_TOKEN))
        assertTrue(bundle.containsKey(SessionHandlerBundleKeys.SERVICE_ID))
    }
}
