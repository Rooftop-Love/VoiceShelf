package voice.core.audiobookshelf.address

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.core.content.getSystemService
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import voice.core.audiobookshelf.ServerReachability
import voice.core.audiobookshelf.sync.AudiobookshelfSync
import voice.core.initializer.AppInitializer
import voice.core.logging.api.Logger

@ContributesIntoSet(AppScope::class)
@Inject
public class ServerAddressesInitializer
internal constructor(
  private val addresses: ServerAddresses,
  private val sync: AudiobookshelfSync,
) : AppInitializer {

  private val scope =
    CoroutineScope(
      SupervisorJob() +
        Dispatchers.IO +
        CoroutineExceptionHandler { _, throwable ->
          Logger.w(throwable, "Watching server address changes failed")
        },
    )

  private var validatedNetwork: Network? = null

  override fun onAppStart(application: Application) {
    addresses.probeAsync()
    registerNetworkCallback(application)
    scope.launch {
      addresses.activeUrlChanges.drop(1).collect { url ->
        if (url != null && sync.reachability.value != ServerReachability.Reachable) {
          sync.sync(force = true)
        }
      }
    }
  }

  private fun registerNetworkCallback(application: Application) {
    val connectivityManager = application.getSystemService<ConnectivityManager>() ?: return
    connectivityManager.registerDefaultNetworkCallback(
      object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(
          network: Network,
          networkCapabilities: NetworkCapabilities,
        ) {
          val validated =
            networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
          if (validated && network != validatedNetwork) {
            validatedNetwork = network
            addresses.probeAsync()
          } else if (!validated && network == validatedNetwork) {
            validatedNetwork = null
          }
        }

        override fun onLost(network: Network) {
          if (network == validatedNetwork) validatedNetwork = null
        }
      },
    )
  }
}
