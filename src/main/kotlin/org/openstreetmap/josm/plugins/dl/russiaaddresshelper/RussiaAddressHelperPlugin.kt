package org.openstreetmap.josm.plugins.dl.russiaaddresshelper

import org.openstreetmap.josm.actions.UploadAction
import org.openstreetmap.josm.command.Command
import org.openstreetmap.josm.data.UndoRedoHandler
import org.openstreetmap.josm.data.Version
import org.openstreetmap.josm.data.osm.OsmDataManager
import org.openstreetmap.josm.data.osm.OsmPrimitive
import org.openstreetmap.josm.data.validation.OsmValidator
import org.openstreetmap.josm.data.validation.ValidationTask
import org.openstreetmap.josm.gui.MainApplication
import org.openstreetmap.josm.gui.MapFrame
import org.openstreetmap.josm.gui.preferences.PreferenceSetting
import org.openstreetmap.josm.plugins.Plugin
import org.openstreetmap.josm.plugins.PluginInformation
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.actions.AddNSPDLayersAction
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.actions.ClickAction
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.actions.SelectAction
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.api.NspdApi
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.models.OoptInfoRecord
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.parsers.ParsedAddress
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.PluginSetting
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.settings.io.EgrnSettingsReader
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.AddressRegistryCache
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.tools.LayerShiftCorrector
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.uploadhooks.EGRNCleanPluginCache
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.uploadhooks.EGRNUploadTagFilter
import org.openstreetmap.josm.plugins.dl.russiaaddresshelper.validation.*
import org.openstreetmap.josm.tools.I18n
import org.openstreetmap.josm.tools.ImageProvider
import org.openstreetmap.josm.tools.Logging
import java.util.concurrent.ConcurrentHashMap
import javax.swing.JMenu
import javax.swing.SwingUtilities

class RussiaAddressHelperPlugin(info: PluginInformation) : Plugin(info) {
    init {
        menuInit(MainApplication.getMenu().dataMenu)

        versionInfo = info.version

        cache.initListener()
        addressRegistry.initListener()
        layerShiftCorrector.initListener()
    }

    companion object {

        val ACTION_NAME = I18n.tr("Russia address helper")!!
        val ICON_NAME = "icon.svg"

        lateinit var versionInfo: String

        val cache: ValidatorCache = ValidatorCache()
        val addressRegistry: AddressRegistryCache = AddressRegistryCache()
        val ooptSearchCache : ConcurrentHashMap<String, OoptInfoRecord> = ConcurrentHashMap()
        val layerShiftCorrector: LayerShiftCorrector = LayerShiftCorrector()

        val egrnUploadTagFilterHook: EGRNUploadTagFilter = EGRNUploadTagFilter()
        val cleanPluginCacheHook: EGRNCleanPluginCache = EGRNCleanPluginCache()

        var totalRequestsPerSession = 0L
        var totalSuccessRequestsPerSession = 0L
        var cacheHitsPerSession = 0L

        val selectAction: SelectAction = SelectAction()
        val clickAction: ClickAction = ClickAction()
        val addLayersAction: AddNSPDLayersAction = AddNSPDLayersAction()

        fun getNSPDClient(): NspdApi {
            val userAgent = String.format(
                EgrnSettingsReader.EGRN_REQUEST_USER_AGENT.get(),
                Version.getInstance().versionString,
                versionInfo
            )

            return NspdApi(
                EgrnSettingsReader.NSPD_GET_FEATURE_REQUEST_URL.get(),
                userAgent,
                EgrnSettingsReader.NSPD_SITE_URL.get()
            )
        }



        /**
         * Откладывает обработку ошибки валидатора до завершения текущего обновления данных.
         *
         * JOSM при автоисправлении держит DataSet.beginUpdate() (write-lock) на EDT, пока
         * вызывает fixError в рабочем потоке. Пока блокировка удерживается, перерисовка карты
         * в EDT ждёт расчёт стилей в других потоках, а те ждут read-lock. Любой invokeAndWait
         * из рабочего потока в этот момент приводит к взаимной блокировке.
         *
         * Поэтому диалог и повторный запрос выполняются после того, как write-lock освобождён.
         */
        fun runFixAfterDatasetUpdate(action: () -> Command?) {
            MainApplication.worker.submit {
                try {
                    val dataSet = OsmDataManager.getInstance().editDataSet
                    if (dataSet != null) {
                        // Ждём, пока FixTask завершит beginUpdate()/endUpdate().
                        val readLock = dataSet.readLock
                        readLock.lock()
                        readLock.unlock()
                    }
                    SwingUtilities.invokeLater {
                        try {
                            action()?.let { UndoRedoHandler.getInstance().add(it) }
                        } catch (t: Throwable) {
                            Logging.error(t)
                        }
                    }
                } catch (t: Throwable) {
                    Logging.error(t)
                }
            }
        }

        fun runEgrnValidation(selection: Collection<OsmPrimitive?>) {
            val map = MainApplication.getMap()
            if (map == null || !map.isVisible) return

            OsmValidator.initializeTests()

            //лучше бы фильтровать более надежным методом, но я его не придумал, код теста Test не возвращает.
            //возможно надо унаследовать его
            val egrnTests = OsmValidator.getEnabledTests(false)
                .filter { test -> test.name.contains("ЕГРН") || test.name.contains("EGRN") }
            if (egrnTests.isEmpty()) return

            MainApplication.worker.submit(ValidationTask(egrnTests, selection, null))
        }

        fun cleanFromDoublesUsingCache(primitives: MutableList<OsmPrimitive>): Set<OsmPrimitive> {
            val needToAssignAddressPrimitives = primitives.filter {
                cache.contains(it)
                        && cache[it]?.addressInfo?.getPreferredAddress() != null
                        && !it.hasKey("addr:housenumber")
            }

            val doubleAddressPrimitives: MutableSet<OsmPrimitive> = mutableSetOf()

            needToAssignAddressPrimitives.forEach { primitive ->
                val doublesForAddress = addressRegistry.getDoubles(primitive, getPrimitivePreparedTags(primitive))
                if (doublesForAddress.isNotEmpty()) {
                    //уже есть дубль в данных ОСМ
                    primitives.remove(primitive)
                    doubleAddressPrimitives.addAll(doublesForAddress)
                }
            }
            cache.markProcessed(doubleAddressPrimitives, EGRNTestCode.EGRN_ADDRESS_DOUBLE_FOUND)
            return doubleAddressPrimitives
        }

        private fun getPrimitivePreparedTags(primitive: OsmPrimitive): Map<String, String> {
            return cache[primitive]?.addressInfo?.getPreferredAddress()?.getOsmAddress()?.getBaseAddressTags()
                ?: mutableMapOf()
        }

        fun findDoubledAddressesWithCache(
            addresses: MutableList<ParsedAddress>,
            primitive: OsmPrimitive
        ): Set<ParsedAddress> {
            //получает на вход мутабельный список адресов, которым хотим проверить на дубликаты среди данных ОСМ.
            //удаляем из него все примитивы, для которых есть дубликат предпочитаемого адреса в ОСМ
            //возвращаем список дублей
            val doubleAddresses: MutableSet<ParsedAddress> = mutableSetOf()
            addresses.forEach {
                if (addressRegistry.getDoubles(primitive, it.getOsmAddress().getBaseAddressTags()).isNotEmpty()) {
                    doubleAddresses.add(it)
                }
            }
            return doubleAddresses
        }

        private fun isPlaceAddress(primitive: OsmPrimitive): Boolean {
            val prefAddress = cache.get(primitive)?.addressInfo?.getPreferredAddress() ?: return false
            return if (prefAddress.isMatchedByStreet()) {
                false
            } else prefAddress.isMatchedByPlace()
        }

        private fun getOsmInlineAddress(p: OsmPrimitive): String {
            return if (p.hasKey("addr:street")) {
                "${p["addr:street"]}, ${p["addr:housenumber"]}"
            } else {
                "${p["addr:place"]}, ${p["addr:housenumber"]}"
            }
        }
    }

