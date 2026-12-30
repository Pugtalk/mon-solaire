package fr.monsolaire.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.monsolaire.app.AppSettings
import fr.monsolaire.app.FoundDevice
import fr.monsolaire.app.LiveState
import fr.monsolaire.app.SHELLY_SERVICE
import fr.monsolaire.app.SUNOLOGY_SERVICE
import fr.monsolaire.app.discover
import fr.monsolaire.core.CloudConfig
import fr.monsolaire.core.Contract
import fr.monsolaire.core.DeyeConfig
import fr.monsolaire.core.PlugRole
import fr.monsolaire.core.ShellyClient
import fr.monsolaire.core.ShellyCloud
import fr.monsolaire.core.ShellyConfig
import fr.monsolaire.core.SunologyConfig
import fr.monsolaire.core.Tariff
import fr.monsolaire.core.TimeRange
import fr.monsolaire.core.isNightInFrance

private enum class Edit { METER, PLUG, DEYE, SUNOLOGY, CLOUD, PRICE, HEATER }

@Composable
fun DevicesScreen(
    settings: AppSettings,
    live: LiveState,
    localId: suspend (ShellyConfig?) -> String?,
    update: ((AppSettings) -> AppSettings) -> Unit,
) {
    var edit by remember { mutableStateOf<Edit?>(null) }

    Device("Compteur Shelly Pro 3EM", settings.meter?.host, status(settings.hasMeter, live.grid?.value != null, live.grid?.error, live.grid?.viaCloud), action(settings.meter)) { edit = Edit.METER }
    Device("Prise Shelly extérieure", settings.plug?.host, status(settings.hasPlug, live.plug?.value != null, live.plug?.error, live.plug?.viaCloud), action(settings.plug)) { edit = Edit.PLUG }
    if (settings.hasPlug) Card {
        Title("Que mesure la prise ?")
        RoleRow("Toute ma production solaire", settings.plugRole == PlugRole.SOLAR) { update { it.copy(plugRole = PlugRole.SOLAR) } }
        RoleRow("Un autre appareil", settings.plugRole == PlugRole.APPLIANCE) { update { it.copy(plugRole = PlugRole.APPLIANCE) } }
    }
    Device(
        "Micro-onduleur Deye", settings.deye?.host,
        if (settings.deye == null) "Facultatif : production lue sur le Wi-Fi, si tu n'as pas de prise Shelly"
        else status(true, live.deye?.value != null, live.deye?.error?.let { if (isNightInFrance(live.timeMs)) "Éteint la nuit" else it }, false),
        action(settings.deye),
    ) { edit = Edit.DEYE }
    Device(
        "Accès hors de la maison", settings.cloud?.server,
        if (settings.cloud == null) "Facultatif : suis ton installation partout avec ton compte Shelly" else "Utilisé quand le Wi-Fi de la maison est hors de portée",
        action(settings.cloud),
    ) { edit = Edit.CLOUD }
    Device(
        "Boîtier Sunology STREAM Connect", settings.sunology?.host,
        if (settings.sunology == null) "Facultatif : détail par panneau et batterie"
        else status(true, live.sunology?.connected == true, live.sunology?.error, false),
        action(settings.sunology),
    ) { edit = Edit.SUNOLOGY }
    val hub = live.sunology
    if (hub != null && (hub.solar + hub.batteries).isNotEmpty()) Card {
        Title("Appareils Sunology")
        (hub.solar + hub.batteries).forEach { d ->
            val fresh = d.isFresh(System.currentTimeMillis())
            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(d.name, Modifier.weight(1f))
                Text(
                    if (!fresh) "Sans nouvelles"
                    else listOfNotNull((d.outputW ?: d.panelW ?: d.batteryW)?.let { watts(it).flat() }, d.batteryPct?.let { "${it.toInt()} %" }).joinToString(", "),
                    color = Palette.muted,
                )
            }
        }
    }
    if (edit == Edit.PRICE) PriceForm(settings.tariff, { edit = null }) { t -> update { it.copy(tariff = t) } }
    else Device("Prix de l'électricité", null, describe(settings.tariff), "Modifier") { edit = Edit.PRICE }
    if (edit == Edit.HEATER) HeaterForm(settings.heater, { edit = null }) { h -> update { it.copy(heater = h) } }
    else Device(
        "Simulation du cumulus", null,
        settings.heater?.let { "Résultat dans l'onglet Rapport, pour un cumulus de ${watts(it.powerW).flat()}" }
            ?: "Facultatif : estime le surplus solaire que ton cumulus pourrait absorber",
        action(settings.heater),
    ) { edit = Edit.HEATER }
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Title("Mode démo"); Note("Affiche une installation fictive") }
            Switch(settings.demo, { on -> update { it.copy(demo = on) } }, Modifier.semantics { contentDescription = "Mode démo" })
        }
    }

    val close = { edit = null }
    when (edit) {
        Edit.METER -> ShellyDialog("Compteur Pro 3EM", settings.meter, "3em", close) { c -> update { it.copy(meter = c, demo = false) } }
        Edit.PLUG -> ShellyDialog("Prise extérieure", settings.plug, "plug", close) { c -> update { it.copy(plug = c, demo = false) } }
        Edit.DEYE -> DeyeDialog(settings.deye, close) { c -> update { it.copy(deye = c, demo = false) } }
        Edit.SUNOLOGY -> SunologyDialog(settings.sunology, close) { c -> update { it.copy(sunology = c, demo = false) } }
        Edit.CLOUD -> CloudDialog(settings, localId, close) { c -> update { it.copy(cloud = c, demo = false) } }
        Edit.PRICE, Edit.HEATER, null -> Unit
    }
}

