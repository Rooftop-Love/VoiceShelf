package voice.core.audiobookshelf.stats

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToLong
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import retrofit2.HttpException
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.api.AbsListeningSession
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.audiobookshelf.api.AudiobookshelfApi
import voice.core.audiobookshelf.api.DeviceInfo
import voice.core.audiobookshelf.api.LocalSessionRequest
import voice.core.audiobookshelf.api.LocalSessionsBatchRequest
import voice.core.audiobookshelf.api.PLAY_METHOD_LOCAL
import voice.core.audiobookshelf.api.SessionSyncRequest
import voice.core.audiobookshelf.api.StartSessionRequest
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.itemId
import voice.core.audiobookshelf.sync.isFinished
import voice.core.common.AppInfoProvider
import voice.core.data.Book
import voice.core.logging.api.Logger

private const val PAGE_SIZE = 100
private const val MAX_PAGES = 200
private val FULL_SYNC_INTERVAL = 24.hours
private val INCREMENTAL_OVERLAP_MS = 5.minutes.inWholeMilliseconds
private val OFFLINE_MERGE_WINDOW_MS = 15.minutes.inWholeMilliseconds
private val MAX_SESSION_SPAN_MS = 24.hours.inWholeMilliseconds

@SingleIn(AppScope::class)
@Inject
internal class ListeningStatsSync(
  private val http: AudiobookshelfHttp,
  private val preferencesStore: PreferencesStore,
  private val statsStore: AbsListeningStatsStore,
  private val pendingStore: PendingSessionsStore,
  private val appInfoProvider: AppInfoProvider,
  private val clock: Clock,
  private val zone: () -> ZoneId,
) {

  private val syncMutex = Mutex()

  val syncing: StateFlow<Boolean>
    field = MutableStateFlow(false)

  suspend fun sync(
    account: Account,
    mediaProgress: List<AbsMediaProgress>? = null,
  ) = syncMutex.withLock {
    syncing.value = true
    try {
      val api = http.authenticatedApi(account.serverUrl)
      flushPending(account, api)
      val progress = mediaProgress ?: api.me().mediaProgress
      pullSessions(account, api, progress)
    } finally {
      syncing.value = false
    }
  }

  suspend fun recordLiveSession(
    account: Account,
    sessionId: String,
    book: Book,
    startedAtMillis: Long,
    endedAtMillis: Long,
    totalListenedMillis: Long,
    utcOffsetSeconds: Int,
  ) {
    if (totalListenedMillis <= 0L) return
    val itemId = book.id.itemId ?: return
    val key = account.accountKey
    val safeStart = startedAtMillis.coerceAtLeast(1L)
    val safeEnd = endedAtMillis.coerceAtLeast(safeStart + totalListenedMillis)
    val finished = book.isFinished
    statsStore.updateData { current ->
      val base = if (current.accountKey == key) current else AbsStatsCache(accountKey = key)
      val existing = base.sessions[sessionId]
      val updated =
        CachedAbsSession(
          id = sessionId,
          libraryItemId = itemId,
          title = book.name,
          startedAtMillis = existing?.startedAtMillis ?: safeStart,
          endedAtMillis = maxOf(existing?.endedAtMillis ?: 0L, safeEnd),
          listenedMillis = maxOf(existing?.listenedMillis ?: 0L, totalListenedMillis),
          updatedAtMillis = maxOf(existing?.updatedAtMillis ?: 0L, safeEnd),
          utcOffsetSeconds = existing?.utcOffsetSeconds ?: utcOffsetSeconds,
          reachedEnd = existing?.reachedEnd == true || finished,
        )
      base.copy(sessions = base.sessions + (sessionId to updated))
    }
  }

  suspend fun recordOfflineListening(
    account: Account,
    book: Book,
    listenedMillis: Long,
  ) {
    if (listenedMillis <= 0L) return
    val itemId = book.id.itemId ?: return
    val nowMs = clock.now().toEpochMilliseconds()
    val zdt = Instant.ofEpochMilli(nowMs).atZone(zone())
    val date = zdt.toLocalDate().toString()
    val dayOfWeek = zdt.dayOfWeek.toAbsDayOfWeek()
    val utcOffsetSeconds = zdt.offset.totalSeconds
    val currentTimeSeconds = book.position / 1000.0
    val durationSeconds = book.duration / 1000.0
    val addedSeconds = listenedMillis / 1000.0
    val startTimeSeconds = (currentTimeSeconds - addedSeconds).coerceAtLeast(0.0)
    val key = account.accountKey
    val finished = book.isFinished

    pendingStore.updateData { current ->
      val index = current.indexOfLast { entry ->
        entry.accountKey == key &&
          entry.libraryItemId == itemId &&
          entry.date == date &&
          nowMs >= entry.updatedAtMillis &&
          nowMs - entry.updatedAtMillis <= OFFLINE_MERGE_WINDOW_MS
      }
      if (index >= 0) {
        val existing = current[index]
        val updated =
          existing.copy(
            libraryId = book.content.serverLibraryId ?: existing.libraryId,
            displayTitle = book.name,
            displayAuthor = book.author,
            durationSeconds = durationSeconds,
            currentTimeSeconds = currentTimeSeconds,
            timeListeningSeconds = existing.timeListeningSeconds + addedSeconds,
            updatedAtMillis = nowMs,
            dayOfWeek = dayOfWeek,
            utcOffsetSeconds = utcOffsetSeconds,
            reachedEnd = existing.reachedEnd || finished,
          )
        current.toMutableList().apply { set(index, updated) }
      } else {
        current +
          PendingLocalSession(
            id = Uuid.random().toString(),
            accountKey = key,
            libraryItemId = itemId,
            libraryId = book.content.serverLibraryId,
            displayTitle = book.name,
            displayAuthor = book.author,
            durationSeconds = durationSeconds,
            startTimeSeconds = startTimeSeconds,
            currentTimeSeconds = currentTimeSeconds,
            timeListeningSeconds = addedSeconds,
            startedAtMillis = (nowMs - listenedMillis).coerceAtLeast(1L),
            updatedAtMillis = nowMs,
            date = date,
            dayOfWeek = dayOfWeek,
            utcOffsetSeconds = utcOffsetSeconds,
            reachedEnd = finished,
          )
      }
    }
  }

  suspend fun clear() {
    statsStore.updateData { AbsStatsCache() }
    pendingStore.updateData { emptyList() }
  }

  private suspend fun flushPending(
    account: Account,
    api: AudiobookshelfApi,
  ) {
    val key = account.accountKey
    val allPending = pendingStore.data.first()
    if (allPending.isEmpty()) return

    val valid = allPending.filter { it.accountKey == key && it.timeListeningSeconds >= 1.0 }
    if (valid.size != allPending.size) {
      val validIds = valid.map { it.id }.toSet()
      pendingStore.updateData { current ->
        current.filter {
          it.id in validIds || (it.accountKey == key && it.timeListeningSeconds >= 1.0)
        }
      }
    }
    if (valid.isEmpty()) return

    val snapshotById = valid.associateBy { it.id }
    val deviceInfo = voiceShelfDeviceInfo(appInfoProvider, preferencesStore.getOrCreateDeviceId())
    val requests = valid.map { it.toRequest(deviceInfo) }

    val response = api.syncLocalSessionsAll(LocalSessionsBatchRequest(requests, deviceInfo))
    // Maps pending session id -> server session id (differs only for legacy /play fallback).
    val syncedServerIds: Map<String, String> =
      when {
        response.isSuccessful -> {
          val results = response.body()?.results.orEmpty()
          val ids =
            if (results.isNotEmpty()) {
              results.filter { it.success }.map { it.id }
            } else {
              snapshotById.keys
            }
          ids.associateWith { it }
        }
        response.code() == 404 || response.code() == 501 -> {
          flushSequentially(api, requests, deviceInfo)
        }
        else -> {
          Logger.w("Could not sync offline listening sessions: HTTP ${response.code()}")
          return
        }
      }

    if (syncedServerIds.isEmpty()) return

    pendingStore.updateData { current ->
      current.filterNot { entry ->
        val sent = snapshotById[entry.id] ?: return@filterNot false
        entry.id in syncedServerIds.keys &&
          entry.updatedAtMillis == sent.updatedAtMillis &&
          entry.timeListeningSeconds == sent.timeListeningSeconds
      }
    }

    statsStore.updateData { current ->
      val base = if (current.accountKey == key) current else AbsStatsCache(accountKey = key)
      val merged = base.sessions.toMutableMap()
      syncedServerIds.forEach { (pendingId, serverId) ->
        val pending = snapshotById[pendingId] ?: return@forEach
        val synced = pending.toCachedSession().copy(id = serverId)
        val existing = merged[serverId]
        merged[serverId] =
          if (existing == null) {
            synced
          } else {
            synced.copy(
              listenedMillis = maxOf(existing.listenedMillis, synced.listenedMillis),
              endedAtMillis = maxOf(existing.endedAtMillis, synced.endedAtMillis),
              updatedAtMillis = maxOf(existing.updatedAtMillis, synced.updatedAtMillis),
              reachedEnd = existing.reachedEnd || synced.reachedEnd,
            )
          }
      }
      base.copy(sessions = merged)
    }
  }

  private suspend fun flushSequentially(
    api: AudiobookshelfApi,
    requests: List<LocalSessionRequest>,
    deviceInfo: DeviceInfo,
  ): Map<String, String> {
    val syncedServerIds = mutableMapOf<String, String>()
    var useLegacy = false
    for (req in requests) {
      if (!useLegacy) {
        val response = api.syncLocalSession(req)
        when {
          response.isSuccessful -> {
            syncedServerIds[req.id] = req.id
            continue
          }
          response.code() == 404 || response.code() == 501 -> useLegacy = true
          else -> {
            Logger.w("Could not sync offline listening session: HTTP ${response.code()}")
            continue
          }
        }
      }
      val legacyServerId = flushLegacy(api, req, deviceInfo)
      if (legacyServerId != null) {
        syncedServerIds[req.id] = legacyServerId
      }
    }
    return syncedServerIds
  }

  private suspend fun flushLegacy(
    api: AudiobookshelfApi,
    req: LocalSessionRequest,
    deviceInfo: DeviceInfo,
  ): String? {
    return try {
      val started =
        api.startSession(
          req.libraryItemId,
          StartSessionRequest(
            deviceInfo = deviceInfo,
            mediaPlayer = "VoiceShelf",
            forceDirectPlay = true,
            forceTranscode = false,
            supportedMimeTypes = LEGACY_SUPPORTED_MIME_TYPES,
          ),
        )
      val syncResp =
        api.syncSession(
          started.id,
          SessionSyncRequest(
            currentTime = req.currentTime,
            timeListened = req.timeListening,
            duration = req.duration,
          ),
        )
      try {
        @Suppress("RETURN_VALUE_NOT_USED") api.closeSession(started.id)
      } catch (_: IOException) {}
      if (!syncResp.isSuccessful) {
        Logger.w("Legacy fallback session sync failed: HTTP ${syncResp.code()}")
        return null
      }
      started.id
    } catch (e: HttpException) {
      Logger.w(e, "Legacy fallback session failed: HTTP ${e.code()}")
      null
    }
  }

  private suspend fun pullSessions(
    account: Account,
    api: AudiobookshelfApi,
    mediaProgress: List<AbsMediaProgress>,
  ) {
    val key = account.accountKey
    val nowMs = clock.now().toEpochMilliseconds()
    val currentCache = statsStore.data.first()
    val sameAccount = currentCache.accountKey == key
    var fullSync =
      !sameAccount ||
        !currentCache.fullSyncCompleted ||
        nowMs - currentCache.lastFullSyncAtMillis >= FULL_SYNC_INTERVAL.inWholeMilliseconds

    val firstPage = api.listeningSessions(itemsPerPage = PAGE_SIZE, page = 0)
    if (!fullSync && firstPage.total < currentCache.lastServerTotal) {
      fullSync = true
    }

    val currentZone = zone()
    val stopThreshold = currentCache.lastMaxUpdatedAtMillis - INCREMENTAL_OVERLAP_MS
    val fetched = linkedMapOf<String, CachedAbsSession>()

    for (page in 0 until MAX_PAGES) {
      val response =
        if (page == 0) firstPage else api.listeningSessions(itemsPerPage = PAGE_SIZE, page = page)
      val pageSessions = response.sessions
      if (pageSessions.isEmpty()) break

      var allOldAndKnown = !fullSync
      for (raw in pageSessions) {
        val cached = raw.toCachedSession(currentZone)
        if (cached != null) {
          val existing = if (sameAccount) currentCache.sessions[cached.id] else null
          fetched[cached.id] =
            if (existing?.reachedEnd == true) cached.copy(reachedEnd = true) else cached
          if (
            allOldAndKnown &&
              (raw.updatedAt <= 0L ||
                raw.updatedAt >= stopThreshold ||
                existing == null ||
                existing.updatedAtMillis != cached.updatedAtMillis ||
                existing.listenedMillis != cached.listenedMillis)
          ) {
            allOldAndKnown = false
          }
        } else if (allOldAndKnown && (raw.updatedAt <= 0L || raw.updatedAt >= stopThreshold)) {
          allOldAndKnown = false
        }
      }

      val totalItems = if (response.total > 0) response.total else firstPage.total
      val numPages = if (response.numPages > 0) response.numPages else firstPage.numPages
      val reachedEnd =
        (numPages > 0 && page + 1 >= numPages) ||
          (totalItems > 0 && (page + 1) * PAGE_SIZE >= totalItems) ||
          (totalItems == 0 && pageSessions.size < PAGE_SIZE)
      if (reachedEnd || allOldAndKnown) break
    }

    val finishedBooks =
      mediaProgress
        .asSequence()
        .filter { progress ->
          progress.episodeId == null &&
            !progress.libraryItemId.isNullOrBlank() &&
            progress.isFinished &&
            (progress.finishedAt ?: 0L) > 0L
        }
        .map { progress ->
          CachedFinishedBook(
            libraryItemId = progress.libraryItemId!!,
            finishedAtMillis = progress.finishedAt!!,
          )
        }
        .distinctBy { it.libraryItemId }
        .toList()

    statsStore.updateData { latest ->
      val base = if (latest.accountKey == key) latest else AbsStatsCache(accountKey = key)
      val combinedSessions =
        if (fullSync) {
          val concurrent =
            base.sessions.filterValues { it.updatedAtMillis >= nowMs && it.id !in fetched }
          fetched + concurrent
        } else {
          base.sessions + fetched
        }
      val maxUpdated = combinedSessions.values.maxOfOrNull { it.updatedAtMillis } ?: 0L
      AbsStatsCache(
        accountKey = key,
        sessions = combinedSessions,
        finishedBooks = finishedBooks,
        fullSyncCompleted = true,
        lastFullSyncAtMillis = if (fullSync) nowMs else base.lastFullSyncAtMillis,
        lastServerTotal = firstPage.total,
        lastMaxUpdatedAtMillis = maxUpdated,
      )
    }
  }
}

