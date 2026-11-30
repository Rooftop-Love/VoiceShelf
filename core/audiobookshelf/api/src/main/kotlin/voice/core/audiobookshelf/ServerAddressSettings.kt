package voice.core.audiobookshelf

import kotlinx.coroutines.flow.Flow

interface ServerAddressSettings {
  val addresses: Flow<List<ServerAddressItem>>

  suspend fun add(address: String): AddAddressResult

  suspend fun remove(url: String)
}

data class ServerAddressItem(
  val url: String,
  val name: String,
  val isSignInAddress: Boolean,
  val inUse: Boolean,
)

enum class AddAddressResult {
  Added,
  AlreadyAdded,
  NotFound,
  OtherServer,
  CertificateNotTrusted,
}
