package org.openstreetmap.josm.plugins.dl.russiaaddresshelper.api

import com.github.kittinunf.fuel.core.FuelManager
import com.github.kittinunf.fuel.core.Headers
import com.github.kittinunf.fuel.core.Method
import com.github.kittinunf.fuel.core.Request
import org.openstreetmap.josm.data.coor.EastNorth
import org.openstreetmap.josm.data.osm.BBox
import org.openstreetmap.josm.data.projection.Projections
import org.openstreetmap.josm.io.OsmTransferException
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.ClickActionSettingsReader
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.CommonSettingsReader
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.EgrnSettingsReader
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.LayerShiftSettingsReader
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.GeometryHelper
import org.openstreetmap.josm.tools.Logging
import java.net.MalformedURLException
import java.net.URL
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class NspdApi(private val url: String, private val userAgent: String, private val referer: String) {
    fun request(coordinate: EastNorth, layer: NSPDLayer, bbox: BBox?): Request {
        val manager: FuelManager = getFuelManager()

        return manager.request(Method.GET, makeUrl(coordinate, layer, bbox).toString()).header(
            mapOf(
                Headers.ACCEPT to "application/json",
                Headers.CONTENT_TYPE to "application/json",
                Headers.USER_AGENT to userAgent,
                "Referer" to referer
            )
        ).timeoutRead(EgrnSettingsReader.REQUEST_TIMEOUT.get())
    }

    fun searchRequest(url: String, parameters: ArrayList<Pair<String, String>>): Request {
        val manager: FuelManager = getFuelManager()

        return manager.request(Method.GET, insertParameters(url, parameters).toString()).header(
            mapOf(
                Headers.ACCEPT to "application/json",
                Headers.CONTENT_TYPE to "application/json",
                Headers.USER_AGENT to userAgent,
                "Referer" to referer
            )
        ).timeoutRead(EgrnSettingsReader.REQUEST_TIMEOUT.get())
    }

    private fun getFuelManager(): FuelManager {
        val manager: FuelManager
        // Глушим проверку SSL, пока у ППК и/или у JOSM проблемы с сертификатом.
        // https://stackoverflow.com/questions/47460211/kotlin-library-that-can-do-https-connection-without-certificate-verification-li
        if (EgrnSettingsReader.EGRN_DISABLE_SSL_FOR_REQUEST.get()) {
            manager = FuelManager().apply {
                val trustAllCerts = arrayOf<TrustManager>(object : X509TrustManager {
                    override fun getAcceptedIssuers(): Array<X509Certificate>? = null
                    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) = Unit
                })

                socketFactory = SSLContext.getInstance("SSL").apply {
                    init(null, trustAllCerts, SecureRandom())
                }.socketFactory

                hostnameVerifier = HostnameVerifier { _, _ -> true }

            }
        } else {
            manager = FuelManager()
        }
        return manager
    }

    private fun getFullUrl(coordinate: EastNorth, layer: String, boundary: BBox?): String {
        val boundsMargin: Int = EgrnSettingsReader.REQUEST_BOUNDS_MARGIN.get()
        val boundsExtension = ClickActionSettingsReader.EGRN_CLICK_BOUNDS_EXTENSION.get()
        val pixelPerMeter = EgrnSettingsReader.REQUEST_PIXEL_RESOLUTION.get()
        //click actions boundaries
        var minx = coordinate.east() - boundsExtension
        var miny = coordinate.north() - boundsExtension
        var maxx = coordinate.east() + boundsExtension
        var maxy = coordinate.north() + boundsExtension
        //mass request boundaries
        if (boundary != null) {
            val mercator = Projections.getProjectionByCode("EPSG:3857")
            val topLeftEN = getLayerShift(boundary.topLeft.getEastNorth(mercator))
            val bMinx = topLeftEN.east()
            val bMaxy = topLeftEN.north()
            val bottomRightEN = getLayerShift(boundary.bottomRight.getEastNorth(mercator))
            val bMaxx = bottomRightEN.east()
            val bMiny = bottomRightEN.north()
            minx = bMinx - boundsMargin
            miny = bMiny - boundsMargin
            maxy = bMaxy + boundsMargin
            maxx = bMaxx + boundsMargin
        }
        if (CommonSettingsReader.ENABLE_DEBUG_GEOMETRY_CREATION.get()) {
            val coords: ArrayList<ArrayList<Double>> = arrayListOf(
                arrayListOf(minx, miny),
                arrayListOf(minx, maxy),
                arrayListOf(maxx, maxy),
                arrayListOf(maxx, miny)
            )
            GeometryHelper.createDebugObject(coords, coordinate)
        }

        val pixelWidth: Int = ((maxx - minx) * pixelPerMeter).toInt()
        val pixelHeight: Int = ((maxy - miny) * pixelPerMeter).toInt()
        //неверно для случаев когда точка запроса не находится в центре рамки запроса
        //val x: Int = pixelWidth / 2
        //val y: Int = pixelHeight / 2
        val x: Int = ((coordinate.east() - minx) * pixelPerMeter).toInt()
        val y: Int = ((maxy - coordinate.north()) * pixelPerMeter).toInt()
        val url = url.replace("{layer}", layer)
            .replace("{minx}", minx.toString()).replace("{miny}", miny.toString())
            .replace("{maxx}", maxx.toString()).replace("{maxy}", maxy.toString())
            .replace("{width}", pixelWidth.toString()).replace("{height}", pixelHeight.toString())
            .replace("{x}", x.toString()).replace("{y}", y.toString())
        Logging.info("RequestURL $url")
        return url
    }

    private fun makeUrl(coordinate: EastNorth, layer: NSPDLayer, bbox: BBox?): URL {
        return try {
            URL(getFullUrl(getLayerShift(coordinate), layer.layerId.toString(), bbox))
        } catch (e: MalformedURLException) {
            throw OsmTransferException(e)
        }
    }

    private fun insertParameters(url: String, parameters: ArrayList<Pair<String, String>>): URL {
        return try {
            var result = url
            parameters.forEach{ it -> result = result.replace("{${it.first}}",it.second)}
            URL(result)
        } catch (e: MalformedURLException) {
            throw OsmTransferException(e)
        }
    }

    private fun getLayerShift(coordinate: EastNorth): EastNorth {
        return LayerShiftSettingsReader.correctCoordinate(coordinate)
    }

    fun getCurrentSite () :String {
        return if (EgrnSettingsReader.EGRN_DISABLE_SSL_FOR_REQUEST.get()) {
            EgrnSettingsReader.LOCALHOST_PROXY_URL.get()
        } else {
            EgrnSettingsReader.NSPD_SITE_URL.get()
        }
    }
}