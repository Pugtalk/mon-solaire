package fr.monsolaire.app

import android.content.Context
import androidx.core.content.edit
import fr.monsolaire.core.CloudConfig
import fr.monsolaire.core.Contract
import fr.monsolaire.core.DeyeConfig
import fr.monsolaire.core.PlugRole
import fr.monsolaire.core.ShellyConfig
import fr.monsolaire.core.SunologyConfig
import fr.monsolaire.core.Tariff
import fr.monsolaire.core.TimeRange
import fr.monsolaire.core.WaterHeater
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class AppSettings(
    val meter: ShellyConfig? = null,
    val plug: ShellyConfig? = null,
    val plugRole: PlugRole = PlugRole.SOLAR,
    val deye: DeyeConfig? = null,
    val sunology: SunologyConfig? = null,
    val cloud: CloudConfig? = null,
    val tariff: Tariff = Tariff(),
    /** Code de cette maison, quand elle est partagée. */
    val shareCode: String? = null,
    val shareName: String = "",
    /** Code reçu de l'autre maison, pour la suivre. */
    val familyCode: String? = null,
    val weeklyNews: Boolean = true,
    /** Cumulus simulé dans le rapport. Aucun appareil n'est commandé. */
    val heater: WaterHeater? = null,
    val demo: Boolean = false,
) {
    val hasMeter get() = meter != null || !cloud?.meterId.isNullOrBlank()
    val hasPlug get() = plug != null || !cloud?.plugId.isNullOrBlank()
    val configured get() = hasMeter || hasPlug || sunology != null || deye != null
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = state

    fun update(change: (AppSettings) -> AppSettings) {
        val s = change(state.value)
        prefs.edit {
            shelly("meter", s.meter)
            shelly("plug", s.plug)
            putString("plugRole", s.plugRole.name)
            putString("deyeHost", s.deye?.host)
            putString("deyeUser", s.deye?.user)
            putString("deyePassword", s.deye?.password)
            putString("sunologyHost", s.sunology?.host)
            putInt("sunologyPort", s.sunology?.port ?: SunologyConfig.DEFAULT_PORT)
            putString("cloudServer", s.cloud?.server)
            putString("cloudKey", s.cloud?.key)
            putString("cloudMeter", s.cloud?.meterId)
            putString("cloudPlug", s.cloud?.plugId)
            // « buyPrice » et « sellPrice » existent depuis la version 1.0 : ne pas les renommer.
            putString("buyPrice", s.tariff.base.toString())
            putString("sellPrice", s.tariff.sell.toString())
            putString("contract", s.tariff.contract.name)
            putString("peakPrice", s.tariff.peak.toString())
            putString("offPeakPrice", s.tariff.offPeak.toString())
            putString("offPeakRanges", s.tariff.offPeakRanges.joinToString(","))
            putString("shareCode", s.shareCode)
            putString("shareName", s.shareName)
            putString("familyCode", s.familyCode)
            putBoolean("weeklyNews", s.weeklyNews)
            putString("heater", s.heater?.let { listOf(it.powerW, it.dailyWh, it.startW, it.stopW).joinToString(";") })
            putBoolean("demo", s.demo)
        }
        state.value = s
    }

    private fun android.content.SharedPreferences.Editor.shelly(key: String, c: ShellyConfig?) {
        putString("${key}Host", c?.host)
        putString("${key}Password", c?.password)
    }

    private fun shelly(key: String) =
        prefs.getString("${key}Host", null)?.let { ShellyConfig(it, prefs.getString("${key}Password", null).orEmpty()) }

    private fun number(key: String, default: Double) = prefs.getString(key, null)?.toDoubleOrNull() ?: default

    private fun load(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            meter = shelly("meter"),
            plug = shelly("plug"),
            plugRole = PlugRole.entries.firstOrNull { it.name == prefs.getString("plugRole", null) } ?: d.plugRole,
            deye = prefs.getString("deyeHost", null)?.let {
                DeyeConfig(it, prefs.getString("deyeUser", null).orEmpty(), prefs.getString("deyePassword", null).orEmpty())
            },
            sunology = prefs.getString("sunologyHost", null)
                ?.let { SunologyConfig(it, prefs.getInt("sunologyPort", SunologyConfig.DEFAULT_PORT)) },
            cloud = prefs.getString("cloudServer", null)?.let {
                CloudConfig(
                    it, prefs.getString("cloudKey", null).orEmpty(),
                    prefs.getString("cloudMeter", null).orEmpty(), prefs.getString("cloudPlug", null).orEmpty(),
                )
            },
            tariff = Tariff(
                contract = Contract.entries.firstOrNull { it.name == prefs.getString("contract", null) } ?: d.tariff.contract,
                base = number("buyPrice", d.tariff.base),
                peak = number("peakPrice", d.tariff.peak),
                offPeak = number("offPeakPrice", d.tariff.offPeak),
                offPeakRanges = prefs.getString("offPeakRanges", null)?.split(',')?.mapNotNull(TimeRange::parse)
                    ?.takeIf { it.isNotEmpty() } ?: d.tariff.offPeakRanges,
                sell = number("sellPrice", d.tariff.sell),
            ),
            shareCode = prefs.getString("shareCode", null),
            shareName = prefs.getString("shareName", null).orEmpty(),
            familyCode = prefs.getString("familyCode", null),
            heater = prefs.getString("heater", null)?.split(';')?.mapNotNull { it.toDoubleOrNull() }?.takeIf { it.size == 4 }
                ?.let { (power, daily, start, stop) -> WaterHeater(power, daily, start, stop) },
            weeklyNews = prefs.getBoolean("weeklyNews", true),
            demo = prefs.getBoolean("demo", false),
        )
    }
}
