package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.upstream.BandwidthMeter
import com.fivegmag.a5gmscommonlibrary.helpers.StatusInformation
import com.fivegmag.a5gmsmediastreamhandler.MediaSessionHandlerHarness
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The status information averageThroughput of the Media Player (TS 26.512 table 13.2.6-1) on the real Media3 player: the throughput that the adaptive
 * bit rate logic of the player computes from what the player downloads is the estimate of the bandwidth meter that the player owns, which is the meter
 * that is fed by the transfers of the player. The clock of Robolectric does not run during a transfer, so the meter measures nothing in these tests:
 * what is proved is whose meter the status reads.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@UnstableApi
class AverageThroughputRealPlayerTest {
    private val harness = MediaSessionHandlerHarness().start().withRealPlayer()

    @After
    fun tearDown() {
        harness.stop()
    }

    private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).also { it.isAccessible = true }.get(owner)

    // TS 26.512 table 13.2.6-1: "averageThroughput | float | none | Current average throughput computed in the ABR logic in bit/s." The ABR logic of the
    // player decides on the estimate of the bandwidth meter of the player; the status is that estimate, not that of a meter that no transfer feeds
    @Test
    fun case_averageThroughputIsTheEstimateOfTheBandwidthMeterThatThePlayerUses() {
        val adapter = harness.adapter.getExoPlayerAdapter()
        val player = adapter.getPlayerInstance() as ExoPlayer
        val playerMeter = field(player, "bandwidthMeter") as BandwidthMeter
        assertSame("the status reads the meter of the player", playerMeter, field(adapter, "bandwidthMeter"))
        assertEquals(playerMeter.bitrateEstimate, (adapter.getStatusInformation(StatusInformation.AVERAGE_THROUGHPUT) as Number).toLong())
    }
}
