package voice.features.bookOverview.stats

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.time.toJavaInstant
import voice.core.audiobookshelf.ServerListeningStatsSnapshot
import voice.core.data.BookContent
import voice.core.data.ListeningSession
import voice.core.data.isRemote

internal enum class StatsSourceFilter {
  All,
  Audiobookshelf,
  Local,
}

internal fun mergeListeningSessions(
  roomSessions: List<ListeningSession>,
  serverStats: ServerListeningStatsSnapshot,
  filter: StatsSourceFilter = StatsSourceFilter.All,
): List<ListeningSession> {
  val localSessions = roomSessions.filter { !it.bookId.isRemote }
  val serverSessions = if (serverStats.connected) serverStats.sessions else emptyList()
  return when (filter) {
    StatsSourceFilter.All -> localSessions + serverSessions
    StatsSourceFilter.Audiobookshelf -> serverSessions
    StatsSourceFilter.Local -> localSessions
  }
}

internal fun mergeFinishes(
  roomSessions: List<ListeningSession>,
  contents: List<BookContent>,
  serverStats: ServerListeningStatsSnapshot,
  zone: ZoneId,
  filter: StatsSourceFilter = StatsSourceFilter.All,
): List<Finish> {
  val localFinishes =
    finishes(
      sessions = roomSessions.filter { !it.bookId.isRemote },
      contents = contents.filter { !it.id.isRemote },
      zone = zone,
    )
  val serverFinishes =
    if (serverStats.connected) {
      val fromProgress =
        serverStats.finishedBooks.map {
          Finish(it.bookId, Instant.ofEpochMilli(it.finishedAtMillis).atZone(zone).toLocalDate())
        }
      val fromSessions =
        serverStats.sessions
          .filter { it.reachedEnd }
          .map {
            Finish(
              it.bookId,
              Instant.ofEpochMilli(it.endedAtMillis)
                .atOffset(ZoneOffset.ofTotalSeconds(it.utcOffsetSeconds))
                .toLocalDate(),
            )
          }
      val fromMarked =
        contents
          .filter { it.id.isRemote && it.isActive }
          .mapNotNull { content ->
            val at = content.markedCompletedAt?.takeIf { content.startedBeforeMark }
            at?.let { Finish(content.id, it.toJavaInstant().atZone(zone).toLocalDate()) }
          }
      fromProgress + fromSessions + fromMarked
    } else {
      emptyList()
    }
  return when (filter) {
    StatsSourceFilter.All -> localFinishes + serverFinishes
    StatsSourceFilter.Audiobookshelf -> serverFinishes
    StatsSourceFilter.Local -> localFinishes
  }
}

internal fun hasLocalListeningData(
  roomSessions: List<ListeningSession>,
  contents: List<BookContent>,
): Boolean {
  return roomSessions.any { !it.bookId.isRemote && it.listenedMillis > 0 } ||
    contents.any {
      !it.id.isRemote && it.isActive && it.markedCompletedAt != null && it.startedBeforeMark
    }
}