internal fun AbsListeningSession.toCachedSession(zone: ZoneId): CachedAbsSession? {
  val listenedMillis = (timeListening * 1000.0).roundToLong()
  if (listenedMillis <= 0L) return null
  val startMs: Long
  val endMs: Long
  val offsetSeconds: Int
  when {
    startedAt > 0L -> {
      startMs = startedAt
      offsetSeconds = zone.rules.getOffset(Instant.ofEpochMilli(startMs)).totalSeconds
      val minEnd = startMs + listenedMillis
      val maxEnd = startMs + maxOf(listenedMillis, MAX_SESSION_SPAN_MS)
      val rawEnd = if (updatedAt > 0L) maxOf(updatedAt, minEnd) else minEnd
      endMs = rawEnd.coerceAtMost(maxEnd)
    }
    updatedAt > 0L -> {
      startMs = (updatedAt - listenedMillis).coerceAtLeast(1L)
      offsetSeconds = zone.rules.getOffset(Instant.ofEpochMilli(startMs)).totalSeconds
      endMs = maxOf(updatedAt, startMs + listenedMillis)
    }
    else -> {
      val localDate = date?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
      val zdt = localDate.atTime(12, 0).atZone(zone)
      startMs = zdt.toInstant().toEpochMilli()
      offsetSeconds = zdt.offset.totalSeconds
      endMs = startMs + listenedMillis
    }
  }
  if (startMs + offsetSeconds * 1000L < 0L) return null
  val title =
    displayTitle?.takeIf { it.isNotBlank() } ?: mediaMetadata?.title?.takeIf { it.isNotBlank() }
  return CachedAbsSession(
    id = id,
    libraryItemId = libraryItemId?.takeIf { it.isNotBlank() },
    title = title,
    startedAtMillis = startMs,
    endedAtMillis = endMs,
    listenedMillis = listenedMillis,
    updatedAtMillis = maxOf(updatedAt, endMs),
    utcOffsetSeconds = offsetSeconds,
  )
}

