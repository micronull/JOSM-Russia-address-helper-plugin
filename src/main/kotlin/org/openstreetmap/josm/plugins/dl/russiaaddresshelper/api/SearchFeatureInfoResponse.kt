package org.openstreetmap.josm.plugins.dl.russiaaddresshelper.api

@kotlinx.serialization.Serializable
data class SearchFeatureInfoResponse(val data: GetFeatureInfoResponse, val meta: List<NSPDMeta>) {

}