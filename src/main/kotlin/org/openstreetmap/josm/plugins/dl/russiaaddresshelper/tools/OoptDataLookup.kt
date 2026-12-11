package org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools

import com.github.kittinunf.fuel.jackson.jacksonDeserializerOf
import com.github.kittinunf.result.failure
import com.github.kittinunf.result.success
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.RussiaAddressHelperPlugin
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.api.SearchFeatureInfoResponse
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.models.OoptInfoRecord
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.EgrnSettingsReader.Companion.NSPD_SEARCH_FEATURE_REQUEST_URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.regex.Pattern

val OOPT_CATEGORIES : Set<Int> = setOf(36948)
val QUOTED_NAME: Pattern = Pattern.compile("[«\"“](.+?)[»\"”]")
val MOST_DOWN_QUOTED = Regex("\"([^\"]*)\"(?:(?=[^\"]*\")([^\"]*)\")?")
val MOST_DOWN_QUOTED2 = Regex(
    """
    (?:
      "[^"«»]*"(?<i1>[^"«»]*)""?
     |"[^"«»]*«(?<i2>[^"«»]*)»"?
     |«[^"«»]*"(?<i3>[^"«»]*)"»?
     |«[^"«»]*«(?<i4>[^"«»]*)»»?
     |"(?<s1>[^"«»]*)"
     |«(?<s2>[^"«»]*)»
    )
    """.trimIndent(),
    RegexOption.COMMENTS
)

val PRIORITY_SUFFIX = setOf ("регионального значения", "федерального значения","областного значения")
val REMOVABLE_DESCRIPTION_PARTS = setOf ("государственный", "природный","ландшафтный", "оопт")

