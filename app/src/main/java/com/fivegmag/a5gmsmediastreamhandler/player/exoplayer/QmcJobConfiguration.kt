package com.fivegmag.a5gmsmediastreamhandler.player.exoplayer

import android.util.Xml
import com.fivegmag.a5gmscommonlibrary.helpers.MetricReportingSchemes
import com.fivegmag.a5gmscommonlibrary.helpers.VrMetrics
import com.fivegmag.a5gmscommonlibrary.qoeMetricsReporting.QoeMetricsRequest
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

/**
 * The configuration of a metrics collection job in the format of clause L.2 of TS 26.247 V19.1.0: the Media Session Handler gives it in the request for the
 * job (QoeMetricsRequest.jobConfiguration) for a metrics reporting configuration that the RAN delivered. Only the attribute metrics is used for the job
 * (TS 26.510 V19.2.0 clause 5.6.3: "The format of the configuration shall be according to clause L.2 of [8], but only the metrics attribute in the
 * configuration shall be used for this purpose."). Implementation choice (the text gives no rule for a document that cannot be used): the request stays as
 * it is, with the metrics that it lists.
 */
object QmcJobConfiguration {
    /** The namespace of the schema of clause L.2 */
    const val NAMESPACE = "urn:3GPP:ns:PSS:DASH:QMC14"

    /**
     * The request with the metrics of the job configuration, or the request itself without a job configuration that can be used. The other attributes of the
     * document (samplePercentage, reportingInterval and the rest) are not used for the job.
     */
    fun effective(request: QoeMetricsRequest): QoeMetricsRequest {
        val metrics = metricsOf(request.jobConfiguration) ?: return request
        return request.copy(metrics = ArrayList(metrics))
    }

    /**
     * The metrics of the attribute metrics as the identifiers of the vocabularies of TS 26.512 annex E (a key of TS 26.118 clause 9.3 is of the virtual reality
     * vocabulary, the others are of QM10), in the order of the attribute; the parameters of a key (BufferLevel(1000)) are not part of the identifier.
     * null for a document that is not a QmcConfiguration of the namespace, that has a document type declaration (nothing is resolved) or whose attribute
     * metrics is missing or empty.
     */
    fun metricsOf(document: String?): List<String>? {
        if (document.isNullOrBlank()) return null
        return try {
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            parser.setInput(StringReader(document))
            var event = parser.nextToken()
            while (event != XmlPullParser.START_TAG) {
                if (event == XmlPullParser.DOCDECL || event == XmlPullParser.END_DOCUMENT) return null
                event = parser.nextToken()
            }
            if (parser.name != "QmcConfiguration" || parser.namespace != NAMESPACE) return null
            val attribute = parser.getAttributeValue(null, "metrics") ?: return null
            attribute.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map {
                val key = it.substringBefore('(')
                if (key in VrMetrics.KEYS) "${VrMetrics.NAMESPACE}#$key" else "${MetricReportingSchemes.THREE_GPP_DASH_METRIC_REPORTING}#$key"
            }.takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }
}
