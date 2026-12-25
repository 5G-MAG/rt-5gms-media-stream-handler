package com.fivegmag.a5gmsmediastreamhandler.service

import com.fivegmag.a5gmscommonlibrary.helpers.DeliveryNetworkPreferences
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerBundleKeys as Keys
import com.fivegmag.a5gmscommonlibrary.helpers.SessionHandlerMessageTypes
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The Media Player transmits user preferences to the Media Session Handler: the consumption reporting user preferences (steps 8 and 2 of clauses 5.6.1 and
 * 5.12.3 of TS 26.501 V19.4.0) and the preference for the delivery network of a hybrid unicast and MBS service (clause 5.12.4.1: "according to reception
 * conditions, user preferences or other policies"). Implementation choice (the specification is silent): the messages and their payloads are those of the
 * common library. Cases 86f3a98240fb and a4ea9cd507fb of ProjectTrackers issue 338.
 */
class UserPreferencePayloadsUnitTest {
    @Test
    fun case_86f3a98240fb_theConsumptionReportingPreferenceCarriesWhetherReportsMayBeSent() {
        assertEquals(mapOf(Keys.CONSUMPTION_REPORTING_ENABLED to false), UserPreferencePayloads.consumptionReporting(false))
        assertEquals(mapOf(Keys.CONSUMPTION_REPORTING_ENABLED to true), UserPreferencePayloads.consumptionReporting(true))
    }

    @Test
    fun case_a4ea9cd507fb_theDeliveryNetworkPreferenceCarriesTheValue() {
        assertEquals(
            mapOf(Keys.DELIVERY_NETWORK_PREFERENCE to DeliveryNetworkPreferences.UNICAST),
            UserPreferencePayloads.deliveryNetwork(DeliveryNetworkPreferences.UNICAST)
        )
    }

    // the two messages are told apart from the others by their numbers
    @Test
    fun case_86f3a98240fb_theMessagesAreTheOnesOfTheCommonLibrary() {
        assertEquals(53, UserPreferencePayloads.DELIVERY_NETWORK_MESSAGE)
        assertEquals(SessionHandlerMessageTypes.SET_DELIVERY_NETWORK_PREFERENCE, UserPreferencePayloads.DELIVERY_NETWORK_MESSAGE)
        assertEquals(54, UserPreferencePayloads.CONSUMPTION_REPORTING_MESSAGE)
        assertEquals(SessionHandlerMessageTypes.SET_CONSUMPTION_REPORTING_PREFERENCES, UserPreferencePayloads.CONSUMPTION_REPORTING_MESSAGE)
    }
}
