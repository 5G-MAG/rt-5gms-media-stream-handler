package com.fivegmag.a5gmsmediastreamhandler.service

/**
 * The initial bit rate recommendation of a media delivery session (TS 26.510 V19.2.0 clause 5.4.4): when the session starts, the Media Access
 * Function invokes the method of the Media Session Handler that determines it, requestBitRateRecommendation() (clause 11.4.1.1). The answer goes to
 * the NetworkAssistanceListener, from which the application may use it to set an initial bit rate or to select another Service Operation Point.
 *
 * The start of a media delivery session is its SESSION_HANDLING_ACTIVATED notification (table 11.2.3-2).
 */
class InitialBitRateRecommendation(
    private val requestBitRateRecommendation: (sessionId: String, componentReference: String) -> Unit
) {
    /**
     * The service component of the media delivery session that the recommendation is requested for. Table 11.4.1.1-1 makes the reference mandatory but the
     * specification does not say which component the Media Access Function names at the start; the Media Stream Handler does not know the components of the
     * service, so it is set by the application. Empty: the Media Session Handler decides (it cites the component of the dynamic QoS policy in force).
     */
    var componentReference: String = ""

    fun onSessionStarted(mediaDeliverySessionIdentifier: String?) {
        if (mediaDeliverySessionIdentifier.isNullOrEmpty()) return
        requestBitRateRecommendation(mediaDeliverySessionIdentifier, componentReference)
    }
}
