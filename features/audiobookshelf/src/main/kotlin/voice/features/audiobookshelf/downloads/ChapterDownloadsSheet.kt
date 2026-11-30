@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package voice.features.audiobookshelf.downloads

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue.Expanded
import androidx.compose.material3.SheetValue.Hidden
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation3.runtime.NavEntry
import coil3.compose.AsyncImage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.IntoSet
import dev.zacsweers.metro.Provides
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import voice.core.audiobookshelf.download.ChapterDownloadState
import voice.core.common.rootGraphAs
import voice.core.data.BookId
import voice.core.data.ChapterId
import voice.core.strings.R as StringsR
import voice.core.ui.CoverTheme
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme
import voice.core.ui.bookText
import voice.core.ui.rememberCoverThumbnailRequest
import voice.core.ui.segmentedShape
import voice.navigation.Destination
import voice.navigation.NavEntryProvider
import voice.navigation.OverlayNav

@ContributesTo(AppScope::class)
interface ChapterDownloadsGraph {
  val chapterDownloadsViewModelFactory: ChapterDownloadsViewModel.Factory
}

@BindingContainer
@ContributesTo(AppScope::class)
object ChapterDownloadsProvider {

  @Provides
  @IntoSet
  fun chapterDownloadsNavEntryProvider(): NavEntryProvider<*> =
    NavEntryProvider<Destination.ChapterDownloads> { key ->
      NavEntry(key, metadata = OverlayNav.overlay()) {
        ChapterDownloadsScreen(
          bookId = key.bookId,
          preselectChapterId = key.preselectChapterId,
        )
      }
    }
}

@Composable
private fun ChapterDownloadsScreen(
  bookId: BookId,
  preselectChapterId: ChapterId?,
) {
  val viewModel =
    retain(bookId.value, preselectChapterId?.value) {
      rootGraphAs<ChapterDownloadsGraph>()
        .chapterDownloadsViewModelFactory
        .create(bookId, preselectChapterId)
    }
  val viewState = viewModel.viewState() ?: return
  val context = LocalContext.current
  val notificationPermissionLauncher =
    rememberLauncherForActivityResult(
      contract = ActivityResultContracts.RequestPermission(),
      onResult = {},
    )
  CoverTheme(cover = viewState.cover) {
    val sheetState =
      rememberBottomSheetState(
        initialValue = Hidden,
        enabledValues = setOf(Hidden, Expanded),
      )
    val scope = rememberCoroutineScope()
    var closing by remember { mutableStateOf(false) }
    ModalBottomSheet(
      sheetState = sheetState,
      onDismissRequest = {
        if (!closing) {
          closing = true
          viewModel.onClose()
        }
      },
    ) {
      ChapterDownloadsContent(
        viewState = viewState,
        onToggleChapter = viewModel::onToggleChapter,
        onIncreaseFromCurrent = viewModel::onIncreaseFromCurrent,
        onDecreaseFromCurrent = viewModel::onDecreaseFromCurrent,
        onSelectAll = viewModel::onSelectAll,
        onClearAll = viewModel::onClearAll,
        onConfirm = {
          if (!closing) {
            closing = true
            if (
              viewState.toDownloadCount > 0 &&
                viewState.askForNotifications &&
                !context.canPostNotifications()
            ) {
              notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
              viewModel.onAskedForNotifications()
            }
            scope.launch {
              try {
                sheetState.hide()
              } finally {
                viewModel.onConfirm()
              }
            }
          }
        },
      )
    }
  }
}

