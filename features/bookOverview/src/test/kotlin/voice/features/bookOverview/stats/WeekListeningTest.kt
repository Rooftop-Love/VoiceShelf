package voice.features.bookOverview.stats

import app.cash.turbine.test
import io.mockk.every
import io.mockk.mockk
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import voice.core.audiobookshelf.ServerListeningStats
import voice.core.audiobookshelf.ServerListeningStatsSnapshot
import voice.core.data.BookId
import voice.core.data.ListeningSession
import voice.core.data.repo.ListeningStatsRepo

class WeekListeningTest {

  private val monday = LocalDate.of(2026, 11, 16)
  private val sunday = LocalDate.of(2026, 11, 22)
  private var now = Instant.parse("2026-11-22T23:59:30Z")
  private val roomSessions = MutableStateFlow(listOf(session(monday, 2.hours)))
  private val serverSnapshot = MutableStateFlow(ServerListeningStatsSnapshot(connected = false))
  private val repo =
    mockk<ListeningStatsRepo> {
      every { sessions() } returns roomSessions
    }
  private val serverStats =
    mockk<ServerListeningStats> {
      every { snapshot } returns serverSnapshot
    }
  private val weekListening =
    WeekListening(
      repo = repo,
      serverStats = serverStats,
      clock =
        object : Clock {
          override fun now() = now
        },
      zone = { ZoneOffset.UTC },
      firstDayOfWeek = { DayOfWeek.MONDAY },
    )

  @Test
  fun `2 h listened by Sunday night, midnight passes, 0 min this week`() = runTest {
    weekListening.listened().test {
      assertEquals(expected = 2.hours, actual = awaitItem())
      now = Instant.parse("2026-11-23T00:00:30Z")

      assertEquals(expected = Duration.ZERO, actual = awaitItem())
    }
  }

  @Test
  fun `playback saves every few seconds, the time only changes with each whole minute`() = runTest {
    weekListening.listened().test {
      assertEquals(expected = 2.hours, actual = awaitItem())
      roomSessions.value = listOf(session(monday, 2.hours + 30.seconds))
      roomSessions.value = listOf(session(monday, 2.hours + 59.seconds))
      roomSessions.value = listOf(session(monday, 2.hours + 1.minutes + 10.seconds))

      assertEquals(expected = 2.hours + 1.minutes, actual = awaitItem())
    }
  }

  @Test
  fun `local and server sessions sum cleanly while remote room duplicates are ignored`() = runTest {
    roomSessions.value =
      listOf(
        session(monday, 1.hours, bookId = BookId("local-1")),
        session(monday, 5.hours, bookId = BookId("abs://item/1")),
      )
    serverSnapshot.value =
      ServerListeningStatsSnapshot(
        connected = true,
        sessions = listOf(session(sunday, 2.hours, bookId = BookId("abs://item/1"))),
      )

    weekListening.listened().test {
      assertEquals(expected = 3.hours, actual = awaitItem())
    }
  }

  @Test
  fun `no listening anywhere emits null while past listening emits zero`() = runTest {
    roomSessions.value = emptyList()
    serverSnapshot.value = ServerListeningStatsSnapshot(connected = true, sessions = emptyList())

    weekListening.listened().test {
      assertEquals(expected = null, actual = awaitItem())
      serverSnapshot.value =
        ServerListeningStatsSnapshot(
          connected = true,
          sessions =
            listOf(session(monday.minusWeeks(2), 1.hours, bookId = BookId("abs://item/1"))),
        )
      assertEquals(expected = Duration.ZERO, actual = awaitItem())
    }
  }

  private fun session(
    day: LocalDate,
    listened: Duration,
    bookId: BookId = BookId("local"),
  ): ListeningSession {
    val startMs =
      Instant.fromEpochSeconds(day.atTime(10, 0).toEpochSecond(ZoneOffset.UTC))
        .toEpochMilliseconds()
    return ListeningSession(
      bookId = bookId,
      startedAtMillis = startMs,
      endedAtMillis = startMs + listened.inWholeMilliseconds,
      listenedMillis = listened.inWholeMilliseconds,
      audioMillis = listened.inWholeMilliseconds,
      utcOffsetSeconds = 0,
      reachedEnd = false,
    )
  }
}
