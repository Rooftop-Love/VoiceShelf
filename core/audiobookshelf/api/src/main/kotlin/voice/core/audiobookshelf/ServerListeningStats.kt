package voice.core.audiobookshelf

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import voice.core.data.BookId
import voice.core.data.ListeningSession

interface ServerListeningStats {

  val snapshot: Flow<ServerListeningStatsSnapshot>

  val syncing: StateFlow<Boolean>

  fun refresh(force: Boolean = false)
}

data class ServerListeningStatsSnapshot(
  val connected: Boolean = false,
  val sessions: List<ListeningSession> = emptyList(),
  val finishedBooks: List<ServerFinishedBook> = emptyList(),
  val bookTitles: Map<BookId, String> = emptyMap(),
)

data class ServerFinishedBook(
  val bookId: BookId,
  val finishedAtMillis: Long,
)
