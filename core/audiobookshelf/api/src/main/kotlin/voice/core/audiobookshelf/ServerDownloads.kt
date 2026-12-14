package voice.core.audiobookshelf

import kotlinx.coroutines.flow.Flow
import voice.core.audiobookshelf.download.BookDownload
import voice.core.audiobookshelf.download.BookDownloadState
import voice.core.audiobookshelf.download.ChapterDownloadState
import voice.core.data.BookId
import voice.core.data.ChapterId

interface ServerDownloads {

  val states: Flow<Map<BookId, BookDownloadState>>

  val books: Flow<List<BookDownload>>

  val usedBytes: Flow<Long>

  val downloadOverMobileData: Flow<Boolean>

  suspend fun setDownloadOverMobileData(enabled: Boolean)

  suspend fun download(bookId: BookId)

  suspend fun remove(bookId: BookId)

  suspend fun removeAll()

  suspend fun shouldAskForNotifications(): Boolean

  suspend fun onAskedForNotifications()

  // VoiceShelf: per-chapter download state for a remote book, once stored downloads are read.
  fun chapterStates(bookId: BookId): Flow<Map<ChapterId, ChapterDownloadState>>

  // VoiceShelf: downloads newly selected chapters and removes unselected ones for a remote book.
  suspend fun setDownloadedChapters(
    bookId: BookId,
    chapterIds: Set<ChapterId>,
  )

  // VoiceShelf: retries failed files without expanding a partial download to the whole book.
  suspend fun retry(bookId: BookId)
}
