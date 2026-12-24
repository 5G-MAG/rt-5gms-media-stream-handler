package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.telephony.CellIdentityGsm
import android.telephony.CellIdentityLte
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import com.fivegmag.a5gmscommonlibrary.helpers.Metrics
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import io.mockk.every
import io.mockk.mockk
import org.greenrobot.eventbus.EventBus
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * ProjectTrackers issue 379, case 1d53ffba0d42: when locationReporting of the Service Access Information is true the QoE metrics reports carry the
 * UE location, and when it is false or omitted they do not (TS 26.510 V19.2.0 table 8.2.3.1-1). The location is the element Locations of the
 * supplemental event exposure reporting fields of the QoE report (TS 26.247 clause 10.6.2): the serving cells as hyphen separated codes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class QoeMetricsReporterLocationReportingTest {
    private val adapter = mockk<IExoPlayerAdapter>(relaxed = true).also {
        every { it.eventBus } returns EventBus.getDefault()
        every { it.getCurrentPeriodId() } returns "Period1"
    }
    private lateinit var reporter: QoeMetricsReporterExoplayer

    @Before
    fun setUp() {
        reporter = QoeMetricsReporterExoplayer(adapter)
    }

    @After
    fun tearDown() = reporter.reset()

    private fun request(locationReporting: Boolean) = QoeMetricsRequest(
        samplingPeriod = 1000, reportingInterval = 5000L, metrics = arrayListOf(Metrics.INITIAL_PLAYOUT_DELAY), locationReporting = locationReporting
    )

    private fun nr(mcc: String, mnc: String, nci: Long, serving: Boolean = true, registered: Boolean = true): CellInfo {
        val identity = mockk<CellIdentityNr>(relaxed = true).also {
            every { it.mccString } returns mcc
            every { it.mncString } returns mnc
            every { it.nci } returns nci
        }
        return mockk<CellInfoNr>(relaxed = true).also {
            every { it.cellIdentity } returns identity
            every { it.isRegistered } returns registered
            every { it.cellConnectionStatus } returns if (serving) CellInfo.CONNECTION_PRIMARY_SERVING else CellInfo.CONNECTION_NONE
        }
    }

    private fun lte(mcc: String, mnc: String, eci: Int): CellInfo {
        val identity = mockk<CellIdentityLte>(relaxed = true).also {
            every { it.mccString } returns mcc
            every { it.mncString } returns mnc
            every { it.ci } returns eci
        }
        return mockk<CellInfoLte>(relaxed = true).also {
            every { it.cellIdentity } returns identity
            every { it.isRegistered } returns true
            every { it.cellConnectionStatus } returns CellInfo.CONNECTION_PRIMARY_SERVING
        }
    }

    private fun gsm(mcc: String, mnc: String, lac: Int, cid: Int): CellInfo {
        val identity = mockk<CellIdentityGsm>(relaxed = true).also {
            every { it.mccString } returns mcc
            every { it.mncString } returns mnc
            every { it.lac } returns lac
            every { it.cid } returns cid
        }
        return mockk<CellInfoGsm>(relaxed = true).also {
            every { it.cellIdentity } returns identity
            every { it.isRegistered } returns true
            every { it.cellConnectionStatus } returns CellInfo.CONNECTION_PRIMARY_SERVING
        }
    }

    // the recording session identifier of the 3GPP scheme is a hexBinary value
    private val recordingSessionId = "00AB"

    private fun report(locationReporting: Boolean, vararg cells: CellInfo): String {
        val request = request(locationReporting)
        reporter.initialize(request)
        PlaybackSessionSimulator.simulateFullPlaybackSession()
        if (cells.isNotEmpty()) PlaybackSessionSimulator.simulateCellInfoUpdated(cells.toMutableList())
        return reporter.getQoeMetricsReport(request, "client-1", recordingSessionId)
    }

    @Test
    fun case_1d53ffba0d42_theReportCarriesTheServingCellWhenLocationReportingIsTrue() {
        val xml = report(true, nr("001", "01", 0xABCL))
        assertTrue(xml, xml.contains("<evex:Locations><evex:NCGI>001-001-000000ABC</evex:NCGI></evex:Locations>"))
        assertTrue(xml, xml.contains("xmlns:evex=\"urn:3gpp:metadata:2024:PSS:SupplementalEventExposureReportingFields\""))
    }

    @Test
    fun case_1d53ffba0d42_theLocationsStandBetweenTheThirdAndTheFourthDelimiterAndTheReportIsValid() {
        val xml = report(true, nr("001", "01", 0xABCL))
        val d = "<sv:delimiter>0</sv:delimiter>"
        assertTrue(xml, xml.contains("$d$d$d<evex:Locations>"))
        assertTrue(xml, xml.contains("</evex:Locations>$d"))
        QoeSchemaValidator.validate(xml)
    }

    @Test
    fun case_1d53ffba0d42_theReportCarriesNoLocationWhenLocationReportingIsFalse() {
        val xml = report(false, nr("001", "01", 0xABCL))
        assertFalse(xml, xml.contains("Locations"))
        assertFalse(xml, xml.contains("xmlns:evex"))
    }

    @Test
    fun case_1d53ffba0d42_theReportCarriesNoLocationWhenNoServingCellIsKnown() {
        val xml = report(true)
        assertFalse(xml, xml.contains("Locations"))
    }

    @Test
    fun case_1d53ffba0d42_aCellThatDoesNotServeTheUeIsNotALocation() {
        val xml = report(true, nr("001", "01", 0xABCL, serving = false), nr("001", "01", 0xABDL, registered = false))
        assertFalse(xml, xml.contains("Locations"))
    }

    @Test
    fun case_1d53ffba0d42_everyKindOfCellIsWrittenWithTheCodesOfItsGlobalIdentification() {
        val xml = report(true, nr("262", "2", 0x1_2345_6789L), lte("262", "02", 0x123ABC), gsm("262", "002", 0x1F, 0xA))
        assertTrue(xml, xml.contains("<evex:CGI>262-002-001F-000A</evex:CGI>"))
        assertTrue(xml, xml.contains("<evex:ECGI>262-002-0123ABC</evex:ECGI>"))
        assertTrue(xml, xml.contains("<evex:NCGI>262-002-123456789</evex:NCGI>"))
    }

    @Test
    fun case_1d53ffba0d42_theCellsOfTheReportingPeriodAreListedOnceInTheOrderInWhichTheUeWasServedByThem() {
        val request = request(true)
        reporter.initialize(request)
        PlaybackSessionSimulator.simulateFullPlaybackSession()
        PlaybackSessionSimulator.simulateCellInfoUpdated(arrayListOf(nr("001", "01", 0xAL)))
        PlaybackSessionSimulator.simulateCellInfoUpdated(arrayListOf(nr("001", "01", 0xBL)))
        PlaybackSessionSimulator.simulateCellInfoUpdated(arrayListOf(nr("001", "01", 0xAL)))
        val xml = reporter.getQoeMetricsReport(request, "client-1", recordingSessionId)
        assertTrue(xml, xml.contains("<evex:NCGI>001-001-00000000A</evex:NCGI><evex:NCGI>001-001-00000000B</evex:NCGI></evex:Locations>"))
    }

    @Test
    fun case_1d53ffba0d42_theCellWhereTheUeStaysIsInTheNextReportToo() {
        val request = request(true)
        reporter.initialize(request)
        PlaybackSessionSimulator.simulateFullPlaybackSession()
        PlaybackSessionSimulator.simulateCellInfoUpdated(arrayListOf(nr("001", "01", 0xAL)))
        PlaybackSessionSimulator.simulateCellInfoUpdated(arrayListOf(nr("001", "01", 0xBL)))
        reporter.getQoeMetricsReport(request, "client-1", recordingSessionId)
        reporter.resetState()
        PlaybackSessionSimulator.simulateFullPlaybackSession()
        val second = reporter.getQoeMetricsReport(request, "client-1", recordingSessionId)
        // the first report listed both cells; the next one lists the cell where the UE is now, not the one it left
        assertTrue(second, second.contains("<evex:NCGI>001-001-00000000B</evex:NCGI></evex:Locations>"))
        assertFalse(second, second.contains("00000000A"))
    }
}
