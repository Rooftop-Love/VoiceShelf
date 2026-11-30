package voice.features.audiobookshelf.downloads

import app.cash.molecule.RecompositionMode
import app.cash.molecule.launchMolecule
import app.cash.turbine.test
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import voice.core.audiobookshelf.ServerDownloads
import voice.core.audiobookshelf.download.ChapterDownloadState
import voice.core.common.DispatcherProvider
import voice.core.data.Book
import voice.core.data.BookContent
import voice.core.data.BookId
import voice.core.data.BookMetadata
import voice.core.data.Chapter
import voice.core.data.ChapterId
import voice.core.data.CustomMetadata
import voice.navigation.Destination
import voice.navigation.Navigator

class ChapterDownloadsViewModelTest {

  private val dispatcher = StandardTestDispatcher()
  private val bookId = BookId("abs://item/1")
  private val c1 = chapter("abs://item/1/track/1/a", "Chapter 1", size = 100)
  private val c2 = chapter("abs://item/1/track/2/b", "Chapter 2", size = 200)
  private val c3 = chapter("abs://item/1/track/3/c", "Chapter 3", size = 300)
  private val c4 = chapter("abs://item/1/track/4/d", "Chapter 4", size = 400)
  private val book =
    Book(
      content =
        BookContent(
          id = bookId,
          playbackSpeed = 1F,
          skipSilence = false,
          isActive = true,
          lastPlayedAt = Instant.fromEpochMilliseconds(0),
          addedAt = Instant.fromEpochMilliseconds(0),
          chapters = listOf(c1.id, c2.id, c3.id, c4.id),
          currentChapter = c2.id,
          positionInChapter = 0,
          gain = 0F,
          metadata =
            BookMetadata(
              name = "Dune",
              author = "Frank Herbert",
              album = null,
              title = null,
              genre = null,
              narrator = null,
              series = null,
              part = null,
              cover = null,
              fileLastModified = null,
            ),
        ),
      chapters = listOf(c1, c2, c3, c4),
      custom = CustomMetadata(bookId),
    )

  private val chapterStates =
    MutableStateFlow(
      mapOf(
        c1.id to ChapterDownloadState.Downloaded,
        c2.id to ChapterDownloadState.NotDownloaded,
        c3.id to ChapterDownloadState.NotDownloaded,
        c4.id to ChapterDownloadState.NotDownloaded,
      ),
    )
  private val serverDownloads =
    mockk<ServerDownloads>(relaxUnitFun = true) {
      every { chapterStates(bookId) } returns chapterStates
      coEvery { shouldAskForNotifications() } returns false
    }
  private val navigator = mockk<Navigator>(relaxUnitFun = true)

  @BeforeTest
  fun setUp() {
    Dispatchers.setMain(dispatcher)
  }

  @AfterTest
  fun tearDown() {
    Dispatchers.resetMain()
  }

  @Test
  fun `opens with downloaded chapters checked and preselects target chapter`() =
    runTest(dispatcher) {
      val vm = createViewModel(preselectChapterId = c3.id)

      launchViewState(vm).test {
        val state = awaitLoaded()
        assertEquals(2, state.focusIndex)
        assertEquals(
          setOf(c1.id, c3.id),
          state.chapters.filter { it.selected }.map { it.id }.toSet(),
        )
        assertEquals(1, state.toDownloadCount)
        assertEquals(300L, state.toDownloadBytes)
        assertEquals(0, state.toRemoveCount)
      }
    }

  @Test
  fun `stepper adjusts contiguous range from current without unselecting earlier chapters`() =
    runTest(dispatcher) {
      val vm = createViewModel()

      launchViewState(vm).test {
        val initial = awaitLoaded()
        assertEquals(1, initial.focusIndex)
        assertEquals(0, initial.fromCurrentCount)
        assertEquals(3, initial.remainingFromCurrent)

        vm.onIncreaseFromCurrent()
        val afterFirst = awaitItem()!!
        assertEquals(1, afterFirst.fromCurrentCount)
        assertEquals(
          setOf(c1.id, c2.id),
          afterFirst.chapters.filter { it.selected }.map { it.id }.toSet(),
        )

        vm.onIncreaseFromCurrent()
        val afterSecond = awaitItem()!!
        assertEquals(2, afterSecond.fromCurrentCount)
        assertEquals(
          setOf(c1.id, c2.id, c3.id),
          afterSecond.chapters.filter { it.selected }.map { it.id }.toSet(),
        )

        vm.onDecreaseFromCurrent()
        val afterDecrease = awaitItem()!!
        assertEquals(1, afterDecrease.fromCurrentCount)

        vm.onDecreaseFromCurrent()
        val afterZero = awaitItem()!!
        assertEquals(0, afterZero.fromCurrentCount)
        // c1 (before current) stays checked
        assertEquals(setOf(c1.id), afterZero.chapters.filter { it.selected }.map { it.id }.toSet())
      }
    }

  @Test
  fun `confirm sends selected chapters and closes sheet`() =
    runTest(dispatcher) {
      val vm = createViewModel()

      launchViewState(vm).test {
        val initial = awaitLoaded()
        assertEquals(0, initial.toDownloadCount)
        // uncheck downloaded c1, check c3 and c4
        vm.onToggleChapter(c1.id)
        vm.onToggleChapter(c3.id)
        vm.onToggleChapter(c4.id)
        runCurrent()
        val edited = expectMostRecentItem()!!
        assertEquals(2, edited.toDownloadCount)
        assertEquals(700L, edited.toDownloadBytes)
        assertEquals(1, edited.toRemoveCount)

        vm.onConfirm()
        runCurrent()

        coVerify(exactly = 1) {
          serverDownloads.setDownloadedChapters(bookId, setOf(c3.id, c4.id))
        }
        verify(exactly = 1) {
          navigator.remove(Destination.ChapterDownloads(bookId, null))
        }
      }
    }

  private fun createViewModel(preselectChapterId: ChapterId? = null) =
    ChapterDownloadsViewModel(
      bookRepository = mockk { every { flow(bookId) } returns flowOf(book) },
      serverDownloads = serverDownloads,
      navigator = navigator,
      dispatcherProvider = DispatcherProvider(dispatcher, dispatcher, dispatcher),
      bookId = bookId,
      preselectChapterId = preselectChapterId,
    )

  private fun TestScope.launchViewState(vm: ChapterDownloadsViewModel) =
    backgroundScope.launchMolecule(RecompositionMode.Immediate) { vm.viewState() }

  private suspend fun app.cash.turbine.ReceiveTurbine<ChapterDownloadsViewState?>.awaitLoaded():
    ChapterDownloadsViewState {
    while (true) {
      awaitItem()?.let {
        return it
      }
    }
  }

  private fun chapter(
    id: String,
    name: String,
    size: Long,
  ) =
    Chapter(
      id = ChapterId(id),
      name = name,
      duration = 60_000,
      fileLastModified = Instant.fromEpochMilliseconds(0),
      fileSize = size,
      markData = emptyList(),
    )
}