private fun PendingLocalSession.toRequest(deviceInfo: DeviceInfo): LocalSessionRequest =
  LocalSessionRequest(
    id = id,
    libraryItemId = libraryItemId,
    libraryId = libraryId,
    displayTitle = displayTitle,
    displayAuthor = displayAuthor,
    duration = durationSeconds,
    playMethod = PLAY_METHOD_LOCAL,
    mediaPlayer = "VoiceShelf",
    startTime = startTimeSeconds,
    currentTime = currentTimeSeconds,
    timeListening = timeListeningSeconds,
    startedAt = startedAtMillis,
    updatedAt = updatedAtMillis,
    date = date,
    dayOfWeek = dayOfWeek,
    deviceInfo = deviceInfo,
  )

private fun DayOfWeek.toAbsDayOfWeek(): String =
  when (this) {
    DayOfWeek.MONDAY -> "Monday"
    DayOfWeek.TUESDAY -> "Tuesday"
    DayOfWeek.WEDNESDAY -> "Wednesday"
    DayOfWeek.THURSDAY -> "Thursday"
    DayOfWeek.FRIDAY -> "Friday"
    DayOfWeek.SATURDAY -> "Saturday"
    DayOfWeek.SUNDAY -> "Sunday"
  }

private val LEGACY_SUPPORTED_MIME_TYPES =
  listOf(
    "audio/flac",
    "audio/mpeg",
    "audio/mp4",
    "audio/ogg",
    "audio/aac",
    "audio/webm",
    "audio/x-matroska",
  )
