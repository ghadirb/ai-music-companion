package com.ghadirb.aimusic.ui.screens.home

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import com.ghadirb.aimusic.lyrics.StorageAccess
import com.ghadirb.aimusic.mix.MixType
import com.ghadirb.aimusic.recommendation.TimeBuckets
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.rememberCoroutineScope
import com.ghadirb.aimusic.lyrics.LyricsSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.ghadirb.aimusic.premium.Entitlement
import com.ghadirb.aimusic.premium.FreemiumPolicy
import com.ghadirb.aimusic.premium.PremiumFeature
import kotlinx.coroutines.flow.MutableStateFlow
import com.ghadirb.aimusic.recommendation.TuningStore
import com.ghadirb.aimusic.ui.premium.LocalPremiumAccess
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.ghadirb.aimusic.R
import com.ghadirb.aimusic.analysis.AudioAnalysisWorker
import com.ghadirb.aimusic.data.local.entity.TrackEntity
import com.ghadirb.aimusic.data.repository.MusicRepository
import com.ghadirb.aimusic.mix.SmartMix
import com.ghadirb.aimusic.recommendation.ReasonText
import com.ghadirb.aimusic.recommendation.Recommendation

/**
 * Home: greeting, analysis progress, "today's picks" with reasons, and the smart mixes
 * (favourites, recently loved, rediscover, chill, energetic, focus, night, random-from-taste).
 * Everything is computed on-device from the user's own library and listening history.
 */
