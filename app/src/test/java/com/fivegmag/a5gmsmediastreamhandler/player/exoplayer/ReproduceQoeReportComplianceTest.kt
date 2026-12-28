package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.regex.Pattern

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class ReproduceQoeReportComplianceTest {

    private lateinit var reporter: QoeMetricsReporterExoplayer
    private val mockExoPlayerAdapter = mockk<IExoPlayerAdapter>(relaxed = true)

    // the tests post the player events on the default bus: the adapter hands out that bus
    init {
        io.mockk.every { mockExoPlayerAdapter.eventBus } returns org.greenrobot.eventbus.EventBus.getDefault()
    }

    @Before
    fun setUp() {
        every { mockExoPlayerAdapter.getCurrentPeriodId() } returns "Period1"
        reporter = QoeMetricsReporterExoplayer(mockExoPlayerAdapter)
    }


    // TS 26.510 clause 5.6.3 and TS 26.512 clause 4.9.2: the metrics that the Media Stream Handler returns use the format of clause 10.6 of TS 26.247 (the document format of its clause 10.6.2 is the schema)
    @Test
    fun case_2fbc813f8d71_0945e49b7f67_theReportOfAFullPlaybackSessionCompliesWithTheSchemaOfTheQoeReport() {
        val request = mockk<QoeMetricsRequest>(relaxed = true)
        every { request.metrics } returns ArrayList()
        every { request.reportingInterval } returns 5000L

        reporter.initialize(request)
        PlaybackSessionSimulator.simulateFullPlaybackSession()

        // Use valid hex for session ID to pass schema validation (hexBinary)
        val xmlReport = reporter.getQoeMetricsReport(request, "client-1", "deadbeef1234")
        
        println("Generated XML Report:\n$xmlReport")

        // Trigger validation - this will throw AssertionError with details if it fails
        QoeSchemaValidator.validate(xmlReport)
    }
}
