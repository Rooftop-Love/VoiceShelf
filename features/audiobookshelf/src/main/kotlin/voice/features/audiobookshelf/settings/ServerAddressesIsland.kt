@file:OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalMaterial3Api::class)

package voice.features.audiobookshelf.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue.Expanded
import androidx.compose.material3.SheetValue.Hidden
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.retain.retain
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesTo
import voice.core.audiobookshelf.AddAddressResult
import voice.core.audiobookshelf.ServerAddressItem
import voice.core.common.rootGraphAs
import voice.core.strings.R as StringsR
import voice.core.ui.R as UiR
import voice.core.ui.VoiceTheme

@ContributesTo(AppScope::class)
interface ServerAddressesGraph {
  val serverAddressesViewModel: ServerAddressesViewModel
}

@Composable
internal fun ServerAddressesIsland() {
  if (LocalInspectionMode.current) return
  val viewModel = retain {
    rootGraphAs<ServerAddressesGraph>().serverAddressesViewModel
  }
  val viewState = viewModel.viewState()
  ServerAddressesIsland(
    viewState = viewState,
    onAddClick = viewModel::onAddClick,
    onDismissAdd = viewModel::onDismissAdd,
    onClearError = viewModel::onClearError,
    onAdd = viewModel::onAdd,
    onRemove = viewModel::onRemove,
  )
}

@Composable
internal fun ServerAddressesIsland(
  viewState: ServerAddressesViewState,
  onAddClick: () -> Unit,
  onDismissAdd: () -> Unit,
  onClearError: () -> Unit,
  onAdd: (String) -> Unit,
  onRemove: (String) -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  Island(title = stringResource(StringsR.string.voiceshelf_server_addresses_title)) {
    Text(
      text = stringResource(StringsR.string.voiceshelf_server_addresses_summary),
      style = MaterialTheme.typography.bodyMedium,
      color = colors.onSurfaceVariant,
    )
    if (viewState.addresses.isNotEmpty()) {
      Spacer(Modifier.height(12.dp))
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        viewState.addresses.forEach { item ->
          AddressRow(
            item = item,
            onRemove = { onRemove(item.url) },
          )
        }
      }
    }
    Spacer(Modifier.height(12.dp))
    FilledTonalButton(
      onClick = onAddClick,
      shapes = ButtonDefaults.shapes(),
      modifier = Modifier.fillMaxWidth(),
    ) {
      Icon(
        painter = painterResource(UiR.drawable.ic_add),
        contentDescription = null,
        modifier = Modifier.size(ButtonDefaults.IconSize),
      )
      Spacer(Modifier.width(ButtonDefaults.IconSpacing))
      Text(stringResource(StringsR.string.voiceshelf_server_address_add))
    }
  }
  if (viewState.showAddSheet) {
    AddAddressSheet(
      adding = viewState.adding,
      error = viewState.error,
      onDismiss = onDismissAdd,
      onClearError = onClearError,
      onAdd = onAdd,
    )
  }
}