class OoptDataLookup {
    companion object {
        fun searchOoptData(query: String): OoptInfoRecord {
            if (query.isBlank()) return OoptInfoRecord("Query is blank")
            if (RussiaAddressHelperPlugin.ooptSearchCache.containsKey(query)) {
                return RussiaAddressHelperPlugin.ooptSearchCache[query]!!
            }
            val client = RussiaAddressHelperPlugin.getNSPDClient()
            val (_, searchResponse, searchResult) = client
                .searchRequest(
                    NSPD_SEARCH_FEATURE_REQUEST_URL.get(),
                    arrayListOf(
                        "site" to client.getCurrentSite(),
                        "query" to URLEncoder.encode(query, StandardCharsets.UTF_8)
                    )
                )
                .responseObject<SearchFeatureInfoResponse>(jacksonDeserializerOf())
            var ooptInfo = OoptInfoRecord()
            if (searchResponse.statusCode == 200) {
                searchResult.success { searchFeatureInfoResponse ->
                    ooptInfo = parseOoptData(searchFeatureInfoResponse)
                    RussiaAddressHelperPlugin.ooptSearchCache[query] = ooptInfo
                }
            } else {
                searchResult.failure {
                    ooptInfo = OoptInfoRecord("${searchResponse.responseMessage} ${searchResponse.statusCode}")
                }
            }

            return ooptInfo
        }

        private fun deepestQuoted2(s: String): String? {
            val m = MOST_DOWN_QUOTED2.find(s) ?: return null
            for (name in listOf("i1", "i2", "i3", "i4", "s1", "s2")) {
                m.groups[name]?.value?.let { return it }
            }
            return null
        }

        private val KNOWN_TYPES = listOf(
            "государственный природный заповедник",
            "государственный природный заказник",
            "национальный парк",
            "природный заповедник",
            "природный заказник",
            "природный парк",
            "памятник природы",
            "дендрологический парк",
            "ботанический сад"
        )

        private fun findType(source: String): String? {
            return KNOWN_TYPES
                .filter { source.contains(it, ignoreCase = true) }
                .maxByOrNull { it.length }
        }

        private fun chooseTitle(structured: String?, fromSource: String?): String? {
            val structuredTitle = structured?.trim()
            if (fromSource != null && (structuredTitle.isNullOrBlank()
                        || structuredTitle.contains("особо охраняем", ignoreCase = true))
            ) {
                return fromSource
            }
            return structuredTitle ?: fromSource
        }

        private fun extractName(source: String, sourceType: String?, title: String?): String? {
            var value: String = deepestQuoted2(source)?.trim().orEmpty()
            if (value.isBlank()) {
                value = source
                KNOWN_TYPES.sortedByDescending { it.length }.forEach {
                    value = value.replace(it, "", ignoreCase = true)
                }
                if (sourceType != null) {
                    value = value.replace(sourceType, "", ignoreCase = true)
                }
                if (title != null) {
                    value = value.replace(title, "", ignoreCase = true)
                }
                value = value.replace(
                    Regex("^\\s*(оопт|особо охраняемая природная территория)[\\s:;,.-]*", RegexOption.IGNORE_CASE),
                    ""
                )
                value = value.replace("(", "").replace(")", "")
                PRIORITY_SUFFIX.forEach { value = value.replace(it, "", ignoreCase = true) }
                REMOVABLE_DESCRIPTION_PARTS.forEach { value = value.replace(it, "", ignoreCase = true) }
            }
            val result = value
                .replace(Regex("\\s*\\((парк|заказник|памятник природы|оопт)\\)\\s*$", RegexOption.IGNORE_CASE), "")
                .replace(Regex("[\\s,;:-]+$"), "")
                .trim()
            if (result.isBlank() || result.equals(title, ignoreCase = true)
                || result.equals("оопт", ignoreCase = true)
            ) {
                return null
            }
            return result
        }

        private fun normalizeTitle(value: String?): String? {
            var title = value?.trim() ?: return null
            title = title.replace(Regex("[\\s,;:-]+$"), "").trim()
            title = title
                .replace("государственном", "государственный")
                .replace("биологическом", "биологический")
                .replace("комплексном", "комплексный")
                .replace("ландшафтном", "ландшафтный")
                .replace("природном", "природный")
                .replace("заказнике", "заказник")
            if (title.isNotEmpty()) {
                title = title[0].lowercaseChar().toString() + title.substring(1)
            }
            return title.takeIf { it.isNotBlank() }
        }

        private fun protectClassFor(title: String): String? {
            val lower = title.lowercase()
            return when {
                lower.contains("памятник природы") -> "3"
                lower.contains("национальный парк") -> "2"
                lower.contains("заповедник") -> "1"
                lower.contains("заказник") -> "4"
                lower.contains("природный парк") -> "5"
                lower.contains("охраняемый природный ландшафт") -> "5"
                else -> null
            }
        }

        private fun parseOoptData(response: SearchFeatureInfoResponse): OoptInfoRecord {
            val features = response.data.features
            if (features.isEmpty()) return OoptInfoRecord("features are empty")
            val ooptFeatures = features.filter { f -> OOPT_CATEGORIES.contains(f.properties?.category) }
            if (ooptFeatures.isEmpty()) return OoptInfoRecord("no oopt features found")
            if (ooptFeatures.size > 1) return OoptInfoRecord("more than one (${features.size}) features found for query")
            val ooptData = ooptFeatures.first()
            val options = ooptData.properties?.options ?: return OoptInfoRecord("oopt feature nas no options fields")
            if (options.nameByDoc.isNullOrBlank()) {
                return OoptInfoRecord("oopt data doesnt have name_by_doc")
            } else {
                val rawNameByDoc = options.nameByDoc
                val legalActNumber = options.legalActDocumentNumber?.trim()
                val legalActDate = options.legalActDocumentDate?.trim()
                val legalActDocumentName = options.legalActDocumentName?.trim()
                val legalActDocumentIssuer = options.legalActDocumentIssuer?.trim()
                val encumbrances = null // options.contentRestrictEncumbrances?.trim()
                val typeBoundaryValue = options.typeBoundaryValue?.trim()
                val typeZone = options.typeZone?.trim()

                val fromSource = findType(rawNameByDoc)
                val structured = listOfNotNull(typeBoundaryValue, typeZone)
                    .firstOrNull { it.isNotBlank() }
                var title: String? = chooseTitle(structured, fromSource)
                val name: String? = extractName(rawNameByDoc, fromSource, title)
                title = normalizeTitle(title)
                val protectClass = protectClassFor(title ?: rawNameByDoc)

                return OoptInfoRecord(
                    null,
                    name,
                    title,
                    protectClass,
                    rawNameByDoc,
                    typeBoundaryValue,
                    typeZone,
                    legalActDocumentName,
                    legalActNumber,
                    legalActDate,
                    legalActDocumentIssuer,
                    encumbrances
                )
            }

        }
    }
}