@Composable
internal fun ChapterDownloadsContent(
  viewState: ChapterDownloadsViewState,
  onToggleChapter: (ChapterId) -> Unit,
  onIncreaseFromCurrent: () -> Unit,
  onDecreaseFromCurrent: () -> Unit,
  onSelectAll: () -> Unit,
  onClearAll: () -> Unit,
  onConfirm: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val colors = MaterialTheme.colorScheme
  Column(
    modifier = modifier.fillMaxWidth().navigationBarsPadding(),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      AsyncImage(
        modifier = Modifier.size(48.dp).clip(RoundedCornerShape(percent = 12)),
        model = rememberCoverThumbnailRequest(viewState.cover),
        placeholder = ColorPainter(colors.surfaceContainerHighest),
        error = painterResource(UiR.drawable.album_art),
        contentScale = ContentScale.Crop,
        contentDescription = null,
      )
      Spacer(Modifier.width(16.dp))
      Column(Modifier.weight(1F)) {
        Text(
          text = viewState.title,
          style = MaterialTheme.typography.titleMediumEmphasized.bookText(),
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text =
            if (viewState.selectedBytes > 0) {
              stringResource(
                StringsR.string.voiceshelf_chapter_downloads_selected_size,
                viewState.selectedCount,
                viewState.totalCount,
                Formatter.formatShortFileSize(context, viewState.selectedBytes),
              )
            } else {
              stringResource(
                StringsR.string.voiceshelf_chapter_downloads_selected,
                viewState.selectedCount,
                viewState.totalCount,
              )
            },
          style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
          color = colors.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
    Spacer(Modifier.height(12.dp))
    Surface(
      modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
      shape = MaterialTheme.shapes.largeIncreased,
      color = colors.surfaceContainerHigh,
    ) {
      Row(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          modifier = Modifier.weight(1F),
          text = stringResource(StringsR.string.voiceshelf_chapter_downloads_from_current),
          style = MaterialTheme.typography.labelLarge,
          color = colors.onSurface,
        )
        StepperIconButton(
          icon = UiR.drawable.ic_remove,
          contentDescription =
            stringResource(StringsR.string.voiceshelf_chapter_downloads_decrease),
          enabled = viewState.fromCurrentCount > 0,
          onEmit = onDecreaseFromCurrent,
        )
        Text(
          modifier = Modifier.widthIn(min = 28.dp),
          text = viewState.fromCurrentCount.toString(),
          style = MaterialTheme.typography.titleMediumEmphasized.copy(fontFeatureSettings = "tnum"),
          textAlign = TextAlign.Center,
        )
        StepperIconButton(
          icon = UiR.drawable.ic_add,
          contentDescription =
            stringResource(StringsR.string.voiceshelf_chapter_downloads_increase),
          enabled = viewState.fromCurrentCount < viewState.remainingFromCurrent,
          onEmit = onIncreaseFromCurrent,
        )
        TextButton(
          onClick = if (viewState.allSelected) onClearAll else onSelectAll,
        ) {
          Text(
            stringResource(
              if (viewState.allSelected) {
                StringsR.string.voiceshelf_chapter_downloads_clear_all
              } else {
                StringsR.string.voiceshelf_chapter_downloads_select_all
              },
            ),
          )
        }
      }
    }
    Spacer(Modifier.height(8.dp))
    val initialFirstVisibleItemIndex = (viewState.focusIndex - 1).coerceAtLeast(0)
    LazyColumn(
      modifier = Modifier.weight(1F, fill = false),
      state = rememberLazyListState(initialFirstVisibleItemIndex = initialFirstVisibleItemIndex),
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      itemsIndexed(viewState.chapters, key = { _, item -> item.id.value }) { index, chapter ->
        ChapterDownloadRow(
          item = chapter,
          shape = segmentedShape(index = index, count = viewState.chapters.size),
          onToggle = { onToggleChapter(chapter.id) },
        )
      }
    }
    Box(
      modifier =
        Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 16.dp),
    ) {
      val hasChanges = viewState.toDownloadCount > 0 || viewState.toRemoveCount > 0
      val onlyRemoving = viewState.toDownloadCount == 0 && viewState.toRemoveCount > 0
      Button(
        onClick = onConfirm,
        enabled = hasChanges,
        shapes = ButtonDefaults.shapes(),
        colors =
          if (onlyRemoving) {
            ButtonDefaults.buttonColors(
              containerColor = colors.error,
              contentColor = colors.onError,
            )
          } else {
            ButtonDefaults.buttonColors()
          },
        modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
      ) {
        Text(confirmLabel(viewState, context))
      }
    }
  }
}

