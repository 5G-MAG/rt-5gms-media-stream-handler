package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import com.fivegmag.a5gmscommonlibrary.session.HostRecord
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

/**
 * ProjectTrackers issue 149, case c984117586d2: before connecting, the Media Stream Handler resolves the host name of the Media Entry Point to the IP
 * address of the EAS instance that the Media Session Handler selected; every other host name resolves as the system resolves it.
 */
class RecordedDnsTest {
    private val asked = ArrayList<String>()
    private val system = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            asked.add(hostname)
            return listOf(InetAddress.getByAddress(hostname, byteArrayOf(10, 0, 0, 1)))
        }
    }

    private fun dns(vararg records: HostRecord) = RecordedDns({ records.toList() }, system)

    private fun addresses(dns: Dns, host: String) = dns.lookup(host).map { it.hostAddress }

    @Test
    fun case_c984117586d2_theHostNameOfTheRecordResolvesToItsAddressesInTheirOrder() {
        val dns = dns(HostRecord("media.example", arrayListOf("192.0.2.10", "2001:db8::10", "192.0.2.11")))
        assertEquals(listOf("192.0.2.10", "2001:db8:0:0:0:0:0:10", "192.0.2.11"), addresses(dns, "media.example"))
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun case_c984117586d2_aHostNameIsComparedWithoutRegardToTheCase() {
        val dns = dns(HostRecord("Media.Example", arrayListOf("192.0.2.10")))
        assertEquals(listOf("192.0.2.10"), addresses(dns, "media.example"))
    }

    @Test
    fun case_c984117586d2_anotherHostNameResolvesAsTheSystemResolvesIt() {
        val dns = dns(HostRecord("media.example", arrayListOf("192.0.2.10")))
        assertEquals(listOf("10.0.0.1"), addresses(dns, "cdn.example"))
        assertEquals(listOf("cdn.example"), asked)
    }

    @Test
    fun case_c984117586d2_withoutRecordsEveryHostNameResolvesAsTheSystemResolvesIt() {
        assertEquals(listOf("10.0.0.1"), addresses(RecordedDns({ null }, system), "media.example"))
        assertEquals(listOf("10.0.0.1"), addresses(RecordedDns({ emptyList() }, system), "media.example"))
    }

    @Test
    fun case_c984117586d2_aRecordWithNoUsableAddressLeavesTheHostNameToTheSystem() {
        val dns = dns(HostRecord("media.example", arrayListOf("not an address", "eas.example", "999.1.1.1")))
        assertEquals(listOf("10.0.0.1"), addresses(dns, "media.example"))
        assertEquals(listOf("media.example"), asked)
    }

    @Test
    fun case_c984117586d2_theAddressesThatAreUsableAreKeptWhenOthersOfTheRecordAreNot() {
        val dns = dns(HostRecord("media.example", arrayListOf("not an address", "192.0.2.10")))
        assertEquals(listOf("192.0.2.10"), addresses(dns, "media.example"))
        assertEquals(emptyList<String>(), asked)
    }
}
