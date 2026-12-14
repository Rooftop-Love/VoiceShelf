package voice.core.audiobookshelf.stats

import io.mockk.every
import io.mockk.mockk
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.Preferences
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.address.ServerAddresses
import voice.core.audiobookshelf.address.ServerAddressesStore
import voice.core.audiobookshelf.address.StoredServerAddresses
import voice.core.audiobookshelf.api.AbsListeningSession
import voice.core.audiobookshelf.api.AbsMediaProgress
import voice.core.audiobookshelf.api.AbsSessionMetadata
import voice.core.audiobookshelf.api.ListeningSessionsResponse
import voice.core.audiobookshelf.api.LocalSessionSyncResult
import voice.core.audiobookshelf.api.LocalSessionsBatchRequest
import voice.core.audiobookshelf.api.LocalSessionsBatchResponse
import voice.core.audiobookshelf.api.PLAY_METHOD_LOCAL
import voice.core.audiobookshelf.api.PlaybackSessionResponse
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.sync.chapters
import voice.core.audiobookshelf.sync.item
import voice.core.audiobookshelf.sync.toBookContent
import voice.core.audiobookshelf.sync.track
import voice.core.common.AppInfoProvider
import voice.core.data.Book
import voice.core.data.CustomMetadata

class ListeningStatsSyncTest {

  private val server = MockWebServer()
  private lateinit var account: Account
  private var now = Instant.parse("2026-11-20T12:00:00Z")
  private val statsStore = MemoryDataStore(AbsStatsCache())
  private val pendingStore = MemoryDataStore<List<PendingLocalSession>>(emptyList())
  private val preferencesStore = MemoryDataStore(Preferences(deviceId = "device-1"))

  @Before
  fun setUp() {
    server.start()
    account =
      Account(
        serverUrl = server.url("/").toString(),
        userId = "user",
        username = "paul",
        accessToken = "access",
        refreshToken = "refresh",
        libraryIds = listOf("library"),
        serverVersion = "2.37.1",
      )
  }

  @After
  fun tearDown() {
    server.close()
  }

  @Test
  fun `initial backfill pages through all sessions and extracts finished books`() = runTest {
    val page0 =
      List(100) { index ->
        absSession(
          id = "s-$index",
          itemId = "item-$index",
          title = "Book $index",
          startedAt = 1_700_000_000_000L + index * 10_000L,
          timeListening = 60.0,
        )
      }
    val page1 =
      listOf(
        absSession(
          id = "s-100",
          itemId = "item-100",
          title = null,
          metadataTitle = "Metadata Title",
          startedAt = 1_700_000_000_000L,
          timeListening = 120.0,
        ),
      )
    server.enqueue(
      json(
        ListeningSessionsResponse(
          total = 101,
          numPages = 2,
          page = 0,
          itemsPerPage = 100,
          sessions = page0,
        ),
      ),
    )
    server.enqueue(
      json(
        ListeningSessionsResponse(
          total = 101,
          numPages = 2,
          page = 1,
          itemsPerPage = 100,
          sessions = page1,
        ),
      ),
    )

    val progress =
      listOf(
        AbsMediaProgress(
          libraryItemId = "item-1",
          isFinished = true,
          finishedAt = 1_700_005_000_000L,
        ),
        AbsMediaProgress(
          libraryItemId = "item-2",
          isFinished = false,
          finishedAt = 1_700_005_000_000L,
        ),
        AbsMediaProgress(
          libraryItemId = "pod-1",
          episodeId = "ep-1",
          isFinished = true,
          finishedAt = 1_700_005_000_000L,
        ),
      )

    sync().sync(account, progress)

    val cache = statsStore.data.first()
    assertEquals(101, cache.sessions.size)
    assertTrue(cache.fullSyncCompleted)
    assertEquals(101, cache.lastServerTotal)
    assertEquals("Metadata Title", cache.sessions["s-100"]?.title)
    assertEquals(listOf(CachedFinishedBook("item-1", 1_700_005_000_000L)), cache.finishedBooks)
    assertEquals(2, server.requestCount)
  }

  @Test
  fun `incremental sync stops after page 0 when known sessions are older than overlap`() = runTest {
    val oldStart = 1_700_000_000_000L
    val oldEnd = oldStart + 60_000L
    statsStore.updateData {
      AbsStatsCache(
        accountKey = account.accountKey,
        sessions =
          mapOf(
            "old" to
              CachedAbsSession(
                id = "old",
                libraryItemId = "item-1",
                startedAtMillis = oldStart,
                endedAtMillis = oldEnd,
                listenedMillis = 60_000L,
                updatedAtMillis = oldEnd,
                utcOffsetSeconds = 0,
              ),
          ),
        fullSyncCompleted = true,
        lastFullSyncAtMillis = now.toEpochMilliseconds() - 1.hours.inWholeMilliseconds,
        lastServerTotal = 2,
        lastMaxUpdatedAtMillis = oldEnd + 10.minutes.inWholeMilliseconds,
      )
    }
    server.enqueue(
      json(
        ListeningSessionsResponse(
          total = 2,
          numPages = 2,
          page = 0,
          itemsPerPage = 100,
          sessions =
            listOf(
              absSession(
                id = "old",
                itemId = "item-1",
                startedAt = oldStart,
                updatedAt = oldEnd,
                timeListening = 60.0,
              ),
            ),
        ),
      ),
    )

    sync().sync(account, emptyList())

    assertEquals(1, server.requestCount)
  }