private fun status(configured: Boolean, connected: Boolean, error: String?, viaCloud: Boolean?) = when {
    !configured -> "À ajouter"
    connected && viaCloud == true -> "Connecté par le compte Shelly"
    connected -> "Connecté"
    error != null -> error
    else -> "Connexion en cours"
}

private fun action(current: Any?) = if (current == null) "Ajouter" else "Modifier"

private fun describe(t: Tariff) = when (t.contract) {
    Contract.BASE -> "Tarif fixe : ${price(t.base)} €/kWh"
    Contract.PEAK_OFFPEAK -> "Heures pleines ${price(t.peak)} €, heures creuses ${price(t.offPeak)} €\nHeures creuses : " +
        t.offPeakRanges.joinToString(" et ") { "${TimeRange.clock(it.start)} à ${TimeRange.clock(it.end)}" }
}

internal fun price(v: Double) = "%.4f".format(java.util.Locale.FRANCE, v).trimEnd('0').trimEnd(',')

private fun number(text: String) = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in 0.0..5.0 }

@Composable
private fun Device(name: String, detail: String?, status: String, action: String, onEdit: () -> Unit) = Card(Modifier.clickable(onClick = onEdit)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Title(name)
            Note(status)
            if (detail != null) Note(detail)
        }
        TextButton(onEdit) { Text(action) }
    }
}

@Composable
private fun RoleRow(text: String, on: Boolean, select: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(on, role = Role.RadioButton, onClick = select).padding(vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
) {
    RadioButton(on, null)
    Text(text)
}

@Composable
private fun Field(label: String, value: String, change: (String) -> Unit, secret: Boolean = false, keyboard: KeyboardType = KeyboardType.Uri) = OutlinedTextField(
    value, change, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(label) }, singleLine = true,
    visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else keyboard, autoCorrectEnabled = false),
)

@Composable
private fun Form(title: String, valid: Boolean, close: () -> Unit, save: () -> Unit, remove: (() -> Unit)?, content: @Composable () -> Unit) = AlertDialog(
    onDismissRequest = close,
    title = { Text(title) },
    text = { Column(Modifier.verticalScroll(rememberScrollState())) { content() } },
    confirmButton = { TextButton({ save(); close() }, enabled = valid) { Text("Enregistrer") } },
    dismissButton = {
        Row {
            if (remove != null) TextButton({ remove(); close() }) { Text("Retirer") }
            TextButton(close) { Text("Annuler") }
        }
    },
)

