package voice.features.audiobookshelf.downloads

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import voice.core.audiobookshelf.ServerDownloads
import voice.core.audiobookshelf.download.ChapterDownloadState
import voice.core.common.DispatcherProvider
import voice.core.common.MainScope
import voice.core.data.BookId
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.isRemote
import voice.core.data.repo.BookRepository
import voice.navigation.Destination
import voice.navigation.Navigator

@AssistedInject
class ChapterDownloadsViewModel(
  private val bookRepository: BookRepository,
  private val serverDownloads: ServerDownloads,
  private val navigator: Navigator,
  dispatcherProvider: DispatcherProvider,
  @Assisted private val bookId: BookId,
  @Assisted private val preselectChapterId: ChapterId?,
) {

  private val scope = MainScope(dispatcherProvider)
  private var initialized = false
  private var selectedIds by mutableStateOf<Set<ChapterId>>(emptySet())
  private var chaptersSnapshot: List<Chapter> = emptyList()
  private var currentIndexSnapshot = 0

  @Composable
  internal fun viewState(): ChapterDownloadsViewState? {
    val book =
      remember(bookId) {
          bookRepository.flow(bookId).onEach { stored ->
            if (stored == null) onClose()
          }
        }
        .collectAsState(initial = null)
        .value
    val chapterStates =
      remember(bookId) { serverDownloads.chapterStates(bookId) }
        .collectAsState(initial = null)
        .value
    val askForNotifications =
      produceState<Boolean?>(initialValue = null, bookId) {
          value = bookId.isRemote && serverDownloads.shouldAskForNotifications()
        }
        .value
    if (book == null || chapterStates == null || askForNotifications == null) return null

    if (!initialized) {
      val activeOnDevice =
        chapterStates
          .filterValues {
            it == ChapterDownloadState.Downloaded || it == ChapterDownloadState.Downloading
          }
          .keys
      selectedIds =
        if (preselectChapterId != null && book.chapters.any { it.id == preselectChapterId }) {
          activeOnDevice + preselectChapterId
        } else {
          activeOnDevice
        }
      initialized = true
    }

    val currentSelection = selectedIds
    val chapters = book.chapters
    val currentChapterIndex =
      chapters.indexOfFirst { it.id == book.content.currentChapter }.coerceAtLeast(0)
    chaptersSnapshot = chapters
    currentIndexSnapshot = currentChapterIndex

    val focusIndex =
      preselectChapterId?.let { id -> chapters.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
        ?: currentChapterIndex
    val fromCurrentCount =
      chapters.drop(currentChapterIndex).takeWhile { it.id in currentSelection }.size
    val remainingFromCurrent = (chapters.size - currentChapterIndex).coerceAtLeast(0)
    val allSelected = chapters.isNotEmpty() && chapters.all { it.id in currentSelection }

    val toDownloadChapters = chapters.filter { chapter ->
      val state = chapterStates[chapter.id] ?: ChapterDownloadState.NotDownloaded
      chapter.id in currentSelection &&
        (state == ChapterDownloadState.NotDownloaded || state == ChapterDownloadState.Failed)
    }
    val toRemoveCount = chapters.count { chapter ->
      val state = chapterStates[chapter.id] ?: ChapterDownloadState.NotDownloaded
      chapter.id !in currentSelection &&
        (state == ChapterDownloadState.Downloaded ||
          state == ChapterDownloadState.Downloading ||
          state == ChapterDownloadState.Failed)
    }
    val selectedChapters = chapters.filter { it.id in currentSelection }
    val selectedBytes =
      selectedChapters
        .takeIf { it.isNotEmpty() && it.all { c -> c.fileSize > 0 } }
        ?.sumOf {
          it.fileSize
        } ?: 0L
    val toDownloadBytes =
      toDownloadChapters
        .takeIf { it.isNotEmpty() && it.all { c -> c.fileSize > 0 } }
        ?.sumOf {
          it.fileSize
        } ?: 0L

    return ChapterDownloadsViewState(
      title = book.name,
      cover = book.coverUrl,
      chapters =
        chapters.mapIndexed { index, chapter ->
          ChapterDownloadItemViewState(
            id = chapter.id,
            number = index + 1,
            name = chapter.name,
            sizeBytes = chapter.fileSize,
            isCurrent = index == currentChapterIndex,
            selected = chapter.id in currentSelection,
            downloadState = chapterStates[chapter.id] ?: ChapterDownloadState.NotDownloaded,
          )
        },
      selectedCount = selectedChapters.size,
      totalCount = chapters.size,
      selectedBytes = selectedBytes,
      focusIndex = focusIndex,
      fromCurrentCount = fromCurrentCount,
      remainingFromCurrent = remainingFromCurrent,
      allSelected = allSelected,
      toDownloadCount = toDownloadChapters.size,
      toDownloadBytes = toDownloadBytes,
      toRemoveCount = toRemoveCount,
      askForNotifications = askForNotifications,
    )
  }

  internal fun onToggleChapter(chapterId: ChapterId) {
    selectedIds = if (chapterId in selectedIds) selectedIds - chapterId else selectedIds + chapterId
  }

  internal fun onIncreaseFromCurrent() {
    val nextId =
      chaptersSnapshot.drop(currentIndexSnapshot).firstOrNull { it.id !in selectedIds }?.id
        ?: return
    selectedIds = selectedIds + nextId
  }

  internal fun onDecreaseFromCurrent() {
    val count = chaptersSnapshot.drop(currentIndexSnapshot).takeWhile { it.id in selectedIds }.size
    if (count <= 0) return
    val lastInRun = chaptersSnapshot[currentIndexSnapshot + count - 1].id
    selectedIds = selectedIds - lastInRun
  }

  internal fun onSelectAll() {
    selectedIds = chaptersSnapshot.mapTo(mutableSetOf()) { it.id }
  }

  internal fun onClearAll() {
    selectedIds = emptySet()
  }

  internal fun onConfirm() {
    val targetIds = selectedIds
    scope.launch {
      serverDownloads.setDownloadedChapters(bookId, targetIds)
    }
    onClose()
  }

  internal fun onAskedForNotifications() {
    scope.launch {
      serverDownloads.onAskedForNotifications()
    }
  }

  internal fun onClose() {
    navigator.remove(Destination.ChapterDownloads(bookId, preselectChapterId))
  }

  @AssistedFactory
  interface Factory {
    fun create(
      bookId: BookId,
      preselectChapterId: ChapterId?,
    ): ChapterDownloadsViewModel
  }
}

@Immutable
internal data class ChapterDownloadsViewState(
  val title: String,
  val cover: String?,
  val chapters: List<ChapterDownloadItemViewState>,
  val selectedCount: Int,
  val totalCount: Int,
  val selectedBytes: Long,
  val focusIndex: Int,
  val fromCurrentCount: Int,
  val remainingFromCurrent: Int,
  val allSelected: Boolean,
  val toDownloadCount: Int,
  val toDownloadBytes: Long,
  val toRemoveCount: Int,
  val askForNotifications: Boolean,
)

@Immutable
internal data class ChapterDownloadItemViewState(
  val id: ChapterId,
  val number: Int,
  val name: String?,
  val sizeBytes: Long,
  val isCurrent: Boolean,
  val selected: Boolean,
  val downloadState: ChapterDownloadState,
)
