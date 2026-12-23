package com.fivegmag.a5gmsmediastreamhandler

/**
 * The reporting client identifier that is not an MSISDN: a random identifier made once and kept, so that it is the same across media delivery
 * sessions of this installation ("stable and globally unique", TS 26.510 V19.2.0 clause 5.3.6.2).
 */
class ReportingClientIdStore(
    private val read: () -> String?,
    private val write: (String) -> Unit,
    private val generate: () -> String
) {
    companion object {
        /** Whether the platform can give the MSISDN, which is the GPSI "if available" (TS 26.510 V19.2.0 clause 5.3.6.2): SubscriptionManager.getPhoneNumber exists from Android 13 (API 33) */
        fun msisdnIsAvailableOn(sdkInt: Int): Boolean = sdkInt >= 33

        /** The MSISDN of a GPSI has 5 to 15 digits (TS 29.571 V19.8.0 clause 5.3.2, pattern msisdn-[0-9]{5,15}) */
        private const val MSISDN_MIN_DIGITS = 5
        private const val MSISDN_MAX_DIGITS = 15

        /**
         * The GPSI of the type MSISDN is the number of clause 3.3 of TS 23.003, the digits of the E.164 number. The platform gives the phone number
         * with a plus sign and may group the digits with spaces or hyphens: only the digits are kept (TS 26.512 V19.3.0 clause 11.4.3.2: "...the
         * ReceptionReport@clientID attribute should be populated with a GPSI value as defined by TS 23.003 [7], if present and available to the
         * Media Session Handler."). A value that does not have 5 to 15 digits is not an MSISDN: the result is null.
         */
        fun msisdnOf(phoneNumber: String?): String? {
            val digits = phoneNumber.orEmpty().filter { it in '0'..'9' }
            return if (digits.length in MSISDN_MIN_DIGITS..MSISDN_MAX_DIGITS) digits else null
        }
    }

    fun get(): String {
        read()?.takeIf { it.isNotEmpty() }?.let { return it }
        val created = generate()
        write(created)
        return created
    }
}
