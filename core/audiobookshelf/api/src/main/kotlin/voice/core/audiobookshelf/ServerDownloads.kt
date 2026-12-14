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

  fun chapterStates(bookId: BookId): Flow<Map<ChapterId, ChapterDownloadState>>

  suspend fun setDownloadedChapters(
    bookId: BookId,
    chapterIds: Set<ChapterId>,
  )

  // product: retry keeps the selected chapters and does not download the full book.
  suspend fun retry(bookId: BookId)
}
