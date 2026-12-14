package voice.core.audiobookshelf.sync

import android.os.Build
import android.os.SystemClock
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.api.DeviceInfo
import voice.core.audiobookshelf.api.SessionSyncRequest
import voice.core.audiobookshelf.api.StartSessionRequest
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.itemId
import voice.core.audiobookshelf.stats.ListeningStatsSync
import voice.core.audiobookshelf.stats.getOrCreateDeviceId
import voice.core.common.AppInfoProvider
import voice.core.data.BookId
import voice.core.data.isRemote
import voice.core.data.repo.BookRepository
import voice.core.data.store.CurrentBookStore
import voice.core.logging.api.Logger
import voice.core.playback.PlayerController
import voice.core.playback.overlay
import voice.core.playback.playstate.PlayStateManager

private val REPORT_INTERVAL = 30.seconds
private val CLOSE_AFTER_PAUSE = 10.minutes

/**
 * format: Tells the server what is played, the way its own apps do: a listening session per stretch
 * of listening, synced while playing. That keeps the progress current on the other devices and
 * fills the listening stats of the server. Without a connection the progress is sent later by the
 * [ProgressSync].
 */
@SingleIn(AppScope::class)
@Inject
internal class ListeningSessionReporter(
  private val http: AudiobookshelfHttp,
  private val accountStore: AccountStore,
  private val preferencesStore: PreferencesStore,
  private val currentBookStore: CurrentBookStore,
  private val bookRepository: BookRepository,
  private val playStateManager: PlayStateManager,
  private val progressSync: ProgressSync,
  private val appInfoProvider: AppInfoProvider,
  private val playerController: PlayerController,
  // VoiceShelf:
  private val listeningStatsSync: ListeningStatsSync,
  private val clock: Clock,
  private val zone: () -> ZoneId,
) {

  private data class Session(
    val id: String,
    val bookId: BookId,
    // VoiceShelf:
    val startedAtMillis: Long,
    val utcOffsetSeconds: Int,
    var totalListenedMs: Long = 0L,
  )

  private val mutex = Mutex()
  private var session: Session? = null

  fun start(scope: CoroutineScope) {
    scope.launch {
      combine(playStateManager.playStateFlow, currentBookStore.data) { playState, bookId ->
          playState to bookId
        }
        .distinctUntilChanged()
        .collectLatest { (playState, bookId) ->
          if (bookId == null || !bookId.isRemote) {
            close()
            return@collectLatest
          }
          if (session?.bookId != bookId) close()

          if (playState == PlayStateManager.PlayState.Playing(bookId)) {
            var reportedAt = SystemClock.elapsedRealtime()
            try {
              while (true) {
                delay(REPORT_INTERVAL)
                val now = SystemClock.elapsedRealtime()
                report(bookId, listenedMs = now - reportedAt)
                reportedAt = now
              }
            } finally {
              withContext(NonCancellable) {
                val listenedMs = SystemClock.elapsedRealtime() - reportedAt
                // order: the position of the pause is written a moment after the pause itself
                delay(500.milliseconds)
                report(bookId, listenedMs)
              }
            }
          } else {
            delay(CLOSE_AFTER_PAUSE)
            close()
          }
        }
    }
  }

  private suspend fun report(
    bookId: BookId,
    listenedMs: Long,
  ) = mutex.withLock {
    if (listenedMs <= 0L) return@withLock
    val account = accountStore.data.first()?.takeUnless { it.needsLogin } ?: return@withLock
    val stored = bookRepository.get(bookId) ?: return@withLock
    // guard: the stored position lags behind while the book plays
    val book = playerController.livePlaybackState(bookId)?.let(stored::overlay) ?: stored
    val itemId = bookId.itemId ?: return@withLock
    val api = http.authenticatedApi(account.serverUrl)
    val request =
      SessionSyncRequest(
        currentTime = book.position / 1000.0,
        timeListened = listenedMs / 1000.0,
        duration = book.duration / 1000.0,
      )
    try {
      val activeSession =
        session?.takeIf { it.bookId == bookId }
          ?: api.startSession(itemId, startSessionRequest()).id.let { id ->
            val nowMs = clock.now().toEpochMilliseconds()
            val offsetSeconds = zone().rules.getOffset(Instant.ofEpochMilli(nowMs)).totalSeconds
            Session(
                id = id,
                bookId = bookId,
                startedAtMillis = (nowMs - listenedMs).coerceAtLeast(1L),
                utcOffsetSeconds = offsetSeconds,
              )
              .also { session = it }
          }
      val response = api.syncSession(activeSession.id, request)
      if (response.isSuccessful) {
        // VoiceShelf: reflect live listening immediately in the ABS cache
        activeSession.totalListenedMs += listenedMs
        listeningStatsSync.recordLiveSession(
          account = account,
          sessionId = activeSession.id,
          book = book,
          startedAtMillis = activeSession.startedAtMillis,
          endedAtMillis = clock.now().toEpochMilliseconds(),
          totalListenedMillis = activeSession.totalListenedMs,
          utcOffsetSeconds = activeSession.utcOffsetSeconds,
        )
        progressSync.markSent(book)
        return@withLock
      }
      // format: the server forgets sessions when it restarts
      if (response.code() == 404) session = null
      Logger.w("Could not sync the listening session: ${response.code()}")
    } catch (_: IOException) {} catch (e: HttpException) {
      Logger.w(e, "Could not start a listening session: HTTP ${e.code()}")
    } catch (e: SerializationException) {
      Logger.w(e, "Could not start a listening session")
    }
    // VoiceShelf: queue offline/failed listening for later /api/session/local replay
    listeningStatsSync.recordOfflineListening(account, book, listenedMs)
    @Suppress("RETURN_VALUE_NOT_USED") progressSync.push(account, bookId)
  }

  // guard: the last report already sent the position, and by now another device may have moved on
  private suspend fun close() = mutex.withLock {
    val closing = session ?: return@withLock
    session = null
    val account = accountStore.data.first() ?: return@withLock
    try {
      @Suppress("RETURN_VALUE_NOT_USED")
      http.authenticatedApi(account.serverUrl).closeSession(closing.id)
    } catch (_: IOException) {}
  }

  private suspend fun startSessionRequest(): StartSessionRequest {
    return StartSessionRequest(
      deviceInfo =
        DeviceInfo(
          clientName = "Voice",
          clientVersion = appInfoProvider.versionName,
          manufacturer = Build.MANUFACTURER,
          model = Build.MODEL,
          sdkVersion = Build.VERSION.SDK_INT,
          deviceId = preferencesStore.getOrCreateDeviceId(),
        ),
      mediaPlayer = "Voice",
      forceDirectPlay = true,
      forceTranscode = false,
      supportedMimeTypes = SUPPORTED_MIME_TYPES,
    )
  }
}

private val SUPPORTED_MIME_TYPES =
  listOf(
    "audio/flac",
    "audio/mpeg",
    "audio/mp4",
    "audio/ogg",
    "audio/aac",
    "audio/webm",
    "audio/x-matroska",
  )
