package com.fivegmag.a5gmsmediastreamhandler.player

import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest

interface IQoeMetricsReporter {

    fun initialize(lastQoeMetricsRequest: QoeMetricsRequest)

    fun getQoeMetricsReport(
        qoeMetricsRequest: QoeMetricsRequest,
        reportingClientId: String,
        recordingSessionId: String
    ): String

    fun reset()

    fun resetState()

    fun setLastQoeMetricsRequest(lastQoeMetricsRequest: QoeMetricsRequest)

    /** Whether the UE is inside the locationFilter of the configuration: the metrics are collected only then (TS 26.510 V19.2.0 clause 8.11.3.1) */
    fun setLocated(located: Boolean)
}