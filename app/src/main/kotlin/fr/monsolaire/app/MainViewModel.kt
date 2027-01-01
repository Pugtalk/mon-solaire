package fr.monsolaire.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import fr.monsolaire.core.DayEnergy
import fr.monsolaire.core.DeviceException
import fr.monsolaire.core.ShellyClient
import fr.monsolaire.core.ShellyCloud
import fr.monsolaire.core.ShellyConfig
import java.time.LocalDate
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val solar = app as SolarApp
    private val repository = solar.repository
    val settings: StateFlow<AppSettings> = solar.settings.settings

    /** Message ponctuel affiché en bas d'écran. */
    val message = MutableStateFlow<String?>(null)

    private val updater = solar.updater
    val update: StateFlow<UpdateState> = updater.state

    init {
        // Une seule vérification discrète par ouverture de l'application.
        viewModelScope.launch { updater.check(quiet = true) }
    }

    fun checkUpdate() { viewModelScope.launch { updater.check() } }

    fun downloadUpdate(release: Release) { viewModelScope.launch { updater.download(release) } }

    fun installUpdate(file: java.io.File) {
        try {
            Updater.install(solar, file)
        } catch (_: android.content.ActivityNotFoundException) {
            message.value = "Ce téléphone n'a pas pu ouvrir l'installation"
        }
    }

    val newsAllowed get() = solar.news.allowed

    /** Fin de l'historique relu dans le Pro 3EM, et raison du dernier échec. */
    val history: Flow<Pair<Long?, String?>> = combine(repository.changes, repository.syncError) { _, error -> repository.historyEndMs() to error }

    fun wakes() = solar.background.all()

    fun previewNews() { viewModelScope.launch { solar.news.preview() } }

    private val family = solar.family
    val familyState: StateFlow<FamilyState> = family.state

    suspend fun refreshFamily() = family.receive()

    fun follow(code: String?) {
        solar.settings.update { it.copy(familyCode = code) }
        if (code == null) viewModelScope.launch { family.stopFollowing() }
    }

    private var lastRecordMs = 0L
    private var lastSyncMs = 0L

    // Le partage s'arrête quand l'écran n'est plus visible : aucun appel réseau en arrière-plan.
    val live: StateFlow<LiveState> = settings
        .flatMapLatest { if (it.demo) DemoData.live() else liveStates(it) }
        .onEach(::keepHistory)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(3_000), LiveState())

    /** Bilans des jours demandés, recalculés à chaque nouveau relevé. */
    fun days(dates: List<LocalDate>): Flow<List<DayEnergy>> =
        combine(settings, repository.changes) { s, _ -> s.demo }
            .mapLatest { demo -> dates.map { repository.day(it, demo) } }

    fun update(change: (AppSettings) -> AppSettings) {
        solar.settings.update(change)
        lastSyncMs = 0
        lastRecordMs = 0
    }

    fun setPlug(on: Boolean) {
        val s = settings.value
        if (s.demo) { message.value = "Démo : aucune vraie prise n'est commandée"; return }
        viewModelScope.launch {
            try {
                commandPlug(s, on)
            } catch (e: DeviceException) {
                message.value = "Commande non exécutée : ${e.message}"
            }
        }
    }

    /** Identifiant d'un Shelly joignable sur le Wi-Fi, pour préremplir l'accès à distance. */
    suspend fun localId(config: ShellyConfig?): String? = try {
        config?.let { ShellyCloud.cloudId(ShellyClient(it).info().id) }
    } catch (_: DeviceException) {
        null
    }

    private fun keepHistory(state: LiveState) {
        val now = System.currentTimeMillis()
        if (settings.value.demo) return
        // Sans attendre chaque appareil, le premier relevé n'aurait que le plus rapide des deux.
        if (now - lastRecordMs > 60_000 && state.settled && state.toSample(settings.value.plugRole) != null) {
            lastRecordMs = now
            viewModelScope.launch { repository.record(state) }
        }
        // L'envoi se limite lui-même à un relevé toutes les 5 minutes.
        if (settings.value.shareCode != null) viewModelScope.launch { family.send(state) }
        if (now - lastSyncMs > 300_000 && state.grid?.value != null && !state.grid.viaCloud) {
            lastSyncMs = now
            viewModelScope.launch { repository.syncGrid() }
        }
    }
}
