package com.fivegmag.a5gmsmediastreamhandler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportingClientIdStoreTest {
    private var stored: String? = null
    private var made = 0
    private fun store() = ReportingClientIdStore({ stored }, { stored = it }, { "id-" + (++made) })

    // TS 26.512 clause 11.4.3.2 (and TS 26.510 clause 5.3.5.2): without a GPSI the client identifier is a stable string; it is made once and kept, so that the next media delivery session and the next start have the same one
    @Test
    fun case_2250a3f4ae0c_theIdentifierIsMadeOnceAndKept() {
        assertEquals("id-1", store().get())
        assertEquals("id-1", store().get())
        assertEquals(1, made)
    }

    // TS 26.512 clause 11.4.3.2 (and TS 26.510 clause 5.3.5.2): without a GPSI the client identifier is a stable string; it is made once and kept, so that the next media delivery session and the next start have the same one
    @Test
    fun case_2250a3f4ae0c_aKeptIdentifierIsUsedByANewInstance() {
        stored = "kept"
        assertEquals("kept", store().get())
        assertEquals(0, made)
    }

    // TS 26.512 clause 11.4.3.2 (and TS 26.510 clause 5.3.5.2): without a GPSI the client identifier is a stable string; it is made once and kept, so that the next media delivery session and the next start have the same one
    @Test
    fun case_2250a3f4ae0c_anEmptyKeptValueIsReplaced() {
        stored = ""
        assertEquals("id-1", store().get())
        assertEquals("id-1", stored)
    }

    // Clause 5.3.6.2: the GPSI is used if available; SubscriptionManager.getPhoneNumber is available on Android 13 (API 33) and later
    @Test
    fun theMsisdnIsAvailableFromAndroid13() {
        assertFalse(ReportingClientIdStore.msisdnIsAvailableOn(32))
        assertTrue(ReportingClientIdStore.msisdnIsAvailableOn(33))
        assertTrue(ReportingClientIdStore.msisdnIsAvailableOn(34))
    }

    // TS 26.512 V19.3.0 clause 11.4.3.2: "In both cases, the ReceptionReport@clientID attribute should be populated with a GPSI value as defined by
    // TS 23.003 [7], if present and available to the Media Session Handler." The GPSI of the type MSISDN is the number of clause 3.3 of TS 23.003,
    // the digits of the E.164 number: the platform gives it with a plus sign and may group it with spaces or hyphens (cases 0de711cea92a and
    // 2250a3f4ae0c)
    @Test
    fun case_0de711cea92a_2250a3f4ae0c_theMsisdnIsTheDigitsOfThePhoneNumberOfThePlatform() {
        assertEquals("35848574673", ReportingClientIdStore.msisdnOf("+35848574673"))
        assertEquals("35848574673", ReportingClientIdStore.msisdnOf("+358 48 574 673"))
        assertEquals("358485746738", ReportingClientIdStore.msisdnOf("+358-48-574-6738"))
        assertEquals("41791234567", ReportingClientIdStore.msisdnOf("+41 (79) 123 45 67"))
        assertEquals("35848574673", ReportingClientIdStore.msisdnOf("35848574673"))
    }

    // TS 29.571 V19.8.0 clause 5.3.2: the MSISDN of a GPSI has 5 to 15 digits (pattern msisdn-[0-9]{5,15}); other values are not an MSISDN and the
    // stable random identifier takes over
    @Test
    fun case_0de711cea92a_2250a3f4ae0c_whatIsNotAnMsisdnGivesNoMsisdn() {
        assertNull(ReportingClientIdStore.msisdnOf(null))
        assertNull(ReportingClientIdStore.msisdnOf(""))
        assertNull(ReportingClientIdStore.msisdnOf("   "))
        assertNull(ReportingClientIdStore.msisdnOf("unknown"))
        assertNull(ReportingClientIdStore.msisdnOf("+1234"))
        assertNull(ReportingClientIdStore.msisdnOf("+1234567890123456"))
    }

    @Test
    fun case_0de711cea92a_2250a3f4ae0c_theLimitsOfFiveAndFifteenDigitsAreAnMsisdn() {
        assertEquals("12345", ReportingClientIdStore.msisdnOf("12345"))
        assertEquals("123456789012345", ReportingClientIdStore.msisdnOf("+123456789012345"))
    }
}
