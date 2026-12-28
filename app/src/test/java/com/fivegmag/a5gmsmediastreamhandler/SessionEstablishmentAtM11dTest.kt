package com.fivegmag.a5gmsmediastreamhandler

import android.os.Bundle
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys as Keys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.models.EntryPoint
import com.fivegmag.a5gmscommonlibrary.models.ServiceAccessInformation
import com.fivegmag.a5gmscommonlibrary.models.ServiceListEntry
import com.fivegmag.a5gmsmediastreamhandler.service.GeneralSessionListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * How a streaming session is started between the Media Player and the Media Session Handler at reference point M11d, as a Media Stream Handler embedded in
 * an application carries it out (see MediaSessionHandlerHarness for the stand-in of the Media Session Handler): the request goes to the Media Session Handler
 * with what identifies the service, and the Media Session Handler's acknowledgment reaches the listener of the application.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class SessionEstablishmentAtM11dTest {
    private val harness = MediaSessionHandlerHarness().start()
    private val adapter = harness.adapter

    @After
    fun tearDown() = harness.stop()

    private class Listener : GeneralSessionListener {
        val created = ArrayList<Pair<String?, String?>>()
        override fun onMediaDeliverySessionCreated(mediaDeliverySessionIdentifier: String?, sessionHandlingState: String?) {
            created.add(mediaDeliverySessionIdentifier to sessionHandlingState)
        }

        override fun onSessionStatus(mediaDeliverySessionIdentifier: String?, contentIdentifier: String?, sessionHandlingState: String?) {}

        override fun onNotification(event: String, payload: Bundle) {}
    }

    // TS 26.501 clause 5.13.2: "3b: The Media Player requests the establishment of a streaming session by invoking a suitable method at reference point M11d on
    // the Media Session Handler, which acknowledges the request." The method createMediaDeliverySession() goes to the Media Session Handler with the service and
    // what the application knows of its content, and nothing is acknowledged until the Media Session Handler answers; its answer, with the media delivery session
    // identifier and the state of the session handling, reaches the listener of the application
    @Test
    fun case_c5037684387e_theMediaPlayerRequestsTheEstablishmentOfASessionAtM11dAndTheMediaSessionHandlerAcknowledgesIt() {
        val listener = Listener()
        adapter.generalSessionListener = listener
        adapter.createMediaDeliverySession("svc-1", contentId = "content-1", entryPoint = "http://as.example/manifest.mpd", domainNames = listOf("as.example"), accessToken = "token-1")
        val request = harness.sent(SessionHandlerMessageTypes.CREATE_MEDIA_DELIVERY_SESSION).single()
        assertEquals("svc-1", request.getString(Keys.SERVICE_ID))
        assertEquals("content-1", request.getString(Keys.CONTENT_ID))
        assertEquals("http://as.example/manifest.mpd", request.getString(Keys.ENTRY_POINT))
        assertEquals(arrayListOf("as.example"), request.getStringArrayList(Keys.DOMAIN_NAMES))
        assertEquals("token-1", request.getString(Keys.ACCESS_TOKEN))
        assertNotNull("the Media Session Handler knows which client to answer", request.getString(Keys.CLIENT_INSTANCE_ID))
        assertTrue(listener.created.isEmpty())
        harness.send(
            SessionHandlerMessageTypes.CREATE_MEDIA_DELIVERY_SESSION_REPLY,
            Bundle().apply {
                putString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER, "mds-9")
                putString(Keys.SESSION_HANDLING_STATE, "ACTIVE")
            }
        )
        assertEquals(listOf<Pair<String?, String?>>("mds-9" to "ACTIVE"), listener.created)
    }

    // TS 26.510 clause 5.4.2.1: "An external service identifier shall be provided as input parameter to the API method." and table 11.2.2.1-1: "serviceId |
    // string | M | The external service identifier (see table 8.2.3.1-1) of the Provisioning Session that this media delivery session pertains to." A call
    // with the external service identifier alone is a complete request: the message cites it, and nothing optional is invented for the other parameters
    @Test
    fun case_b6f128a820b8_theExternalServiceIdentifierAloneIsACompleteRequestToCreateAMediaDeliverySession() {
        adapter.createMediaDeliverySession("urn:example:service:42")
        val request = harness.sent(SessionHandlerMessageTypes.CREATE_MEDIA_DELIVERY_SESSION).single()
        assertEquals("urn:example:service:42", request.getString(Keys.SERVICE_ID))
        listOf(Keys.CONTENT_ID, Keys.ENTRY_POINT, Keys.DOMAIN_NAMES, Keys.ACCESS_TOKEN, Keys.SERVICE_ACCESS_INFORMATION).forEach {
            assertTrue("$it is optional and was not given", !request.containsKey(it))
        }
    }

    // TS 26.510 clause 11.2.2.2: "The destroyMediaDeliverySession() method is used to end the media delivery session and release the allocated resources
    // by the Media Session Handler." and clause 5.4.2.1: "The Media-aware Application or Media Access Function may explicitly terminate media session handling
    // of the media delivery session by invoking an appropriate API method on the Media Session Handler at reference point M6 or M11, respectively, citing
    // the target media delivery session identifier as input parameter." The Media Session Handler is told which session ends
    @Test
    fun case_0df981200ae8_theMediaDeliverySessionThatEndsIsCitedInTheRequestToTheMediaSessionHandler() {
        adapter.destroyMediaDeliverySession("mds-9")
        adapter.destroyMediaDeliverySession("mds-10")
        val requests = harness.sent(SessionHandlerMessageTypes.DESTROY_MEDIA_DELIVERY_SESSION)
        assertEquals(listOf("mds-9", "mds-10"), requests.map { it.getString(Keys.MEDIA_DELIVERY_SESSION_IDENTIFIER) })
        assertTrue(requests.all { it.getString(Keys.CLIENT_INSTANCE_ID) != null })
    }

    // TS 26.510 clause 5.4.2.2: "A UE entity may use the implicit service launch mechanism specified in clause 6 to initiate media session handling of a new
    // media delivery session." The Media Stream Handler hands the 3GPP Service URL to the Media Session Handler by message, and its status (TS 26.512
    // clause 4.8.3.4) reaches the listener of the application, or it gives the intent that the URL handler of the Media Session Handler launches by: the
    // URL, the package of the Media Session Handler and the Messenger of this instance. No media delivery session identifier is returned for the launch
    @Test
    fun case_344a4b858e09_aThreeGppServiceUrlIsHandedToTheMediaSessionHandlerByMessageOrByIntentToLaunchTheSession() {
        val statuses = ArrayList<Int>()
        val listener = object : GeneralSessionListener {
            override fun onMediaDeliverySessionCreated(mediaDeliverySessionIdentifier: String?, sessionHandlingState: String?) {}
            override fun onSessionStatus(mediaDeliverySessionIdentifier: String?, contentIdentifier: String?, sessionHandlingState: String?) {}
            override fun onServiceUrlLaunched(httpStatus: Int) {
                statuses.add(httpStatus)
            }

            override fun onNotification(event: String, payload: Bundle) {}
        }
        adapter.generalSessionListener = listener
        val serviceUrl = "https://launch.3gppservices.org/ms/svc-1"
        adapter.launchServiceUrl(serviceUrl)
        assertEquals(serviceUrl, harness.sent(SessionHandlerMessageTypes.LAUNCH_SERVICE_URL).single().getString(Keys.SERVICE_URL))
        harness.send(SessionHandlerMessageTypes.LAUNCH_SERVICE_URL_REPLY, Bundle().apply { putInt(Keys.HTTP_RESPONSE_CODE, 200) })
        assertEquals(listOf(200), statuses)

        val intent = adapter.serviceUrlIntent(serviceUrl)
        assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
        assertEquals(serviceUrl, intent.data.toString())
        assertEquals(com.fivegmag.a5gmsmediastreamhandler.service.MediaSessionHandlerPackage.STANDALONE_PACKAGE, intent.`package`)
        assertNotNull(intent.getParcelableExtra<android.os.Messenger>(Keys.LAUNCH_CLIENT_MESSENGER))
    }

    // The same request for a service of the service list of the application: the Media Session Handler is given the entry and starts the session for it
    @Test
    fun case_c5037684387e_theServiceListEntryThatTheApplicationChoseIsGivenToTheMediaSessionHandler() {
        val entry = ServiceListEntry("svc-1", "Service 1", arrayListOf(EntryPoint("http://as.example/manifest.mpd", "application/dash+xml", null)))
        adapter.initializePlaybackByServiceListEntry(entry)
        val request = harness.sent(SessionHandlerMessageTypes.START_PLAYBACK_BY_SERVICE_LIST_ENTRY_MESSAGE).single()
        request.classLoader = ServiceListEntry::class.java.classLoader
        assertEquals(entry, request.getParcelable<ServiceListEntry>("serviceListEntry"))
    }

    // TS 26.501 clause 5.1: "The 5GMSd Client may either receive a reference to that Service Access Information or the full Service Access Information from the
    // 5GMSd Application Provider." The references that the client takes are given to the Media Session Handler, which gets the full Service Access Information
    // (the service list entry, the M5 endpoint, the 3GPP Service URL), and the full Service Access Information is passed on as it is
    @Test
    fun case_2cefb8c1049d_aReferenceToTheServiceAccessInformationOrTheFullInformationIsGivenToTheMediaSessionHandler() {
        val entry = ServiceListEntry("svc-1", "Service 1", arrayListOf(EntryPoint("http://as.example/manifest.mpd", "application/dash+xml", null)))
        adapter.initializePlaybackByServiceListEntry(entry)
        adapter.setM5Endpoint("http://maf.example/3gpp-m5/v2/")
        adapter.launchServiceUrl("urn:3gpp:5gms:service-url:test")
        val information = ServiceAccessInformation("ps-1", "DOWNLINK", null, null, null)
        adapter.createMediaDeliverySession("svc-1", serviceAccessInformation = information)

        assertEquals(1, harness.sent(SessionHandlerMessageTypes.START_PLAYBACK_BY_SERVICE_LIST_ENTRY_MESSAGE).size)
        assertEquals("http://maf.example/3gpp-m5/v2/", harness.sent(SessionHandlerMessageTypes.SET_M5_ENDPOINT).single().getString("m5BaseUrl"))
        assertEquals("urn:3gpp:5gms:service-url:test", harness.sent(SessionHandlerMessageTypes.LAUNCH_SERVICE_URL).single().getString(Keys.SERVICE_URL))
        val full = harness.sent(SessionHandlerMessageTypes.CREATE_MEDIA_DELIVERY_SESSION).single()
        full.classLoader = ServiceAccessInformation::class.java.classLoader
        assertEquals(information, full.getParcelable<ServiceAccessInformation>(Keys.SERVICE_ACCESS_INFORMATION))
    }
}