    override fun getPreferenceSetting(): PreferenceSetting {
        return PluginSetting()
    }

    override fun mapFrameInitialized(oldFrame: MapFrame?, newFrame: MapFrame?) {
        //this callback fired also everytime last layer is removed, cannot run layer listeners init here
        OsmValidator.addTest(EGRNEmptyResponseTest::class.java)
        OsmValidator.addTest(EGRNFuzzyStreetMatchingTest::class.java)
        OsmValidator.addTest(EGRNInitialsStreetMatchingTest::class.java)
        OsmValidator.addTest(EGRNMultipleValidAddressTest::class.java)
        OsmValidator.addTest(EGRNStreetNotFoundTest::class.java)
        OsmValidator.addTest(EGRNAddressAddedTest::class.java)
        OsmValidator.addTest(EGRNCantParseAddressTest::class.java)
        OsmValidator.addTest(EGRNFlatsInAddressTest::class.java)
        OsmValidator.addTest(EGRNPlaceNotFoundTest::class.java)
        OsmValidator.addTest(EGRNFuzzyOrInitialsPlaceMatchTest::class.java)
        OsmValidator.addTest(EGRNDuplicateAddressesTest::class.java)
        OsmValidator.addTest(EGRNPlaceTooFarTest::class.java)
        OsmValidator.addTest(EGRNStreetTooFarTest::class.java)
        OsmValidator.addTest(EGRNConflictedDataTest::class.java)

        UploadAction.registerUploadHook(cleanPluginCacheHook, true)
        UploadAction.registerUploadHook(egrnUploadTagFilterHook, true)

    }

    private fun menuInit(menu: JMenu) {
        menu.isVisible = true

        if (menu.itemCount > 0) {
            menu.addSeparator()
        }

        val subMenu = JMenu(ACTION_NAME)
        subMenu.icon =
            ImageProvider(ICON_NAME).resource.getPaddedIcon(ImageProvider.ImageSizes.SMALLICON.imageDimension)

        subMenu.add(selectAction)
        subMenu.add(clickAction)
        subMenu.add(addLayersAction)

        menu.add(subMenu)
    }
}