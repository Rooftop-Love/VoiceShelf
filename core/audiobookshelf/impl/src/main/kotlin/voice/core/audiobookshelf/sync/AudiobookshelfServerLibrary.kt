package voice.core.audiobookshelf.sync

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import voice.core.audiobookshelf.PickedLibrary
import voice.core.audiobookshelf.ServerBookEdit
import voice.core.audiobookshelf.ServerEdit
import voice.core.audiobookshelf.ServerLibrary
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.download.AudiobookshelfDownloads
import voice.core.data.BookId
import voice.core.data.isRemote
import voice.core.data.repo.BookRepository

@ContributesBinding(AppScope::class)
@Inject
class AudiobookshelfServerLibrary
internal constructor(
  private val audiobookshelfSync: AudiobookshelfSync,
  private val serverBookUpdate: ServerBookUpdate,
  accountStore: AccountStore,
  downloads: AudiobookshelfDownloads,
  bookRepository: BookRepository,
) : ServerLibrary {

  override val syncing: StateFlow<Boolean> = audiobookshelfSync.syncing

  override val reachability: StateFlow<ServerReachability> = audiobookshelfSync.reachability

  override val unavailableBooks: Flow<Set<BookId>> =
    combine(
        audiobookshelfSync.reachability,
        // VoiceShelf: any book with at least one completed file is playable offline
        downloads.booksWithCompletedFiles,
        bookRepository.flow(),
      ) { reachability, completedBooks, books ->
        if (reachability != ServerReachability.Unreachable) return@combine emptySet()
        books.filter { it.id.isRemote && it.id !in completedBooks }.map { it.id }.toSet()
      }
      .distinctUntilChanged()

  override val libraries: Flow<List<PickedLibrary>> =
    accountStore.data
      .map { account ->
        if (account == null) return@map emptyList()
        account.libraryIds.mapNotNull { id ->
          account.libraryNames[id]?.let { PickedLibrary(id, it) }
        }
      }
      .distinctUntilChanged()

  override fun sync(force: Boolean) {
    audiobookshelfSync.sync(force)
  }

  override suspend fun updateBook(
    bookId: BookId,
    edit: ServerBookEdit,
  ): ServerEdit = serverBookUpdate.update(bookId, edit)
}
