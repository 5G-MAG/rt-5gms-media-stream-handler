package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.telephony.CellIdentityGsm
import android.telephony.CellIdentityLte
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import com.fivegmag.a5gmscommonlibrary.eventbus.CellInfoUpdatedEvent
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.UserLocations
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * The UE location of a QoE report: the cells that served the UE during the period that the report covers, as the element Locations of the
 * supplemental event exposure reporting fields of the QoE report (UserLocationsType of TS 26.247 clause 10.6.2). A cell is written as the codes
 * of its global identification separated by hyphens, as the documentation of the schema says: the Mobile Country Code (2 or 3 digits), the Mobile
 * Network Code (exactly 3 digits) and the cell identity in hexadecimal digits (4 for the Location Area Code and the Cell Identification of a
 * CGI, 7 for the E-UTRAN Cell Identity, 9 for the NR Cell Identity). The Network Identifier that the documentation allows after the NR or
 * E-UTRAN cell identity is not known to the platform and is left out.
 */
class ServingCellLocations {
    private enum class Kind { CGI, ECGI, NCGI }
    private data class Cell(val kind: Kind, val code: String)

    // the serving cells of the latest cell information, and the cells of the period since the last report in the order of their first appearance
    private var current: List<Cell> = emptyList()
    private val period = LinkedHashSet<Cell>()

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onCellInfoUpdated(event: CellInfoUpdatedEvent) {
        val serving = event.cellInfoList
            .filter { it.isRegistered && (it.cellConnectionStatus == CellInfo.CONNECTION_PRIMARY_SERVING || it.cellConnectionStatus == CellInfo.CONNECTION_SECONDARY_SERVING) }
            .mapNotNull { cellOf(it) }
        // no serving cell is no news about where the UE is
        if (serving.isEmpty()) return
        current = serving
        period.addAll(serving)
    }

    /** The cells of the period, null when none is known */
    fun locations(): UserLocations? {
        if (period.isEmpty()) return null
        fun codes(kind: Kind): ArrayList<String>? = period.filter { it.kind == kind }.map { it.code }.takeIf { it.isNotEmpty() }?.let { ArrayList(it) }
        return UserLocations(cgi = codes(Kind.CGI), ecgi = codes(Kind.ECGI), ncgi = codes(Kind.NCGI))
    }

    /** A report was made: the next period starts with the cells where the UE is now */
    fun startNewPeriod() {
        period.clear()
        period.addAll(current)
    }

    fun reset() {
        current = emptyList()
        period.clear()
    }

    private fun cellOf(cellInfo: CellInfo): Cell? = try {
        when (cellInfo) {
            is CellInfoNr -> (cellInfo.cellIdentity as CellIdentityNr).let { identity ->
                val nci = identity.nci
                if (nci == CellInfo.UNAVAILABLE_LONG) null
                else code(identity.mccString, identity.mncString, hex(nci, 9))?.let { Cell(Kind.NCGI, it) }
            }
            is CellInfoLte -> (cellInfo.cellIdentity as CellIdentityLte).let { identity ->
                val eci = identity.ci
                if (eci == CellInfo.UNAVAILABLE) null
                else code(identity.mccString, identity.mncString, hex(eci.toLong(), 7))?.let { Cell(Kind.ECGI, it) }
            }
            is CellInfoGsm -> (cellInfo.cellIdentity as CellIdentityGsm).let { identity ->
                val lac = identity.lac
                val cid = identity.cid
                if (lac == CellInfo.UNAVAILABLE || cid == CellInfo.UNAVAILABLE) null
                else code(identity.mccString, identity.mncString, hex(lac.toLong(), 4) + "-" + hex(cid.toLong(), 4))?.let { Cell(Kind.CGI, it) }
            }
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    private fun hex(value: Long, digits: Int): String = java.lang.Long.toHexString(value).uppercase().padStart(digits, '0')

    private fun code(mcc: String?, mnc: String?, identity: String): String? {
        if (mcc.isNullOrEmpty() || mnc.isNullOrEmpty()) return null
        return "$mcc-${mnc.padStart(3, '0')}-$identity"
    }
}
