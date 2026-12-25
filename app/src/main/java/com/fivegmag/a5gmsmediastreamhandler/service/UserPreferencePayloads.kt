package com.fivegmag.a5gmsmediastreamhandler.service

import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys as Keys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes

/**
 * The messages by which the Media Player transmits user preferences to the Media Session Handler: the consumption reporting user preferences (step 8 of
 * clause 5.6.1 and step 2 of clause 5.12.3 of TS 26.501 V19.4.0) and the preference for the delivery network of a hybrid unicast and MBS service
 * (clause 5.12.4.1: "according to reception conditions, user preferences or other policies"). Implementation choice (the specification is silent): the
 * messages, their payloads and their values are those of the common library, applying to every media delivery session of this instance.
 */
object UserPreferencePayloads {
    const val DELIVERY_NETWORK_MESSAGE = SessionHandlerMessageTypes.SET_DELIVERY_NETWORK_PREFERENCE
    const val CONSUMPTION_REPORTING_MESSAGE = SessionHandlerMessageTypes.SET_CONSUMPTION_REPORTING_PREFERENCES

    /** [preference] is one of DeliveryNetworkPreferences: AUTOMATIC or UNICAST */
    fun deliveryNetwork(preference: String): Map<String, Any?> = mapOf(Keys.DELIVERY_NETWORK_PREFERENCE to preference)

    /** Whether the user allows consumption reports to be sent */
    fun consumptionReporting(enabled: Boolean): Map<String, Any?> = mapOf(Keys.CONSUMPTION_REPORTING_ENABLED to enabled)
}
