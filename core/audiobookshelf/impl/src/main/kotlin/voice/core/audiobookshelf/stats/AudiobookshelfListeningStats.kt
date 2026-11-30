package voice.core.audiobookshelf.stats

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import voice.core.audiobookshelf.AudiobookshelfIds
import voice.core.audiobookshelf.ServerFinishedBook
import voice.core.audiobookshelf.ServerListeningStats
import voice.core.audiobookshelf.ServerListeningStatsSnapshot
import voice.core.audiobookshelf.account.AccountStore
import voice.core.common.DispatcherProvider
import voice.core.data.AUDIOBOOKSHELF_SCHEME
import voice.core.data.BookId
import voice.core.data.ListeningSession
import voice.core.logging.api.Logger

private val MIN_REFRESH_INTERVAL = 30.seconds

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@Inject
class AudiobookshelfListeningStats
internal constructor(
  private val accountStore: AccountStore,
  private val statsStore: AbsListeningStatsStore,
  private val pendingStore: PendingSessionsStore,
  private val listeningStatsSync: ListeningStatsSync,
  private val clock: Clock,
  private val zone: () -> ZoneId,
  dispatcherProvider: DispatcherProvider,
) : ServerListeningStats {

  private val scope =
    CoroutineScope(
      SupervisorJob() +
        dispatcherProvider.io +
        CoroutineExceptionHandler { _, throwable ->
          Logger.w(throwable, "Refreshing server listening stats failed")
        },
    )
  @Volatile private var refreshJob: Job? = null
  private var lastRefreshAtMillis: Long? = null
  @Volatile private var refreshRequested = false

  override val syncing: StateFlow<Boolean> = listeningStatsSync.syncing

  override val snapshot: Flow<ServerListeningStatsSnapshot> =
    combine(accountStore.data, statsStore.data, pendingStore.data) { account, cache, pending ->
        if (account == null) {
          return@combine ServerListeningStatsSnapshot(connected = false)
        }
        val key = account.accountKey
        val cachedSessions = if (cache.accountKey == key) cache.sessions else emptyMap()
        val pendingById =
          pending
            .asSequence()
            .filter { it.accountKey == key && it.timeListeningSeconds > 0.0 }
            .associateBy { it.id }

        val merged = linkedMapOf<String, CachedAbsSession>()
        merged.putAll(cachedSessions)
        for ((id, item) in pendingById) {
          val pendingCached = item.toCachedSession()
          val existing = merged[id]
          merged[id] =
            if (
              existing == null ||
                pendingCached.listenedMillis >= existing.listenedMillis ||
                pendingCached.endedAtMillis > existing.endedAtMillis
            ) {
              pendingCached.copy(
                listenedMillis =
                  maxOf(existing?.listenedMillis ?: 0L, pendingCached.listenedMillis),
                endedAtMillis = maxOf(existing?.endedAtMillis ?: 0L, pendingCached.endedAtMillis),
                reachedEnd = existing?.reachedEnd == true || pendingCached.reachedEnd,
              )
            } else {
              existing
            }
        }

        val currentZone = zone()
        val titlesByLatest = linkedMapOf<BookId, Pair<Long, String>>()
        val sessions =
          merged.values.map { item ->
            val bookId =
              item.libraryItemId?.takeIf { it.isNotBlank() }?.let(AudiobookshelfIds::bookId)
                ?: BookId("$AUDIOBOOKSHELF_SCHEME://session/${item.id}")
            val title = item.title?.takeIf { it.isNotBlank() }
            if (title != null) {
              val previous = titlesByLatest[bookId]
              if (previous == null || item.updatedAtMillis >= previous.first) {
                titlesByLatest[bookId] = item.updatedAtMillis to title
              }
            }
            val offsetSeconds =
              item.utcOffsetSeconds
                ?: currentZone.rules
                  .getOffset(Instant.ofEpochMilli(item.startedAtMillis))
                  .totalSeconds
            ListeningSession(
              bookId = bookId,
              startedAtMillis = item.startedAtMillis,
              endedAtMillis = item.endedAtMillis,
              listenedMillis = item.listenedMillis,
              audioMillis = item.listenedMillis,
              utcOffsetSeconds = offsetSeconds,
              reachedEnd = item.reachedEnd,
            )
          }

        val finishedBooks =
          if (cache.accountKey == key) {
            cache.finishedBooks.map {
              ServerFinishedBook(
                bookId = AudiobookshelfIds.bookId(it.libraryItemId),
                finishedAtMillis = it.finishedAtMillis,
              )
            }
          } else {
            emptyList()
          }

        ServerListeningStatsSnapshot(
          connected = true,
          sessions = sessions,
          finishedBooks = finishedBooks,
          bookTitles = titlesByLatest.mapValues { it.value.second },
        )
      }
      .distinctUntilChanged()

  @Synchronized
  override fun refresh(force: Boolean) {
    if (refreshJob?.isActive == true) {
      if (force) refreshRequested = true
      return
    }
    val nowMs = clock.now().toEpochMilliseconds()
    val last = lastRefreshAtMillis
    if (!force && last != null && nowMs - last < MIN_REFRESH_INTERVAL.inWholeMilliseconds) {
      return
    }
    refreshJob = scope.launch {
      do {
        refreshRequested = false
        val account = accountStore.data.first()?.takeUnless { it.needsLogin } ?: break
        try {
          listeningStatsSync.sync(account)
          lastRefreshAtMillis = clock.now().toEpochMilliseconds()
        } catch (_: IOException) {} catch (e: HttpException) {
          Logger.w(e, "Could not refresh listening stats: HTTP ${e.code()}")
        } catch (e: SerializationException) {
          Logger.w(e, "The server answered listening stats in an unexpected way")
        }
      } while (refreshRequested)
    }
  }

  internal suspend fun joinRefresh() {
    refreshJob?.join()
  }
}
