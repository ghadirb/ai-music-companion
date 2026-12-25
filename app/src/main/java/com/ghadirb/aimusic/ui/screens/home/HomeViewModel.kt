package com.ghadirb.aimusic.ui.screens.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ghadirb.aimusic.data.local.entity.TrackEntity
import com.ghadirb.aimusic.data.repository.MusicRepository
import com.ghadirb.aimusic.mix.SmartMix
import com.ghadirb.aimusic.mix.SmartMixGenerator
import com.ghadirb.aimusic.recommendation.Recommendation
import com.ghadirb.aimusic.recommendation.RecommendationEngine
import com.ghadirb.aimusic.recommendation.ScoringConfig
import com.ghadirb.aimusic.recommendation.section.RecommendationSection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(FlowPreview::class)
class HomeViewModel(
    private val repository: MusicRepository,
    private val configProvider: () -> ScoringConfig = { ScoringConfig() }
) : ViewModel() {

    private var lastCount = 0

    private val _picks = MutableStateFlow<List<Recommendation>>(emptyList())
    /** "Today's picks", each with a short reason ("because you listen to this artist a lot"). */
    val picks: StateFlow<List<Recommendation>> = _picks.asStateFlow()

    private val _sections = MutableStateFlow<List<RecommendationSection>>(emptyList())
    /**
     * v2 Home sections ("for you", "because you like…", "tonight", "driving", "discover", "similar to recent"),
     * each produced by its own strategy. Cached sections are shown first, then refreshed in the background.
     * [picks] is only filled as a fallback when no section could be produced.
     */
    val sections: StateFlow<List<RecommendationSection>> = _sections.asStateFlow()

    private val _mixes = MutableStateFlow<List<SmartMix>>(emptyList())
    val mixes: StateFlow<List<SmartMix>> = _mixes.asStateFlow()

    private val _favorites = MutableStateFlow<List<TrackEntity>>(emptyList())
    /** Actual favourites, newest additions and listening history for the Home dashboard. */
    val favorites: StateFlow<List<TrackEntity>> = _favorites.asStateFlow()

    private val _recentlyPlayed = MutableStateFlow<List<TrackEntity>>(emptyList())
    val recentlyPlayed: StateFlow<List<TrackEntity>> = _recentlyPlayed.asStateFlow()

    private val _recentlyAdded = MutableStateFlow<List<TrackEntity>>(emptyList())
    val recentlyAdded: StateFlow<List<TrackEntity>> = _recentlyAdded.asStateFlow()

    // Unknown until the first load completes — NOT "true", otherwise the screen flashes the full
    // layout and then collapses to the empty-library message.
    private val _hasLibrary = MutableStateFlow<Boolean?>(null)
    val hasLibrary: StateFlow<Boolean?> = _hasLibrary.asStateFlow()

    private val _isReanalyzing = MutableStateFlow(false)
    val isReanalyzing: StateFlow<Boolean> = _isReanalyzing.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    /** (analysed, total) tracks — drives the progress card. */
    val analysisProgress: StateFlow<Pair<Int, Int>> = repository.observeAnalysisProgress()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0 to 0)

    init {
        viewModelScope.launch {
            // New tracks or new listening history => recompute (debounced so a big scan doesn't thrash).
            combine(repository.observeTracks(), repository.observeTrackStats()) { tracks, _ -> tracks.size }
                .debounce(400)
                .collect { count -> refresh(count) }
        }
    }

    /** Re-computes with the current tuning (called when returning to Home). */
    fun reload() { viewModelScope.launch { refresh(lastCount) } }

    /** Removes a track from future smart suggestions without deleting it from the user's library. */
    fun markNotInterested(track: TrackEntity) {
        viewModelScope.launch {
            try {
                repository.setNotInterested(track.id, true)
                _message.value = "این آهنگ از پیشنهادهای بعدی کنار گذاشته شد؛ فایل آن در کتابخانه باقی می‌ماند."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _message.value = "ثبت بازخورد انجام نشد. دوباره تلاش کنید."
            }
        }
    }

    private suspend fun refresh(count: Int) {
        lastCount = count
        try {
            val config = configProvider()
            val engine = RecommendationEngine(repository, config)
            if (count == 0) {
                _picks.value = emptyList()
                _sections.value = emptyList()
                _mixes.value = emptyList()
                _favorites.value = emptyList()
                _recentlyPlayed.value = emptyList()
                _recentlyAdded.value = emptyList()
            } else {
                val tracks = repository.observeTracks().first()
                val history = repository.recentHistory(3000)
                val now = System.currentTimeMillis()
                val tracksById = tracks.associateBy { it.id }
                _favorites.value = tracks.filter { it.isFavorite }.sortedByDescending { it.dateAdded }.take(HOME_RAIL_SIZE)
                _recentlyAdded.value = tracks.sortedByDescending { it.dateAdded }.take(HOME_RAIL_SIZE)
                _recentlyPlayed.value = history.asSequence()
                    .mapNotNull { tracksById[it.trackId] }
                    .distinctBy { it.id }
                    .take(HOME_RAIL_SIZE)
                    .toList()
                loadSections(engine, now)
                _mixes.value = withContext(Dispatchers.Default) { SmartMixGenerator.generateAll(tracks, history, now, limit = 30, config = config) }
            }
        } catch (e: Exception) {
            // Recommendations are a nice-to-have: never crash the Home screen because of them.
            _picks.value = emptyList()
            _mixes.value = emptyList()
        } finally {
            _hasLibrary.value = count > 0
        }
    }

    /**
     * Cache-first (spec §19): a valid cache is shown immediately and nothing is recomputed; a stale one
     * is shown right away and replaced when the light refresh finishes. All ranking runs inside the
     * engine on Dispatchers.Default. If the v2 pipeline yields nothing, the legacy picks keep Home alive.
     */
    private suspend fun loadSections(engine: RecommendationEngine, now: Long) {
        try {
            val cached = engine.cachedSections(now)
            if (cached.sections.isNotEmpty()) _sections.value = cached.sections
            val sections = if (cached.sections.isNotEmpty() && cached.isFresh) cached.sections
            else engine.refreshSections(nowMs = now)
            _sections.value = sections
            _picks.value = if (sections.isEmpty()) engine.recommend(limit = 8, nowMs = now) else emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _sections.value = emptyList()
            _picks.value = try { engine.recommend(limit = 8, nowMs = now) } catch (e2: CancellationException) { throw e2 } catch (e2: Exception) { emptyList() }
        }
    }

    fun saveMixAsPlaylist(mix: SmartMix) {
        viewModelScope.launch {
            try {
                repository.createPlaylistWithTracks(mix.type.titleFa, mix.tracks.map { it.track.id })
                _message.value = "پلی‌لیست «${mix.type.titleFa}» ذخیره شد."
            } catch (e: Exception) {
                _message.value = "ذخیرهٔ پلی‌لیست انجام نشد."
            }
        }
    }

    fun dismissMessage() { _message.value = null }
    fun showMessage(text: String) { _message.value = text }

    /**
     * Spec §18: the new-user empty state's CTA does a real library rescan (never a fake/no-op
     * action). [hasLibrary] flips to true automatically once [refresh] observes new tracks.
     */
    fun scanLibraryNow() {
        viewModelScope.launch {
            _isReanalyzing.value = true
            try {
                repository.rescanLibrary(deep = true)
            } catch (e: Exception) {
                _message.value = "اسکن کتابخانه انجام نشد. دوباره تلاش کنید."
            } finally {
                _isReanalyzing.value = false
            }
        }
    }

    fun reanalyzeLibrary() {
        viewModelScope.launch {
            _isReanalyzing.value = true
            try {
                repository.reanalyzeLibrary()
            } finally {
                _isReanalyzing.value = false
            }
        }
    }

    private companion object {
        const val HOME_RAIL_SIZE = 8
    }
}
