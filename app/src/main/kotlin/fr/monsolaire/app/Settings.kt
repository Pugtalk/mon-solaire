package fr.monsolaire.app

import android.content.Context
import androidx.core.content.edit
import fr.monsolaire.core.CloudConfig
import fr.monsolaire.core.PlugRole
import fr.monsolaire.core.ShellyConfig
import fr.monsolaire.core.SunologyConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class AppSettings(
    val meter: ShellyConfig? = null,
    val plug: ShellyConfig? = null,
    val plugRole: PlugRole = PlugRole.SOLAR,
    val sunology: SunologyConfig? = null,
    val cloud: CloudConfig? = null,
    /** €/kWh TTC. Défaut : tarif réglementé option Base, 9 à 15 kVA, au 1er août 2026. */
    val buyPrice: Double = 0.1985,
    /** €/kWh. Zéro tant que le surplus n'est pas vendu. */
    val sellPrice: Double = 0.0,
    val demo: Boolean = false,
) {
    val hasMeter get() = meter != null || !cloud?.meterId.isNullOrBlank()
    val hasPlug get() = plug != null || !cloud?.plugId.isNullOrBlank()
    val configured get() = hasMeter || hasPlug || sunology != null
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
            putString("sunologyHost", s.sunology?.host)
            putInt("sunologyPort", s.sunology?.port ?: SunologyConfig.DEFAULT_PORT)
            putString("cloudServer", s.cloud?.server)
            putString("cloudKey", s.cloud?.key)
            putString("cloudMeter", s.cloud?.meterId)
            putString("cloudPlug", s.cloud?.plugId)
            putString("buyPrice", s.buyPrice.toString())
            putString("sellPrice", s.sellPrice.toString())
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

    private fun load(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            meter = shelly("meter"),
            plug = shelly("plug"),
            plugRole = PlugRole.entries.firstOrNull { it.name == prefs.getString("plugRole", null) } ?: d.plugRole,
            sunology = prefs.getString("sunologyHost", null)
                ?.let { SunologyConfig(it, prefs.getInt("sunologyPort", SunologyConfig.DEFAULT_PORT)) },
            cloud = prefs.getString("cloudServer", null)?.let {
                CloudConfig(
                    it, prefs.getString("cloudKey", null).orEmpty(),
                    prefs.getString("cloudMeter", null).orEmpty(), prefs.getString("cloudPlug", null).orEmpty(),
                )
            },
            buyPrice = prefs.getString("buyPrice", null)?.toDoubleOrNull() ?: d.buyPrice,
            sellPrice = prefs.getString("sellPrice", null)?.toDoubleOrNull() ?: d.sellPrice,
            demo = prefs.getBoolean("demo", false),
        )
    }
}
