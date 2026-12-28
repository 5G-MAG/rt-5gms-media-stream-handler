package com.fivegmag.a5gmsmediastreamhandler

import android.Manifest
import android.content.Context
import android.os.Bundle
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.MediaLoadData
import com.fasterxml.jackson.databind.ObjectMapper
import com.fivegmag.a5gmscommonlibrary.consumptionReporting.ConsumptionRequest
import com.fivegmag.a5gmscommonlibrary.eventbus.DownstreamFormatChangedEvent
import com.fivegmag.a5gmscommonlibrary.eventbus.PlaybackStateChangedEvent
import com.fivegmag.a5gmscommonlibrary.helpers.MetricReportingSchemes
import com.fivegmag.a5gmscommonlibrary.helpers.PlayerStates
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsResponse
import com.fivegmag.a5gmscommonlibrary.session.PlaybackRequest
import io.mockk.mockk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager

/**
 * The reporting client identifier that the Media Stream Handler puts into its consumption reports and its QoE metrics reports (TS 26.510 clause 5.3.6.2,
 * TS 26.512 clause 11.4.3.2), as the platform gives or does not give it: the phone number of the active SIM, or no number at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class ReportingClientIdentifierTest {
    private val application get() = RuntimeEnvironment.getApplication()
    private val harnesses = ArrayList<MediaSessionHandlerHarness>()
    private val mapper = ObjectMapper()

    @After
    fun tearDown() = harnesses.forEach { it.stop() }

    // a SIM that has the phone number, and the permission of the application to read it
    private fun simWithPhoneNumber(phoneNumber: String, permitted: Boolean = true) {
        val subscriptions = application.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
        val shadow = shadowOf(subscriptions)
        val info = ShadowSubscriptionManager.SubscriptionInfoBuilder.newBuilder().setId(1).setSimSlotIndex(0).setCarrierName("Operator").buildSubscriptionInfo()
        shadow.setActiveSubscriptionInfos(info)
        shadow.setPhoneNumber(1, phoneNumber)
        shadow.setReadPhoneNumbersPermission(true)
        shadowOf(application.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager).setSimOperatorName("Operator")
        if (permitted) shadowOf(application).grantPermissions(Manifest.permission.READ_PHONE_NUMBERS)
    }

    private fun mediaStreamHandler(): MediaSessionHandlerHarness = MediaSessionHandlerHarness().start().also { harnesses.add(it) }

    private fun clientIdOf(harness: MediaSessionHandlerHarness): String =
        MediaSessionHandlerAdapter::class.java.getDeclaredField("consumptionReportingController").also { it.isAccessible = true }.get(harness.adapter)
            .let { it.javaClass.getMethod("getReportingClientId").invoke(it) as String }

    // the report that the Media Stream Handler submits through the Media Session Handler when the media ends
    private fun consumptionReport(harness: MediaSessionHandlerHarness): com.fasterxml.jackson.databind.JsonNode {
        harness.attached("http://5gmsd.example/live/manifest.mpd")
        val request = PlaybackRequest(ArrayList(), ConsumptionRequest(), ArrayList(), "stream-1", "mds-1")
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", request) })
        val bus = harness.adapter.getExoPlayerAdapter().eventBus
        val format = Format.Builder().setId("video-720p").setContainerMimeType("video/mp4").build()
        bus.post(DownstreamFormatChangedEvent(mockk<AnalyticsListener.EventTime>(relaxed = true), MediaLoadData(1, 2, format, 0, null, 0L, 0L)))
        bus.post(PlaybackStateChangedEvent(mockk<AnalyticsListener.EventTime>(relaxed = true), PlayerStates.ENDED))
        return mapper.readTree(harness.sent(SessionHandlerMessageTypes.CONSUMPTION_REPORT).single().getString("consumptionReport"))
    }

    // TS 26.510 clause 5.3.6.2: "A reporting client identifier shall be included in the consumption report. If available to the consumption reporting
    // entity, its value should be a GPSI value as defined by TS 23.003 [16]." The GPSI of the type MSISDN is the number of the SIM in digits.
    @Test
    fun case_c18dd18177ff_59213de815c7_theConsumptionReportCarriesTheMsisdnOfTheSimAsGpsiWhenThePlatformGivesIt() {
        simWithPhoneNumber("+41 79 123 45 67")
        val report = consumptionReport(mediaStreamHandler())
        assertEquals("41791234567", report.get("reportingClientId").asText())
    }

    // The same sentence in clause 5.3.6.2, "Otherwise, the reporting client identifier should be represented by a stable and globally unique string.":
    // without the permission to read the phone number there is no GPSI, and the identifier is a random UUID that the next start of the application
    // finds again
    @Test
    fun case_c18dd18177ff_59213de815c7_withoutAGpsiTheIdentifierIsARandomUuidThatStaysTheSameAcrossStarts() {
        simWithPhoneNumber("+41 79 123 45 67", permitted = false)
        val first = consumptionReport(mediaStreamHandler()).get("reportingClientId").asText()
        assertTrue(first, java.util.UUID.fromString(first).toString() == first)
        val second = consumptionReport(mediaStreamHandler()).get("reportingClientId").asText()
        assertEquals("stable: the same identifier after the application is started again", first, second)
    }

    // "globally unique": the identifier is made once for an installation and is not a constant of the code, so another installation (no stored value)
    // gets another one
    @Test
    fun case_c18dd18177ff_59213de815c7_anotherInstallationGetsAnotherIdentifier() {
        val first = clientIdOf(mediaStreamHandler())
        application.getSharedPreferences("5gms-media-stream-handler", Context.MODE_PRIVATE).edit().clear().commit()
        val other = clientIdOf(mediaStreamHandler())
        assertNotEquals(first, other)
    }

    // A SIM that gives no number (empty or something that is not a number) is no GPSI either
    @Test
    fun case_c18dd18177ff_59213de815c7_aSimWithoutAPhoneNumberGivesNoGpsi() {
        simWithPhoneNumber("")
        val id = clientIdOf(mediaStreamHandler())
        assertEquals(id, java.util.UUID.fromString(id).toString())
    }

    // TS 26.512 clause 11.4.3.2: "In both cases, the ReceptionReport@clientID attribute should be populated with a GPSI value as defined by TS 23.003
    // [7], if present and available to the Media Session Handler." The QoE report of the Media Stream Handler has the identifier of its consumption
    // report, so that the Media AF can relate the two
    @Test
    fun case_3eb237821376_theClientIdOfTheQoeReportIsTheGpsiOfTheUserAndTheSameAsInTheConsumptionReport() {
        simWithPhoneNumber("+41 79 123 45 67")
        val harness = mediaStreamHandler().withPlayer()
        val request = QoeMetricsRequest(MetricReportingSchemes.THREE_GPP_VR_METRIC_REPORTING, 1, 5, ArrayList(), "qoe-1")
        val playback = PlaybackRequest(ArrayList(), ConsumptionRequest(), arrayListOf(request), "stream-1", "mds-1")
        harness.attached("http://5gmsd.example/live/manifest.mpd")
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playback) })
        harness.send(SessionHandlerMessageTypes.GET_QOE_METRICS_REPORT, Bundle().apply { putParcelable("qoeMetricsRequest", request) })
        val response = harness.sent(SessionHandlerMessageTypes.REPORT_QOE_METRICS).single().apply { classLoader = QoeMetricsResponse::class.java.classLoader }
            .getParcelable<QoeMetricsResponse>("qoeMetricsResponse")!!
        assertEquals("qoe-1", response.metricsReportingConfigurationId)
        val clientId = Regex("""clientID="([^"]*)"""").find(response.metricsString)?.groupValues?.get(1)
        assertEquals(response.metricsString, "41791234567", clientId)
        assertEquals(clientIdOf(harness), clientId)
    }

    // the QoE report that the Media Stream Handler gives the Media Session Handler for a configuration of the scheme, and the clientID attribute of its ReceptionReport
    private fun qoeReportClientId(harness: MediaSessionHandlerHarness, scheme: String): String {
        harness.withPlayer()
        val request = QoeMetricsRequest(scheme, 1, 5, ArrayList(), "qoe-1")
        val playback = PlaybackRequest(ArrayList(), ConsumptionRequest(), arrayListOf(request), "stream-1", "mds-1")
        harness.attached("http://5gmsd.example/live/manifest.mpd")
        harness.send(SessionHandlerMessageTypes.TRIGGER_PLAYBACK, Bundle().apply { putParcelable("playbackRequest", playback) })
        harness.send(SessionHandlerMessageTypes.GET_QOE_METRICS_REPORT, Bundle().apply { putParcelable("qoeMetricsRequest", request) })
        val response = harness.sent(SessionHandlerMessageTypes.REPORT_QOE_METRICS).single().apply { classLoader = QoeMetricsResponse::class.java.classLoader }
            .getParcelable<QoeMetricsResponse>("qoeMetricsResponse")!!
        return Regex("""clientID="([^"]*)"""").find(response.metricsString)?.groupValues?.get(1) ?: throw AssertionError("no clientID in " + response.metricsString)
    }

    // TS 26.512 clause 11.4.3.2: the ReceptionReport@clientID attribute is populated with a GPSI "if present and available to the Media Session Handler. Otherwise, this
    // attribute should be represented by a stable and globally unique string." Without a phone number (no permission to read it) the attribute of the QoE report of both
    // schemes is a random UUID; it is stable (the application that is started again has the same one, and the consumption report carries it too) and an installation
    // that has stored nothing has another one
    @Test
    fun case_2250a3f4ae0c_withoutAGpsiTheClientIdOfTheQoeReportIsAStableAndGloballyUniqueString() {
        simWithPhoneNumber("+41 79 123 45 67", permitted = false)
        for (scheme in listOf(MetricReportingSchemes.THREE_GPP_DASH_METRIC_REPORTING, MetricReportingSchemes.THREE_GPP_VR_METRIC_REPORTING)) {
            application.getSharedPreferences("5gms-media-stream-handler", Context.MODE_PRIVATE).edit().clear().commit()
            val first = qoeReportClientId(mediaStreamHandler(), scheme)
            assertEquals(scheme, java.util.UUID.fromString(first).toString(), first)
            assertEquals("stable: the same string when the application is started again", first, qoeReportClientId(mediaStreamHandler(), scheme))
            assertEquals("the consumption report of the same installation has it too", first, consumptionReport(mediaStreamHandler()).get("reportingClientId").asText())
            application.getSharedPreferences("5gms-media-stream-handler", Context.MODE_PRIVATE).edit().clear().commit()
            assertNotEquals("globally unique: another installation has another string", first, qoeReportClientId(mediaStreamHandler(), scheme))
        }
    }
}
