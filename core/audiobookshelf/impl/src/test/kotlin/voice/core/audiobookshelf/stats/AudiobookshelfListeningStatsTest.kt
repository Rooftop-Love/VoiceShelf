package voice.core.audiobookshelf.stats

import io.mockk.every
import io.mockk.mockk
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.ServerFinishedBook
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.account.Preferences
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.address.ServerAddresses
import voice.core.audiobookshelf.address.ServerAddressesStore
import voice.core.audiobookshelf.address.StoredServerAddresses
import voice.core.audiobookshelf.api.AbsUser
import voice.core.audiobookshelf.api.ListeningSessionsResponse
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.common.AppInfoProvider
import voice.core.common.DispatcherProvider
import voice.core.data.BookId

class AudiobookshelfListeningStatsTest {

  private val server = MockWebServer()
  private var now = Instant.parse("2026-11-20T12:00:00Z")
  private val accountStore = MemoryDataStore<Account?>(null)
  private val statsStore = MemoryDataStore(AbsStatsCache())
  private val pendingStore = MemoryDataStore<List<PendingLocalSession>>(emptyList())
  private lateinit var account: Account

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
  fun `signed out emits disconnected empty snapshot`() = runTest {
    statsStore.updateData {
      AbsStatsCache(
        accountKey = account.accountKey,
        sessions =
          mapOf(
            "s1" to
              CachedAbsSession(
                id = "s1",
                libraryItemId = "item-1",
                startedAtMillis = 1_700_000_000_000L,
                endedAtMillis = 1_700_000_060_000L,
                listenedMillis = 60_000L,
                updatedAtMillis = 1_700_000_060_000L,
              ),
          ),
      )
    }

    val snapshot = stats().snapshot.first()

    assertFalse(snapshot.connected)
    assertTrue(snapshot.sessions.isEmpty())
    assertTrue(snapshot.finishedBooks.isEmpty())
    assertTrue(snapshot.bookTitles.isEmpty())
  }

  @Test
  fun `signed in merges cached and pending sessions without duplicate ids and ignores stale accounts`() =
    runTest {
      accountStore.updateData { account }
      val t = 1_700_000_000_000L
      statsStore.updateData {
        AbsStatsCache(
          accountKey = account.accountKey,
          sessions =
            mapOf(
              "shared" to
                CachedAbsSession(
                  id = "shared",
                  libraryItemId = "item-1",
                  title = "Old Title",
                  startedAtMillis = t,
                  endedAtMillis = t + 30_000L,
                  listenedMillis = 30_000L,
                  updatedAtMillis = t + 30_000L,
                ),
              "orphan" to
                CachedAbsSession(
                  id = "orphan",
                  libraryItemId = null,
                  title = "Removed Book",
                  startedAtMillis = t,
                  endedAtMillis = t + 60_000L,
                  listenedMillis = 60_000L,
                  updatedAtMillis = t + 60_000L,
                ),
            ),
          finishedBooks = listOf(CachedFinishedBook("item-1", t + 100_000L)),
        )
      }
      pendingStore.updateData {
        listOf(
          PendingLocalSession(
            id = "shared",
            accountKey = account.accountKey,
            libraryItemId = "item-1",
            displayTitle = "New Title",
            durationSeconds = 300.0,
            startTimeSeconds = 0.0,
            currentTimeSeconds = 45.0,
            timeListeningSeconds = 45.0,
            startedAtMillis = t,
            updatedAtMillis = t + 45_000L,
            date = "2023-11-14",
            dayOfWeek = "Tuesday",
            utcOffsetSeconds = 0,
            reachedEnd = true,
          ),
          PendingLocalSession(
            id = "other-account",
            accountKey = "https://other|u2",
            libraryItemId = "item-2",
            displayTitle = "Wrong Account",
            durationSeconds = 300.0,
            startTimeSeconds = 0.0,
            currentTimeSeconds = 60.0,
            timeListeningSeconds = 60.0,
            startedAtMillis = t,
            updatedAtMillis = t + 60_000L,
            date = "2023-11-14",
            dayOfWeek = "Tuesday",
            utcOffsetSeconds = 0,
          ),
        )
      }

      val snapshot = stats().snapshot.first()

      assertTrue(snapshot.connected)
      assertEquals(2, snapshot.sessions.size)
      val item1Session = snapshot.sessions.single { it.bookId == BookId("abs://item/item-1") }
      assertEquals(45_000L, item1Session.listenedMillis)
      assertTrue(item1Session.reachedEnd)
      val orphanSession = snapshot.sessions.single { it.bookId == BookId("abs://session/orphan") }
      assertEquals(60_000L, orphanSession.listenedMillis)
      assertEquals("New Title", snapshot.bookTitles[BookId("abs://item/item-1")])
      assertEquals("Removed Book", snapshot.bookTitles[BookId("abs://session/orphan")])
      assertEquals(
        listOf(ServerFinishedBook(BookId("abs://item/item-1"), t + 100_000L)),
        snapshot.finishedBooks,
      )
    }

  @Test
  fun `refresh throttles within 30s unless forced`() = runTest {
    accountStore.updateData { account }
    repeat(2) {
      server.enqueue(json(AbsUser(id = "user", username = "paul", mediaProgress = emptyList())))
      server.enqueue(
        json(ListeningSessionsResponse(total = 0, numPages = 1, sessions = emptyList())),
      )
    }

    val stats = stats()
    stats.refresh()
    stats.joinRefresh()
    assertEquals(2, server.requestCount)

    now += 10.seconds
    stats.refresh()
    stats.joinRefresh()
    assertEquals(2, server.requestCount)

    stats.refresh(force = true)
    stats.joinRefresh()
    assertEquals(4, server.requestCount)
  }

  private fun stats(): AudiobookshelfListeningStats {
    val accStore = AccountStore(accountStore)
    val sync =
      ListeningStatsSync(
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
        preferencesStore = PreferencesStore(MemoryDataStore(Preferences(deviceId = "d1"))),
        statsStore = AbsListeningStatsStore(statsStore),
        pendingStore = PendingSessionsStore(pendingStore),
        appInfoProvider = mockk<AppInfoProvider> { every { versionName } returns "1.0.0" },
        clock =
          object : Clock {
            override fun now() = now
          },
        zone = { ZoneOffset.UTC },
      )
    val dispatchers =
      DispatcherProvider(Dispatchers.IO, Dispatchers.IO, Dispatchers.IO, Dispatchers.IO)
    return AudiobookshelfListeningStats(
      accountStore = accStore,
      statsStore = AbsListeningStatsStore(statsStore),
      pendingStore = PendingSessionsStore(pendingStore),
      listeningStatsSync = sync,
      clock =
        object : Clock {
          override fun now() = now
        },
      zone = { ZoneOffset.UTC },
      dispatcherProvider = dispatchers,
    )
  }

  private inline fun <reified T> json(body: T) =
    MockResponse(code = 200, body = audiobookshelfJson.encodeToString(body))
}