  @Test
  fun `server deletion triggers full reconcile and drops removed sessions`() = runTest {
    val t = 1_700_000_000_000L
    statsStore.updateData {
      AbsStatsCache(
        accountKey = account.accountKey,
        sessions =
          mapOf(
            "keep" to
              CachedAbsSession(
                "keep",
                "item-1",
                startedAtMillis = t,
                endedAtMillis = t + 60_000,
                listenedMillis = 60_000,
                updatedAtMillis = t + 60_000,
              ),
            "deleted" to
              CachedAbsSession(
                "deleted",
                "item-2",
                startedAtMillis = t,
                endedAtMillis = t + 60_000,
                listenedMillis = 60_000,
                updatedAtMillis = t + 60_000,
              ),
          ),
        fullSyncCompleted = true,
        lastFullSyncAtMillis = now.toEpochMilliseconds() - 1.hours.inWholeMilliseconds,
        lastServerTotal = 2,
        lastMaxUpdatedAtMillis = t + 60_000,
      )
    }
    server.enqueue(
      json(
        ListeningSessionsResponse(
          total = 1,
          numPages = 1,
          page = 0,
          itemsPerPage = 100,
          sessions =
            listOf(absSession(id = "keep", itemId = "item-1", startedAt = t, timeListening = 60.0)),
        ),
      ),
    )

    sync().sync(account, emptyList())

    val cache = statsStore.data.first()
    assertEquals(setOf("keep"), cache.sessions.keys)
    assertEquals(1, cache.lastServerTotal)
  }

  @Test
  fun `offline accrual merges same day, rolls over at midnight, and flushes via local-all`() =
    runTest {
      val sync = sync()
      val book = remoteBook(positionMs = 30_000)

      now = Instant.parse("2026-11-20T23:50:00Z")
      sync.recordOfflineListening(account, book, listenedMillis = 30_000L)
      now = Instant.parse("2026-11-20T23:51:00Z")
      sync.recordOfflineListening(account, book, listenedMillis = 30_000L)
      now = Instant.parse("2026-11-21T00:02:00Z")
      sync.recordOfflineListening(account, book, listenedMillis = 45_000L)

      val queued = pendingStore.data.first()
      assertEquals(2, queued.size)
      assertEquals("2026-11-20", queued[0].date)
      assertEquals("Friday", queued[0].dayOfWeek)
      assertEquals(60.0, queued[0].timeListeningSeconds)
      assertEquals("2026-11-21", queued[1].date)
      assertEquals("Saturday", queued[1].dayOfWeek)
      assertEquals(45.0, queued[1].timeListeningSeconds)
      assertNotEquals(queued[0].id, queued[1].id)

      server.enqueue(
        json(
          LocalSessionsBatchResponse(
            results = queued.map { LocalSessionSyncResult(id = it.id, success = true) },
          ),
        ),
      )
      server.enqueue(
        json(ListeningSessionsResponse(total = 0, numPages = 1, sessions = emptyList())),
      )

      sync.sync(account, emptyList())

      val batchReq = server.takeRequest(1, TimeUnit.SECONDS)!!
      assertEquals("/api/session/local-all", batchReq.url.encodedPath)
      val payload =
        audiobookshelfJson.decodeFromString<LocalSessionsBatchRequest>(batchReq.body!!.utf8())
      assertEquals(2, payload.sessions.size)
      assertTrue(payload.sessions.all { it.playMethod == PLAY_METHOD_LOCAL })
      assertTrue(pendingStore.data.first().isEmpty())
    }

