package org.openstreetmap.josm.plugins.dl.russiaaddresshelper.models

data class OoptInfoRecord(
    val error: String? = null,
    val name: String? = null,
    val protectionTitle: String? = null,
    val protectClass: String? = null,
    val rawNameByDoc: String? = null,
    val typeBoundaryValue: String? = null,
    val typeZone: String? = null,
    val legalActDocumentName: String? = null,
    val legalActNumber: String? = null,
    val legalActDate: String? = null,
    val legalActIssuer: String? = null,
    val encumbrance: String? = null
)
