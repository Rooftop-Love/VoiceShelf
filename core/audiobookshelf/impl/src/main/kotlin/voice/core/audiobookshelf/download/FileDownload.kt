package voice.core.audiobookshelf.download

import androidx.media3.exoplayer.offline.Download
import voice.core.data.BookId
import voice.core.data.Chapter

internal fun Int.isActive(): Boolean {
  return this == Download.STATE_QUEUED ||
    this == Download.STATE_DOWNLOADING ||
    this == Download.STATE_RESTARTING
}

/** A download of one audio file of a book, as Voice last saw it. */
internal data class FileDownload(
  val bookId: BookId?,
  @param:Download.State val state: Int,
  val bytesDownloaded: Long,
)

/**
 * The download state of a book, judged by the files it has now. A book that got new files on the
 * server isn't downloaded anymore until those are. Null when none of its files are downloaded.
 */
internal fun bookDownloadState(
  chapters: List<Chapter>,
  files: Map<String, FileDownload>,
  waitingFor: WaitingFor?,
  // VoiceShelf:
  isPartial: Boolean = false,
): BookDownloadState? {
  // a stopped download is on its way out
  val tracked = chapters.map { chapter ->
    chapter to files[chapter.id.value]?.takeUnless { it.state == Download.STATE_REMOVING }
  }
  if (tracked.all { it.second == null }) return null
  if (tracked.all { it.second?.state == Download.STATE_COMPLETED }) {
    return BookDownloadState.Downloaded(bytes = tracked.sumOf { it.second!!.bytesDownloaded })
  }
  // the other files go on after one failed, the book only failed once they are done
  val active = tracked.any { (_, file) -> file != null && file.state.isActive() }
  if (!active && tracked.any { it.second?.state == Download.STATE_FAILED })
    return BookDownloadState.Failed
  // VoiceShelf:
  if (isPartial && !active) {
    val completed = tracked.filter { it.second?.state == Download.STATE_COMPLETED }
    if (completed.isNotEmpty()) {
      return BookDownloadState.Partial(
        downloadedChapters = completed.size,
        totalChapters = chapters.size,
        bytes = completed.sumOf { it.second!!.bytesDownloaded },
      )
    }
  }

  // VoiceShelf: partial downloads report progress over selected files only
  val relevant = if (isPartial) tracked.filter { it.second != null } else tracked
  val downloadedBytes = relevant.sumOf { it.second?.bytesDownloaded ?: 0L }
  val sizesKnown = relevant.all { it.first.fileSize > 0 }
  val totalBytes = if (sizesKnown) relevant.sumOf { it.first.fileSize } else 0L
  val progress =
    if (sizesKnown) {
      downloadedBytes.toFloat() / totalBytes
    } else {
      relevant.count { it.second?.state == Download.STATE_COMPLETED }.toFloat() / relevant.size
    }
  return BookDownloadState.Downloading(
    progress = progress.coerceIn(0F, 1F),
    downloadedBytes = downloadedBytes,
    totalBytes = totalBytes,
    waitingFor = waitingFor,
  )
}

// VoiceShelf:
internal fun FileDownload?.toChapterDownloadState(): ChapterDownloadState =
  when {
    this == null || state == Download.STATE_REMOVING -> ChapterDownloadState.NotDownloaded
    state == Download.STATE_COMPLETED -> ChapterDownloadState.Downloaded
    state == Download.STATE_FAILED -> ChapterDownloadState.Failed
    state.isActive() -> ChapterDownloadState.Downloading
    else -> ChapterDownloadState.NotDownloaded
  }