  @Test
  fun `pending session updated while flush is in flight is preserved`() = runTest {
    val sync = sync()
    val book = remoteBook(positionMs = 30_000)
    sync.recordOfflineListening(account, book, listenedMillis = 30_000L)
    val initial = pendingStore.data.first().single()

    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          return when (request.url.encodedPath) {
            "/api/session/local-all" -> {
              // guard: a concurrent offline tick updates the same session during the request.
              kotlinx.coroutines.runBlocking {
                now += 10.minutes
                sync.recordOfflineListening(account, book, listenedMillis = 15_000L)
              }
              json(
                LocalSessionsBatchResponse(
                  listOf(LocalSessionSyncResult(initial.id, success = true)),
                ),
              )
            }
            "/api/me/listening-sessions" ->
              json(ListeningSessionsResponse(total = 0, numPages = 1, sessions = emptyList()))
            else -> MockResponse(code = 404)
          }
        }
      }

    sync.sync(account, emptyList())

    val remaining = pendingStore.data.first()
    assertEquals(1, remaining.size)
    assertEquals(initial.id, remaining.single().id)
    assertEquals(45.0, remaining.single().timeListeningSeconds)
  }

  @Test
  fun `flush falls back from local-all to local and then legacy play endpoints on 404`() = runTest {
    val sync = sync()
    sync.recordOfflineListening(account, remoteBook(positionMs = 30_000), listenedMillis = 30_000L)
    val queued = pendingStore.data.first().single()

    server.enqueue(MockResponse(code = 404)) // local-all unsupported
    server.enqueue(MockResponse(code = 404)) // local unsupported
    server.enqueue(json(PlaybackSessionResponse(id = "legacy-sid")))
    server.enqueue(MockResponse(code = 200)) // sync
    server.enqueue(MockResponse(code = 200)) // close
    server.enqueue(json(ListeningSessionsResponse(total = 0, numPages = 1, sessions = emptyList())))

    sync.sync(account, emptyList())

    assertEquals(
      "/api/session/local-all",
      server.takeRequest(1, TimeUnit.SECONDS)!!.url.encodedPath,
    )
    assertEquals("/api/session/local", server.takeRequest(1, TimeUnit.SECONDS)!!.url.encodedPath)
    assertEquals("/api/items/item/play", server.takeRequest(1, TimeUnit.SECONDS)!!.url.encodedPath)
    assertEquals(
      "/api/session/legacy-sid/sync",
      server.takeRequest(1, TimeUnit.SECONDS)!!.url.encodedPath,
    )
    assertEquals(
      "/api/session/legacy-sid/close",
      server.takeRequest(1, TimeUnit.SECONDS)!!.url.encodedPath,
    )
    assertTrue(pendingStore.data.first().isEmpty())
    val cachedSessions = statsStore.data.first().sessions
    assertTrue("legacy-sid" in cachedSessions)
    assertTrue(queued.id !in cachedSessions)
  }

  @Test
  fun `recordLiveSession deduplicates when server returns the same session id`() = runTest {
    val sync = sync()
    val book = remoteBook(positionMs = 120_000)
    val startMs = 1_700_000_000_000L
    sync.recordLiveSession(
      account = account,
      sessionId = "live-1",
      book = book,
      startedAtMillis = startMs,
      endedAtMillis = startMs + 60_000L,
      totalListenedMillis = 60_000L,
      utcOffsetSeconds = 0,
    )

    server.enqueue(
      json(
        ListeningSessionsResponse(
          total = 1,
          numPages = 1,
          sessions =
            listOf(
              absSession(id = "live-1", itemId = "item", startedAt = startMs, timeListening = 65.0),
            ),
        ),
      ),
    )

    sync.sync(account, emptyList())

    val cache = statsStore.data.first()
    assertEquals(1, cache.sessions.size)
    assertEquals(65_000L, cache.sessions["live-1"]?.listenedMillis)
    assertTrue(cache.sessions["live-1"]?.reachedEnd == true)
  }

  @Test
  fun `clear wipes both cached stats and pending offline queue`() = runTest {
    val sync = sync()
    sync.recordOfflineListening(account, remoteBook(positionMs = 30_000), 30_000L)
    statsStore.updateData {
      AbsStatsCache(accountKey = account.accountKey, fullSyncCompleted = true)
    }

    sync.clear()

    assertEquals(AbsStatsCache(), statsStore.data.first())
    assertTrue(pendingStore.data.first().isEmpty())
  }

  private fun sync(): ListeningStatsSync {
    val accStore = AccountStore(MemoryDataStore(account))
    return ListeningStatsSync(
      http =
        AudiobookshelfHttp(
          accStore,
          OkHttpClient(),
          ServerAddresses(
            accStore,
            ServerAddressesStore(MemoryDataStore(StoredServerAddresses())),
            OkHttpClient(),
          ),
        ),
      preferencesStore = PreferencesStore(preferencesStore),
      statsStore = AbsListeningStatsStore(statsStore),
      pendingStore = PendingSessionsStore(pendingStore),
      appInfoProvider = mockk<AppInfoProvider> { every { versionName } returns "1.0.0" },
      clock =
        object : Clock {
          override fun now() = now
        },
      zone = { ZoneOffset.UTC },
    )
  }

  private fun remoteBook(positionMs: Long): Book {
    val item = item(tracks = listOf(track(1, 0.0, 120.0, "a.mp3")), id = "item")
    val chapters = item.chapters()!!
    val content = item.toBookContent(chapters, existing = null).copy(positionInChapter = positionMs)
    return Book(content, chapters, CustomMetadata(content.id))
  }

  private fun absSession(
    id: String,
    itemId: String,
    title: String? = "Book",
    metadataTitle: String? = null,
    startedAt: Long,
    updatedAt: Long = startedAt + 60_000L,
    timeListening: Double,
  ) =
    AbsListeningSession(
      id = id,
      libraryItemId = itemId,
      displayTitle = title,
      mediaMetadata = metadataTitle?.let(::AbsSessionMetadata),
      startedAt = startedAt,
      updatedAt = updatedAt,
      timeListening = timeListening,
    )

  private inline fun <reified T> json(body: T) =
    MockResponse(code = 200, body = audiobookshelfJson.encodeToString(body))
}
