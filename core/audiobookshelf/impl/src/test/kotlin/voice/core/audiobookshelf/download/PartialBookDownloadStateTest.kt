package voice.core.audiobookshelf.download

import androidx.media3.exoplayer.offline.Download
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId

class PartialBookDownloadStateTest {

  private val bookId = BookId("abs://item/1")
  private val first = chapter("abs://item/1/track/1/a", size = 100)
  private val second = chapter("abs://item/1/track/2/b", size = 300)
  private val third = chapter("abs://item/1/track/3/c", size = 600)

  @Test
  fun `completed subset with isPartial returns Partial`() {
    val files =
      mapOf(
        first.id.value to file(Download.STATE_COMPLETED, bytes = 100),
        second.id.value to file(Download.STATE_COMPLETED, bytes = 300),
      )

    val state =
      bookDownloadState(
        chapters = listOf(first, second, third),
        files = files,
        waitingFor = null,
        isPartial = true,
      )

    assertEquals(
      BookDownloadState.Partial(downloadedChapters = 2, totalChapters = 3, bytes = 400),
      state,
    )
  }

  @Test
  fun `downloading partial subset computes progress over selected files only`() {
    val files =
      mapOf(
        first.id.value to file(Download.STATE_COMPLETED, bytes = 100),
        second.id.value to file(Download.STATE_DOWNLOADING, bytes = 100),
      )

    val state =
      bookDownloadState(
        chapters = listOf(first, second, third),
        files = files,
        waitingFor = null,
        isPartial = true,
      )

    assertEquals(
      BookDownloadState.Downloading(
        progress = 0.5F,
        downloadedBytes = 200,
        totalBytes = 400,
        waitingFor = null,
      ),
      state,
    )
  }

  @Test
  fun `failed file in partial download fails book when nothing is active`() {
    val files =
      mapOf(
        first.id.value to file(Download.STATE_COMPLETED, bytes = 100),
        second.id.value to file(Download.STATE_FAILED, bytes = 50),
      )

    val state =
      bookDownloadState(
        chapters = listOf(first, second, third),
        files = files,
        waitingFor = null,
        isPartial = true,
      )

    assertEquals(BookDownloadState.Failed, state)
  }

  @Test
  fun `all chapters completed even with isPartial returns Downloaded`() {
    val files =
      mapOf(
        first.id.value to file(Download.STATE_COMPLETED, bytes = 100),
        second.id.value to file(Download.STATE_COMPLETED, bytes = 300),
        third.id.value to file(Download.STATE_COMPLETED, bytes = 600),
      )

    val state =
      bookDownloadState(
        chapters = listOf(first, second, third),
        files = files,
        waitingFor = null,
        isPartial = true,
      )

    assertEquals(BookDownloadState.Downloaded(bytes = 1000), state)
  }

  @Test
  fun `all chapters removed with isPartial returns null`() {
    val files = mapOf(first.id.value to file(Download.STATE_REMOVING, bytes = 100))

    val state =
      bookDownloadState(
        chapters = listOf(first, second, third),
        files = files,
        waitingFor = null,
        isPartial = true,
      )

    assertNull(state)
  }

  private fun file(
    state: Int,
    bytes: Long,
  ) = FileDownload(bookId = bookId, state = state, bytesDownloaded = bytes)

  private fun chapter(
    id: String,
    size: Long,
  ) =
    Chapter(
      id = ChapterId(id),
      name = null,
      duration = 60_000,
      fileLastModified = Instant.fromEpochMilliseconds(0),
      fileSize = size,
      markData = emptyList(),
    )
}