/** Appareils trouvés sur le Wi-Fi ; un toucher remplit le formulaire. */
@Composable
private fun Found(service: String, filter: (FoundDevice) -> Boolean, pick: (FoundDevice) -> Unit) {
    val context = LocalContext.current
    val found = remember { mutableStateListOf<FoundDevice>() }
    LaunchedEffect(service) { discover(context, service).collect { d -> if (filter(d) && found.none { it.host == d.host }) found += d } }
    if (found.isEmpty()) Note("Recherche sur le Wi-Fi en cours. Tu peux aussi saisir l'adresse IP, visible dans l'appli de l'appareil.")
    found.forEach { d ->
        Column(Modifier.fillMaxWidth().clickable { pick(d) }.padding(vertical = 8.dp)) {
            Text(d.name, fontSize = 15.sp)
            Note("${d.host} · toucher pour choisir")
        }
    }
}

@Composable
private fun ShellyDialog(title: String, old: ShellyConfig?, hint: String, close: () -> Unit, save: (ShellyConfig?) -> Unit) {
    var host by remember { mutableStateOf(old?.host.orEmpty()) }
    var password by remember { mutableStateOf(old?.password.orEmpty()) }
    Form(title, ShellyClient.parseHost(host) != null, close, { save(ShellyConfig(host.trim(), password)) }, old?.let { { save(null) } }) {
        // Un Shelly renommé peut ne plus contenir son modèle : dans le doute, on le montre.
        Found(SHELLY_SERVICE, { d -> d.name.contains(hint, true) || !d.name.startsWith("shelly", true) || (hint == "plug" && d.name.contains("outdoor", true)) }) { host = it.host }
        Field("Adresse IP", host, { host = it })
        Field("Mot de passe Shelly, si tu en as mis un", password, { password = it }, secret = true)
    }
}

@Composable
private fun DeyeDialog(old: DeyeConfig?, close: () -> Unit, save: (DeyeConfig?) -> Unit) {
    var host by remember { mutableStateOf(old?.host.orEmpty()) }
    var user by remember { mutableStateOf(old?.user ?: "admin") }
    var password by remember { mutableStateOf(old?.password ?: "admin") }
    Form("Micro-onduleur Deye", ShellyClient.parseHost(host) != null, close, { save(DeyeConfig(host.trim(), user.trim(), password)) }, old?.let { { save(null) } }) {
        Note("Son adresse IP est dans la liste des appareils de ta box. L'onduleur actualise sa production toutes les 5 minutes environ.")
        Field("Adresse IP", host, { host = it })
        Field("Identifiant", user, { user = it })
        Field("Mot de passe", password, { password = it }, secret = true)
    }
}

@Composable
private fun SunologyDialog(old: SunologyConfig?, close: () -> Unit, save: (SunologyConfig?) -> Unit) {
    var host by remember { mutableStateOf(old?.host.orEmpty()) }
    var port by remember { mutableStateOf("${old?.port ?: SunologyConfig.DEFAULT_PORT}") }
    val p = port.trim().toIntOrNull()?.takeIf { it in 1..65535 }
    Form("STREAM Connect", ShellyClient.parseHost(host) != null && p != null, close, { save(SunologyConfig(host.trim(), p!!)) }, old?.let { { save(null) } }) {
        Found(SUNOLOGY_SERVICE, { true }) { host = it.host; port = "${it.port}" }
        Field("Adresse IP", host, { host = it })
        Field("Port", port, { port = it }, keyboard = KeyboardType.Number)
    }
}

@Composable
private fun CloudDialog(s: AppSettings, localId: suspend (ShellyConfig?) -> String?, close: () -> Unit, save: (CloudConfig?) -> Unit) {
    var server by remember { mutableStateOf(s.cloud?.server.orEmpty()) }
    var key by remember { mutableStateOf(s.cloud?.key.orEmpty()) }
    var meter by remember { mutableStateOf(s.cloud?.meterId.orEmpty()) }
    var plug by remember { mutableStateOf(s.cloud?.plugId.orEmpty()) }
    LaunchedEffect(Unit) {
        if (meter.isBlank()) localId(s.meter)?.let { if (meter.isBlank()) meter = it }
        if (plug.isBlank()) localId(s.plug)?.let { if (plug.isBlank()) plug = it }
    }
    val valid = ShellyCloud.parseServer(server) != null && key.isNotBlank() && (meter.isNotBlank() || plug.isNotBlank())
    Form("Compte Shelly", valid, close, { save(CloudConfig(server.trim(), key.trim(), meter.trim(), plug.trim())) }, s.cloud?.let { { save(null) } }) {
        Note("Dans l'appli Shelly : paramètres utilisateur, puis « Clé d'autorisation cloud ». Tu y trouves le serveur et la clé. Elle reste dans ce téléphone et n'est envoyée qu'à Shelly.")
        Field("Serveur", server, { server = it })
        Field("Clé", key, { key = it }, secret = true)
        Field("Identifiant du Pro 3EM", meter, { meter = it })
        Field("Identifiant de la prise", plug, { plug = it })
        Note("Les identifiants se remplissent seuls si les appareils sont joignables sur le Wi-Fi.", Modifier.padding(top = 8.dp))
    }
}