@Composable
private fun ChapterDownloadRow(
  item: ChapterDownloadItemViewState,
  shape: Shape,
  onToggle: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val context = LocalContext.current
  val statusInfo = item.statusInfo()
  val sizeText =
    item.sizeBytes.takeIf { it > 0 }?.let { Formatter.formatShortFileSize(context, it) }

  Surface(
    modifier =
      Modifier.fillMaxWidth()
        .clip(shape)
        .toggleable(
          value = item.selected,
          role = Role.Checkbox,
          onValueChange = { onToggle() },
        ),
    shape = shape,
    color = colors.surfaceContainerHigh,
  ) {
    Row(
      modifier = Modifier.padding(start = 8.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
      verticalAlignment = Alignment.CenterVertically,
    ) {
      Checkbox(
        checked = item.selected,
        onCheckedChange = null,
      )
      Spacer(Modifier.width(8.dp))
      Column(Modifier.weight(1F)) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
          Text(
            modifier = Modifier.weight(1F, fill = false),
            text =
              item.name ?: stringResource(StringsR.string.playback_chapter_unnamed, item.number),
            style =
              if (item.name != null) {
                MaterialTheme.typography.bodyLarge.bookText()
              } else {
                MaterialTheme.typography.bodyLarge
              },
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
          if (item.isCurrent) {
            Surface(
              shape = MaterialTheme.shapes.small,
              color = colors.primaryContainer,
              contentColor = colors.onPrimaryContainer,
            ) {
              Text(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                text = stringResource(StringsR.string.voiceshelf_chapter_downloads_current),
                style = MaterialTheme.typography.labelSmall,
              )
            }
          }
        }
        if (sizeText != null || statusInfo != null) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
          ) {
            if (sizeText != null) {
              Text(
                text = sizeText,
                style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                color = colors.onSurfaceVariant,
              )
            }
            if (sizeText != null && statusInfo != null) {
              Text(
                text = "·",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
              )
            }
            if (statusInfo != null) {
              if (statusInfo.showDownloadedIcon) {
                Icon(
                  painter = painterResource(UiR.drawable.ic_download_done),
                  contentDescription = null,
                  tint = statusInfo.color,
                  modifier = Modifier.size(14.dp),
                )
              }
              Text(
                text = stringResource(statusInfo.textRes),
                style = MaterialTheme.typography.bodyMedium,
                color = statusInfo.color,
              )
            }
          }
        }
      }
    }
  }
}

private class StatusInfo(
  val textRes: Int,
  val color: androidx.compose.ui.graphics.Color,
  val showDownloadedIcon: Boolean = false,
)

@Composable
private fun ChapterDownloadItemViewState.statusInfo(): StatusInfo? {
  val colors = MaterialTheme.colorScheme
  return when (downloadState) {
    ChapterDownloadState.Downloaded ->
      if (selected) {
        StatusInfo(
          textRes = StringsR.string.voiceshelf_chapter_downloads_status_downloaded,
          color = colors.onSurfaceVariant,
          showDownloadedIcon = true,
        )
      } else {
        StatusInfo(
          textRes = StringsR.string.voiceshelf_chapter_downloads_status_will_remove,
          color = colors.error,
        )
      }
    ChapterDownloadState.Downloading ->
      if (selected) {
        StatusInfo(
          textRes = StringsR.string.voiceshelf_chapter_downloads_status_downloading,
          color = colors.primary,
        )
      } else {
        StatusInfo(
          textRes = StringsR.string.voiceshelf_chapter_downloads_status_will_remove,
          color = colors.error,
        )
      }
    ChapterDownloadState.Failed ->
      if (selected) {
        StatusInfo(
          textRes = StringsR.string.voiceshelf_chapter_downloads_status_will_download,
          color = colors.primary,
        )
      } else {
        StatusInfo(
          textRes = StringsR.string.voiceshelf_chapter_downloads_status_will_remove,
          color = colors.error,
        )
      }
    ChapterDownloadState.NotDownloaded ->
      if (selected) {
        StatusInfo(
          textRes = StringsR.string.voiceshelf_chapter_downloads_status_will_download,
          color = colors.primary,
        )
      } else {
        null
      }
  }
}

