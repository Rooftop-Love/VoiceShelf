package voice.features.audiobookshelf.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.launch
import voice.core.audiobookshelf.AddAddressResult
import voice.core.audiobookshelf.ServerAddressItem
import voice.core.audiobookshelf.ServerAddressSettings
import voice.core.common.DispatcherProvider
import voice.core.common.MainScope

@Inject
class ServerAddressesViewModel(
  private val settings: ServerAddressSettings,
  dispatcherProvider: DispatcherProvider,
) {

  private val scope = MainScope(dispatcherProvider)
  private var showAddSheet by mutableStateOf(false)
  private var adding by mutableStateOf(false)
  private var error by mutableStateOf<AddAddressResult?>(null)

  @Composable
  internal fun viewState(): ServerAddressesViewState {
    val addresses by remember { settings.addresses }.collectAsState(initial = emptyList())
    return ServerAddressesViewState(
      addresses = addresses,
      showAddSheet = showAddSheet,
      adding = adding,
      error = error,
    )
  }

  internal fun onAddClick() {
    error = null
    showAddSheet = true
  }

  internal fun onDismissAdd() {
    if (adding) return
    showAddSheet = false
    error = null
  }

  internal fun onClearError() {
    if (error != null) error = null
  }

  internal fun onAdd(address: String) {
    if (adding) return
    val trimmed = address.trim()
    if (trimmed.isEmpty()) return
    adding = true
    error = null
    scope.launch {
      try {
        when (val result = settings.add(trimmed)) {
          AddAddressResult.Added -> {
            showAddSheet = false
            error = null
          }
          else -> error = result
        }
      } finally {
        adding = false
      }
    }
  }

  internal fun onRemove(url: String) {
    scope.launch {
      settings.remove(url)
    }
  }
}

internal data class ServerAddressesViewState(
  val addresses: List<ServerAddressItem>,
  val showAddSheet: Boolean = false,
  val adding: Boolean = false,
  val error: AddAddressResult? = null,
)