@Composable
private fun AddressRow(
  item: ServerAddressItem,
  onRemove: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val containerColor = if (item.inUse) colors.secondaryContainer else colors.surfaceContainerHigh
  val contentColor = if (item.inUse) colors.onSecondaryContainer else colors.onSurface
  val supportingColor =
    if (item.inUse) colors.onSecondaryContainer.copy(alpha = 0.8f) else colors.onSurfaceVariant
  val supportingText =
    when {
      item.isSignInAddress && item.inUse ->
        "${stringResource(StringsR.string.voiceshelf_server_address_sign_in)} · ${
          stringResource(StringsR.string.voiceshelf_server_address_in_use)
        }"
      item.isSignInAddress -> stringResource(StringsR.string.voiceshelf_server_address_sign_in)
      item.inUse -> stringResource(StringsR.string.voiceshelf_server_address_in_use)
      else -> null
    }
  Row(
    modifier =
      Modifier.fillMaxWidth()
        .background(containerColor, MaterialTheme.shapes.largeIncreased)
        .padding(
          start = 16.dp,
          top = 12.dp,
          bottom = 12.dp,
          end = if (item.isSignInAddress) 16.dp else 4.dp,
        ),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Icon(
      painter =
        painterResource(if (item.inUse) UiR.drawable.ic_check_circle else UiR.drawable.ic_dns),
      contentDescription = null,
      tint = contentColor,
    )
    Spacer(Modifier.width(12.dp))
    Column(Modifier.weight(1F)) {
      Text(
        text = item.name,
        style = MaterialTheme.typography.bodyLarge,
        color = contentColor,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      if (supportingText != null) {
        Text(
          text = supportingText,
          style = MaterialTheme.typography.bodyMedium,
          color = supportingColor,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }
    }
    if (!item.isSignInAddress) {
      IconButton(onClick = onRemove) {
        Icon(
          painter = painterResource(UiR.drawable.ic_delete),
          contentDescription = stringResource(StringsR.string.voiceshelf_server_address_remove),
          tint = contentColor,
        )
      }
    }
  }
}

@Composable
private fun AddAddressSheet(
  adding: Boolean,
  error: AddAddressResult?,
  onDismiss: () -> Unit,
  onClearError: () -> Unit,
  onAdd: (String) -> Unit,
) {
  val sheetState =
    rememberBottomSheetState(
      initialValue = Hidden,
      enabledValues = setOf(Hidden, Expanded),
    )
  var address by rememberSaveable { mutableStateOf("") }
  val focusRequester = remember { FocusRequester() }
  LaunchedEffect(focusRequester) { focusRequester.requestFocus() }

  ModalBottomSheet(
    onDismissRequest = { if (!adding) onDismiss() },
    sheetState = sheetState,
  ) {
    Column(
      modifier =
        Modifier.fillMaxWidth()
          .verticalScroll(rememberScrollState())
          .navigationBarsPadding()
          .padding(start = 24.dp, end = 24.dp, bottom = 16.dp),
    ) {
      Text(
        text = stringResource(StringsR.string.voiceshelf_server_address_add),
        style = MaterialTheme.typography.headlineSmallEmphasized,
      )
      Spacer(Modifier.height(16.dp))
      OutlinedTextField(
        modifier = Modifier.fillMaxWidth().focusRequester(focusRequester),
        value = address,
        onValueChange = {
          address = it
          onClearError()
        },
        enabled = !adding,
        singleLine = true,
        label = { Text(stringResource(StringsR.string.voiceshelf_server_address_field)) },
        placeholder = { Text("192.168.1.10:13378") },
        isError = error != null,
        supportingText =
          error?.let {
            {
              Text(
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                text = it.message(),
              )
            }
          },
        keyboardOptions =
          KeyboardOptions(
            keyboardType = KeyboardType.Uri,
            imeAction = ImeAction.Done,
            autoCorrectEnabled = false,
            capitalization = KeyboardCapitalization.None,
          ),
        keyboardActions =
          KeyboardActions(
            onDone = {
              if (address.isNotBlank() && !adding) onAdd(address)
            },
          ),
      )
      Spacer(Modifier.height(20.dp))
      Button(
        onClick = { onAdd(address) },
        enabled = address.isNotBlank() && !adding,
        shapes = ButtonDefaults.shapes(),
        modifier = Modifier.fillMaxWidth().heightIn(min = ButtonDefaults.MediumContainerHeight),
      ) {
        if (adding) {
          LoadingIndicator(Modifier.size(24.dp), color = LocalContentColor.current)
        } else {
          Text(stringResource(StringsR.string.common_action_add))
        }
      }
    }
  }
}

@Composable
private fun AddAddressResult.message(): String =
  when (this) {
    AddAddressResult.NotFound ->
      stringResource(StringsR.string.voiceshelf_server_address_error_not_found)
    AddAddressResult.OtherServer ->
      stringResource(StringsR.string.voiceshelf_server_address_error_other_server)
    AddAddressResult.AlreadyAdded ->
      stringResource(StringsR.string.voiceshelf_server_address_error_already_added)
    AddAddressResult.CertificateNotTrusted ->
      stringResource(StringsR.string.voiceshelf_server_address_error_certificate)
    AddAddressResult.Added -> ""
  }

@Composable
@Preview
private fun ServerAddressesIslandPreview() {
  VoiceTheme {
    ServerAddressesIsland(
      viewState =
        ServerAddressesViewState(
          addresses =
            listOf(
              ServerAddressItem(
                url = "https://abs.example.com/",
                name = "abs.example.com",
                isSignInAddress = true,
                inUse = false,
              ),
              ServerAddressItem(
                url = "http://192.168.1.10:13378/",
                name = "192.168.1.10:13378",
                isSignInAddress = false,
                inUse = true,
              ),
            ),
        ),
      onAddClick = {},
      onDismissAdd = {},
      onClearError = {},
      onAdd = {},
      onRemove = {},
    )
  }
}
