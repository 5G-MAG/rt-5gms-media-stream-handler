package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The configuration of a metrics collection job in the format of clause L.2 of TS 26.247 V19.1.0, of which only the attribute metrics is used
 * (TS 26.510 V19.2.0 clause 5.6.3: "The format of the configuration shall be according to clause L.2 of [8], but only the metrics attribute in the
 * configuration shall be used for this purpose."; TS 26.512 V19.3.0 clause 4.9.2).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class QmcJobConfigurationTest {
    private val ns = "urn:3GPP:ns:PSS:DASH:QMC14"
    private fun doc(attributes: String) = """<?xml version="1.0" encoding="UTF-8"?><QmcConfiguration xmlns="$ns" $attributes/>"""
    private val qm10 = "urn:3GPP:ns:PSS:DASH:QM10"
    private val vr = "urn:3gpp:metadata:2020:VR:metrics"

    @Test
    fun case_ddd125c4ae38_theMetricsAreThoseOfTheAttributeMetrics() {
        assertEquals(listOf("$qm10#BufferLevel", "$qm10#InitialPlayoutDelay"), QmcJobConfiguration.metricsOf(doc("""metrics="BufferLevel(1000) InitialPlayoutDelay""""))!!)
    }

    @Test
    fun case_ddd125c4ae38_aMetricOfTheVirtualRealityVocabularyHasItsIdentifier() {
        assertEquals(listOf("$vr#VrDeviceInformation"), QmcJobConfiguration.metricsOf(doc("""metrics="VrDeviceInformation""""))!!)
    }

    @Test
    fun case_3d62c869471e_theOtherAttributesAreNotUsedForTheJob() {
        val request = QoeMetricsRequest(scheme = qm10, samplingPeriod = 1, reportingInterval = 30, metrics = arrayListOf("$qm10#HttpList"), metricsReportingConfigurationId = "ran-nr-1",
            jobConfiguration = doc("""metrics="BufferLevel" samplePercentage="10" reportingInterval="5" sliceScope="1""""))
        val effective = QmcJobConfiguration.effective(request)
        assertEquals(arrayListOf("$qm10#BufferLevel"), effective.metrics)
        assertEquals(30L, effective.reportingInterval)
        assertEquals(1L, effective.samplingPeriod)
        assertEquals("ran-nr-1", effective.metricsReportingConfigurationId)
    }

    @Test
    fun aRequestWithoutAJobConfigurationIsAsItIs() {
        val request = QoeMetricsRequest(scheme = qm10, samplingPeriod = 1, metrics = arrayListOf("$qm10#HttpList"))
        assertSame(request, QmcJobConfiguration.effective(request))
    }

    @Test
    fun aJobConfigurationThatIsNotUsableLeavesTheRequestAsItIs() {
        for (bad in listOf("", "not xml", doc(""), doc("""metrics="""""), """<?xml version="1.0"?><Other xmlns="$ns" metrics="BufferLevel"/>""",
            """<?xml version="1.0"?><!DOCTYPE a [<!ENTITY x "y">]><QmcConfiguration xmlns="$ns" metrics="&x;"/>""")) {
            assertNull(bad, QmcJobConfiguration.metricsOf(bad))
        }
    }
}