@Composable
private fun StepperIconButton(
  @DrawableRes icon: Int,
  contentDescription: String,
  enabled: Boolean,
  onEmit: () -> Unit,
) {
  val haptics = LocalHapticFeedback.current
  var isPressed by remember { mutableStateOf(false) }

  LaunchedEffect(isPressed, enabled, onEmit) {
    if (isPressed && enabled) {
      delay(450.milliseconds)
      while (isPressed && enabled) {
        haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        onEmit()
        delay(100.milliseconds)
      }
    }
  }

  val interactionSource = remember { MutableInteractionSource() }
  LaunchedEffect(interactionSource) {
    interactionSource.interactions.collect { interaction ->
      if (interaction is PressInteraction.Release || interaction is PressInteraction.Cancel) {
        isPressed = false
      }
    }
  }

  Box(
    modifier =
      Modifier.size(40.dp)
        .clip(CircleShape)
        .background(
          MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (enabled) 1F else 0.38F),
        )
        .combinedClickable(
          enabled = enabled,
          interactionSource = interactionSource,
          indication = ripple(bounded = true),
          onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
            onEmit()
          },
          onLongClick = { isPressed = true },
        )
        .alpha(if (enabled) 1F else 0.38F),
    contentAlignment = Alignment.Center,
  ) {
    Icon(
      painter = painterResource(icon),
      contentDescription = contentDescription,
      tint = MaterialTheme.colorScheme.onSecondaryContainer,
      modifier = Modifier.size(20.dp),
    )
  }
}

@Composable
private fun confirmLabel(
  viewState: ChapterDownloadsViewState,
  context: Context,
): String {
  val download = viewState.toDownloadCount
  val remove = viewState.toRemoveCount
  return when {
    download > 0 && remove > 0 ->
      stringResource(StringsR.string.voiceshelf_chapter_downloads_action_both, download, remove)
    download > 0 && viewState.toDownloadBytes > 0 ->
      pluralStringResource(
        StringsR.plurals.voiceshelf_chapter_downloads_action_download_size,
        download,
        download,
        Formatter.formatShortFileSize(context, viewState.toDownloadBytes),
      )
    download > 0 ->
      pluralStringResource(
        StringsR.plurals.voiceshelf_chapter_downloads_action_download,
        download,
        download,
      )
    remove > 0 ->
      pluralStringResource(
        StringsR.plurals.voiceshelf_chapter_downloads_action_remove,
        remove,
        remove,
      )
    else -> stringResource(StringsR.string.voiceshelf_chapter_downloads_action_done)
  }
}

private fun Context.canPostNotifications(): Boolean {
  return Build.VERSION.SDK_INT < 33 ||
    ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
      PackageManager.PERMISSION_GRANTED
}

@Composable
@Preview
private fun ChapterDownloadsContentPreview() {
  VoiceTheme {
    Surface {
      ChapterDownloadsContent(
        viewState =
          ChapterDownloadsViewState(
            title = "Project Hail Mary",
            cover = null,
            chapters =
              listOf(
                ChapterDownloadItemViewState(
                  id = ChapterId("1"),
                  number = 1,
                  name = "Chapter 1",
                  sizeBytes = 24_000_000,
                  isCurrent = false,
                  selected = false,
                  downloadState = ChapterDownloadState.Downloaded,
                ),
                ChapterDownloadItemViewState(
                  id = ChapterId("2"),
                  number = 2,
                  name = "Chapter 2",
                  sizeBytes = 28_000_000,
                  isCurrent = true,
                  selected = true,
                  downloadState = ChapterDownloadState.Downloaded,
                ),
                ChapterDownloadItemViewState(
                  id = ChapterId("3"),
                  number = 3,
                  name = "Chapter 3",
                  sizeBytes = 31_000_000,
                  isCurrent = false,
                  selected = true,
                  downloadState = ChapterDownloadState.NotDownloaded,
                ),
                ChapterDownloadItemViewState(
                  id = ChapterId("4"),
                  number = 4,
                  name = "Chapter 4",
                  sizeBytes = 29_000_000,
                  isCurrent = false,
                  selected = false,
                  downloadState = ChapterDownloadState.NotDownloaded,
                ),
              ),
            selectedCount = 2,
            totalCount = 4,
            selectedBytes = 59_000_000,
            focusIndex = 1,
            fromCurrentCount = 2,
            remainingFromCurrent = 3,
            allSelected = false,
            toDownloadCount = 1,
            toDownloadBytes = 31_000_000,
            toRemoveCount = 1,
            askForNotifications = false,
          ),
        onToggleChapter = {},
        onIncreaseFromCurrent = {},
        onDecreaseFromCurrent = {},
        onSelectAll = {},
        onClearAll = {},
        onConfirm = {},
      )
    }
  }
}