@Composable
private fun PriceForm(old: Tariff, close: () -> Unit, save: (Tariff) -> Unit) {
    var contract by remember { mutableStateOf(old.contract) }
    var base by remember { mutableStateOf(price(old.base)) }
    var peak by remember { mutableStateOf(price(old.peak)) }
    var offPeak by remember { mutableStateOf(price(old.offPeak)) }
    var sell by remember { mutableStateOf(price(old.sell)) }
    fun clock(i: Int, end: Boolean) = old.offPeakRanges.getOrNull(i)?.let { TimeRange.clock(if (end) it.end else it.start) }.orEmpty()
    var start1 by remember { mutableStateOf(clock(0, false)) }
    var end1 by remember { mutableStateOf(clock(0, true)) }
    var start2 by remember { mutableStateOf(clock(1, false)) }
    var end2 by remember { mutableStateOf(clock(1, true)) }

    val first = TimeRange.parse("$start1-$end1")
    val noSecond = start2.isBlank() && end2.isBlank()
    val second = TimeRange.parse("$start2-$end2")
    val s = number(sell)
    val result = when {
        s == null -> null
        contract == Contract.BASE -> number(base)?.let { old.copy(contract = contract, base = it, sell = s) }
        first == null || (second == null && !noSecond) -> null
        else -> number(peak)?.let { p -> number(offPeak)?.let { o ->
            old.copy(contract = contract, peak = p, offPeak = o, offPeakRanges = listOfNotNull(first, second), sell = s)
        } }
    }
    // Trop de champs pour une boîte de dialogue : le formulaire remplace la carte.
    Card {
        Title("Prix de l'électricité")
        RoleRow("Tarif fixe, le même prix toute la journée", contract == Contract.BASE) { contract = Contract.BASE }
        RoleRow("Heures pleines et heures creuses", contract == Contract.PEAK_OFFPEAK) { contract = Contract.PEAK_OFFPEAK }
        if (contract == Contract.BASE) {
            Field("Achat, € par kWh", base, { base = it }, keyboard = KeyboardType.Decimal)
        } else {
            Note("Prix TTC du Tarif Bleu 12 kVA au 1er août 2026. Change-les ici quand le tarif évolue.")
            Field("Heures pleines, € par kWh", peak, { peak = it }, keyboard = KeyboardType.Decimal)
            Field("Heures creuses, € par kWh", offPeak, { offPeak = it }, keyboard = KeyboardType.Decimal)
            Note("Horaires des heures creuses, écrits sur ta facture. Exemple : 02:26 à 07:26.", Modifier.padding(top = 12.dp))
            Range(start1, { start1 = it }, end1, { end1 = it })
            Note("Deuxième plage, si tu en as une", Modifier.padding(top = 12.dp))
            Range(start2, { start2 = it }, end2, { end2 = it })
        }
        Field("Revente du surplus, € par kWh", sell, { sell = it }, keyboard = KeyboardType.Decimal)
        Note("Ces prix s'appliquent aussi aux jours déjà enregistrés.", Modifier.padding(top = 8.dp))
        Row(Modifier.align(Alignment.End)) {
            TextButton(close) { Text("Annuler") }
            TextButton({ save(result!!); close() }, enabled = result != null) { Text("Enregistrer") }
        }
    }
}

@Composable
private fun Range(start: String, onStart: (String) -> Unit, end: String, onEnd: (String) -> Unit) =
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f)) { Field("De", start, onStart, keyboard = KeyboardType.Text) }
        Column(Modifier.weight(1f)) { Field("À", end, onEnd, keyboard = KeyboardType.Text) }
    }