@Composable
fun HomeScreen(
    repository: MusicRepository,
    onTrackClick: (TrackEntity, List<TrackEntity>) -> Unit,
    onOpenSmartPlaylist: () -> Unit = {},
    onOpenStats: () -> Unit = {},
    onOpenHistory: () -> Unit = {},
    onOpenPremium: () -> Unit = {},
    onOpenTaste: () -> Unit = {},
    onOpenPlaylist: (Long, String) -> Unit = { _, _ -> },
    onOpenPlaylists: () -> Unit = {}
) {
    val context = LocalContext.current
    val access = LocalPremiumAccess.current
    val queueActions = com.ghadirb.aimusic.ui.components.LocalQueueActions.current
    val tuning = remember { TuningStore(context) }
    val viewModel: HomeViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                HomeViewModel(repository) { tuning.effective(access?.isAllowed(PremiumFeature.ADVANCED_RECOMMENDATION) == true) }
            }
        }
    )
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) viewModel.reload() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val picks by viewModel.picks.collectAsState()
    val sections by viewModel.sections.collectAsState()
    val mixes by viewModel.mixes.collectAsState()
    val favorites by viewModel.favorites.collectAsState()
    val recentlyPlayed by viewModel.recentlyPlayed.collectAsState()
    val recentlyAdded by viewModel.recentlyAdded.collectAsState()
    val userPlaylists by repository.observePlaylists().collectAsState(initial = emptyList())
    val hasLibrary by viewModel.hasLibrary.collectAsState()
    val isReanalyzing by viewModel.isReanalyzing.collectAsState()
    val progress by viewModel.analysisProgress.collectAsState()
    val message by viewModel.message.collectAsState()
    // Subscribing re-composes Home the moment the plan changes (trial started, purchase restored, expiry).
    val plan by (access?.entitlement ?: FREE_FLOW).collectAsState()
    val nowMs = System.currentTimeMillis()
    /** The premium feature this mix still needs for THIS user, or null when it is fully available. */
    fun lockFor(type: MixType): PremiumFeature? {
        val gate = FreemiumPolicy.gateFor(type) ?: return null
        return if (plan.isPremiumAt(nowMs) || access?.isAllowed(gate) == true) null else gate
    }
    val previewCount = FreemiumPolicy.config.lockedPreviewCount

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Text(stringResource(R.string.home_greeting), style = MaterialTheme.typography.headlineMedium)
        Text(
            stringResource(R.string.home_question),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 4.dp, bottom = 20.dp)
        )

        // null = first load still running: render nothing rather than flashing the wrong layout.
        when (hasLibrary) {
            null -> {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                return@Column
            }
            false -> {
                // Spec §18: a brand-new user shouldn't see a blank/broken-looking Home —
                // a real CTA (library rescan), not a decorative dead button.
                com.ghadirb.aimusic.ui.components.EmptyState(
                    icon = androidx.compose.material.icons.Icons.Filled.PlayArrow,
                    title = "موسیقی‌ات را پیدا کن و نواسا را شروع کن",
                    subtitle = stringResource(R.string.empty_library),
                    // EmptyState defaults to fillMaxSize(), which breaks inside this
                    // screen's unbounded-height scrolling Column — bound it here instead.
                    modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp)
                )
                Spacer(Modifier.height(4.dp))
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Button(onClick = viewModel::scanLibraryNow, enabled = !isReanalyzing) {
                        Text(if (isReanalyzing) "در حال جستجوی موسیقی…" else "انتخاب موسیقی")
                    }
                }
                return@Column
            }
            true -> Unit
        }

        Row(Modifier.padding(bottom = 16.dp).horizontalScroll(rememberScrollState())) {
            AssistChip(onClick = onOpenSmartPlaylist, label = { Text("پلی‌لیست هوشمند") }, modifier = Modifier.padding(end = 8.dp))
            AssistChip(onClick = onOpenHistory, label = { Text("تاریخچه") }, modifier = Modifier.padding(end = 8.dp))
            AssistChip(onClick = onOpenStats, label = { Text("آمار") }, modifier = Modifier.padding(end = 8.dp))
            AssistChip(onClick = onOpenTaste, label = { Text("تکامل سلیقه") }, modifier = Modifier.padding(end = 8.dp))
            AssistChip(onClick = onOpenPremium, label = { Text("پرمیوم") })
        }

        message?.let {
            Card(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Row(Modifier.padding(start = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(it, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = viewModel::dismissMessage) { Text("باشه") }
                }
            }
        }

        // One-time hint: pick the music folder once so "<song name>.lrc" files are found automatically.
        val prefs = remember { context.getSharedPreferences("ui_preferences", android.content.Context.MODE_PRIVATE) }
        var hintDismissed by remember { mutableStateOf(prefs.getBoolean("lyrics_hint_dismissed", false)) }
        val lyricsSource = remember { LyricsSource(context) }
        var hasLyricsFolder by remember { mutableStateOf(lyricsSource.hasFolder()) }
        val scope = rememberCoroutineScope()
        val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null && lyricsSource.addFolder(uri)) {
                hasLyricsFolder = true
                scope.launch {
                    val stats = withContext(Dispatchers.IO) { lyricsSource.refreshIndex() }
                    viewModel.showMessage("${stats.files} فایل متن (lrc) در پوشهٔ انتخابی پیدا شد.")
                }
            }
        }
        if (StorageAccess.needsFolderGrant && !hasLyricsFolder && !hintDismissed) {
            Card(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("🎤 شناسایی خودکار متن آهنگ‌ها", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "اگر کنار آهنگ‌ها فایل هم‌نام با پسوند lrc دارید (مثلاً «نام آهنگ.lrc»)، پوشهٔ موسیقی‌تان را یک‌بار انتخاب کنید تا متن همگام با آواز خودکار نشان داده شود. بدون هیچ دسترسی گسترده‌ای؛ فقط همان پوشه و فقط روی همین دستگاه.",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp)
                    )
                    Row {
                        TextButton(onClick = { folderLauncher.launch(null) }) { Text("انتخاب پوشهٔ موسیقی") }
                        TextButton(onClick = { prefs.edit().putBoolean("lyrics_hint_dismissed", true).apply(); hintDismissed = true }) { Text("بعداً") }
                    }
                }
            }
        }

        val (analysed, total) = progress
        if (total > 0 && analysed < total) {
            Card(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text("در حال تحلیل آهنگ‌ها روی دستگاه: $analysed از $total", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(
                        progress = { analysed.toFloat() / total },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                    )
                    Row {
                        TextButton(onClick = { AudioAnalysisWorker.cancel(context.applicationContext) }) { Text("توقف") }
                        TextButton(onClick = { AudioAnalysisWorker.enqueueNow(context.applicationContext) }) { Text("ادامه") }
                    }
                }
            }
        }

        // These rails are derived only from the user's local library/history.
        // They are intentionally hidden until they have real content.
        if (recentlyPlayed.isNotEmpty()) {
            SectionHeader(emoji = "🕘", title = "اخیراً پخش‌شده")
            TrackRail(recentlyPlayed) { onTrackClick(it, recentlyPlayed) }
            Spacer(Modifier.height(24.dp))
        }

        if (favorites.isNotEmpty()) {
            SectionHeader(emoji = "♥", title = "علاقه‌مندی‌ها")
            TrackRail(favorites) { onTrackClick(it, favorites) }
            Spacer(Modifier.height(24.dp))
        }

        if (userPlaylists.isNotEmpty()) {
            SectionHeader(
                emoji = "☷",
                title = "پلی‌لیست‌های شما",
                actions = { TextButton(onClick = onOpenPlaylists) { Text("همه") } }
            )
            LazyRow {
                items(userPlaylists, key = { it.id }) { playlist ->
                    Card(
                        modifier = Modifier.width(156.dp).padding(end = 12.dp),
                        shape = RoundedCornerShape(16.dp),
                        onClick = { onOpenPlaylist(playlist.id, playlist.name) }
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Icon(
                                androidx.compose.material.icons.Icons.Filled.PlayArrow,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(28.dp)
                            )
                            Spacer(Modifier.height(20.dp))
                            Text(playlist.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }

        // v2 engine: every section has its own strategy (for you / because you like / tonight / driving / discover / similar).
        if (sections.isNotEmpty()) {
            sections.forEachIndexed { index, section ->
                if (index > 0) Spacer(Modifier.height(24.dp))
                SectionHeader(emoji = sectionEmoji(section.type), title = section.title)
                Text(
                    section.reason,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                RecommendationRail(
                    items = section.items,
                    onTrackClick = { onTrackClick(it, section.items.map { r -> r.track }) },
                    onNotInterested = viewModel::markNotInterested
                )
            }
        } else {
            SectionHeader(emoji = "🎧", title = stringResource(R.string.card_today_pick))
            if (picks.isEmpty()) {
                Text(stringResource(R.string.mood_cards_analyzing), style = MaterialTheme.typography.bodySmall)
            } else {
                RecommendationRail(
                    items = picks,
                    onTrackClick = { onTrackClick(it, picks.map { r -> r.track }) },
                    onNotInterested = viewModel::markNotInterested
                )
            }
        }

        // ---- occasions: "what do I want to listen to now?" ----
        val occasionMixes = mixes.filter { it.type.occasion }
        val personalMixes = mixes.filter { !it.type.occasion }
        Spacer(Modifier.height(24.dp))
        SectionHeader(emoji = "🎯", title = "برای هر موقعیت")
        if (occasionMixes.isEmpty()) {
            Text(stringResource(R.string.mood_cards_analyzing), style = MaterialTheme.typography.bodySmall)
        } else {
            val suggested = remember { MixType.suggestedFor(TimeBuckets.bucketOf(System.currentTimeMillis())) }
            var chosen by rememberSaveable { mutableStateOf<String?>(null) }
            // Default to a mix the user can actually play; locked ones are one tap away as a preview.
            val selected = occasionMixes.firstOrNull { it.type.name == chosen }
                ?: occasionMixes.firstOrNull { it.type == suggested && lockFor(it.type) == null }
                ?: occasionMixes.firstOrNull { lockFor(it.type) == null }
                ?: occasionMixes.first()
            LazyRow(Modifier.padding(bottom = 8.dp)) {
                items(MixType.values().filter { it.occasion }, key = { it.name }) { type ->
                    val count = occasionMixes.firstOrNull { it.type == type }?.tracks?.size ?: 0
                    val lock = if (lockFor(type) != null) "🔒 " else ""
                    FilterChip(
                        selected = selected.type == type,
                        enabled = count > 0,
                        onClick = { chosen = type.name },
                        label = { Text("$lock${type.emoji} ${type.titleFa} ($count)") },
                        modifier = Modifier.padding(end = 8.dp)
                    )
                }
            }
            MixBlock(
                mix = selected,
                lockedFeature = lockFor(selected.type),
                previewCount = previewCount,
                onUpgrade = { feature -> access?.require(feature) {} },
                onPlay = onTrackClick,
                onRadio = { mix -> queueActions?.let { it.startRadio(mix.trackList, mix.type.titleFa) } },
                onSave = viewModel::saveMixAsPlaylist,
                onNotInterested = viewModel::markNotInterested
            )
        }

        // ---- personal mixes ----
        personalMixes.forEach { mix ->
            Spacer(Modifier.height(24.dp))
            MixBlock(
                mix = mix,
                lockedFeature = lockFor(mix.type),
                previewCount = previewCount,
                onUpgrade = { feature -> access?.require(feature) {} },
                onPlay = onTrackClick,
                onRadio = { m -> queueActions?.let { it.startRadio(m.trackList, m.type.titleFa) } },
                onSave = viewModel::saveMixAsPlaylist,
                onNotInterested = viewModel::markNotInterested
            )
        }

        if (recentlyAdded.isNotEmpty()) {
            Spacer(Modifier.height(24.dp))
            SectionHeader(emoji = "✦", title = "تازه اضافه‌شده")
            TrackRail(recentlyAdded) { onTrackClick(it, recentlyAdded) }
        }

        Spacer(Modifier.height(24.dp))
        OutlinedButton(
            onClick = viewModel::reanalyzeLibrary,
            enabled = !isReanalyzing,
            modifier = Modifier.padding(bottom = 16.dp)
        ) {
            Text(if (isReanalyzing) "در صف تحلیل…" else "تحلیل دوبارهٔ پیشنهادهای هوشمند")
        }
    }
}

private val FREE_FLOW = MutableStateFlow(Entitlement.FREE)

/**
 * One mix: header with play / radio / save, and its tracks. When the mix is locked for the user it shows
 * a short preview (first [previewCount] tracks), and every action opens the upgrade dialog instead —
 * the content is visible, never hidden, so the user knows what Premium adds.
 */
@Composable
private fun MixBlock(
    mix: SmartMix,
    lockedFeature: PremiumFeature?,
    previewCount: Int,
    onUpgrade: (PremiumFeature) -> Unit,
    onPlay: (TrackEntity, List<TrackEntity>) -> Unit,
    onRadio: (SmartMix) -> Unit,
    onSave: (SmartMix) -> Unit,
    onNotInterested: (TrackEntity) -> Unit
) {
    val locked = lockedFeature != null
    SectionHeader(
        emoji = mix.type.emoji,
        title = if (locked) "🔒 ${mix.type.titleFa}" else mix.type.titleFa,
        actions = {
            if (!locked) {
                TextButton(onClick = { mix.tracks.firstOrNull()?.let { onPlay(it.track, mix.trackList) } }) { Text("پخش همه") }
                TextButton(onClick = { onRadio(mix) }) { Text("📻 رادیو") }
                TextButton(onClick = { onSave(mix) }) { Text("ذخیره") }
            } else {
                TextButton(onClick = { onUpgrade(lockedFeature!!) }) { Text("پرمیوم") }
            }
        }
    )
    if (!locked) {
        RecommendationRail(
            items = mix.tracks,
            onTrackClick = { onPlay(it, mix.trackList) },
            onNotInterested = onNotInterested
        )
    } else {
        RecommendationRail(
            items = mix.tracks.take(previewCount),
            onTrackClick = { onUpgrade(lockedFeature!!) },
            onNotInterested = onNotInterested
        )
        Card(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            Column(Modifier.padding(14.dp)) {
                Text(
                    "این میکس ویژهٔ پرمیوم است؛ ${previewCount.coerceAtMost(mix.tracks.size)} آهنگ اول را به‌عنوان پیش‌نمایش می‌بینید (از ${mix.tracks.size} آهنگ).",
                    style = MaterialTheme.typography.bodySmall
                )
                TextButton(onClick = { onUpgrade(lockedFeature!!) }) { Text("فعال‌سازی پرمیوم") }
            }
        }
    }
}

@Composable
private fun SectionHeader(emoji: String, title: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text("$emoji  $title", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        actions()
    }
}

private fun sectionEmoji(type: com.ghadirb.aimusic.recommendation.section.SectionType): String = when (type) {
    com.ghadirb.aimusic.recommendation.section.SectionType.FOR_YOU -> "🎧"
    com.ghadirb.aimusic.recommendation.section.SectionType.BECAUSE_YOU_LIKE -> "💜"
    com.ghadirb.aimusic.recommendation.section.SectionType.TONIGHT -> "🌙"
    com.ghadirb.aimusic.recommendation.section.SectionType.DRIVING -> "🚗"
    com.ghadirb.aimusic.recommendation.section.SectionType.DISCOVER -> "✨"
    com.ghadirb.aimusic.recommendation.section.SectionType.SIMILAR_TO_RECENT -> "🔁"
}

@Composable
private fun RecommendationRail(
    items: List<Recommendation>,
    onTrackClick: (TrackEntity) -> Unit,
    onNotInterested: (TrackEntity) -> Unit
) {
    if (items.isEmpty()) return
    LazyRow {
        items(items, key = { it.track.id }) { rec ->
            MusicCard(
                track = rec.track,
                reason = ReasonText.best(rec),
                onClick = { onTrackClick(rec.track) },
                onNotInterestedClick = { onNotInterested(rec.track) }
            )
        }
    }
}

@Composable
private fun TrackRail(tracks: List<TrackEntity>, onTrackClick: (TrackEntity) -> Unit) {
    LazyRow {
        items(tracks, key = { it.id }) { track ->
            MusicCard(track, reason = null, onClick = { onTrackClick(track) })
        }
    }
}

@Composable
private fun MusicCard(
    track: TrackEntity,
    reason: String?,
    onClick: () -> Unit,
    onNotInterestedClick: (() -> Unit)? = null
) {
    var recommendationMenuOpen by rememberSaveable(track.id) { mutableStateOf(false) }
    Card(
        modifier = Modifier.padding(end = 12.dp).width(168.dp),
        shape = RoundedCornerShape(16.dp),
        onClick = onClick
    ) {
        Box(Modifier.fillMaxWidth().height(96.dp)) {
            if (track.albumArtUri != null) {
                coil.compose.AsyncImage(
                    model = track.albumArtUri,
                    contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
                    Icon(
                        androidx.compose.material.icons.Icons.Filled.PlayArrow,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (onNotInterestedClick != null) {
                Box(Modifier.align(Alignment.TopEnd)) {
                    IconButton(onClick = { recommendationMenuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "گزینه‌های پیشنهاد")
                    }
                    DropdownMenu(
                        expanded = recommendationMenuOpen,
                        onDismissRequest = { recommendationMenuOpen = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text("دیگر پیشنهاد نده") },
                            onClick = {
                                recommendationMenuOpen = false
                                onNotInterestedClick()
                            }
                        )
                    }
                }
            }
        }
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            if (track.artist != "Unknown artist") {
                Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            reason?.let {
                Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}
