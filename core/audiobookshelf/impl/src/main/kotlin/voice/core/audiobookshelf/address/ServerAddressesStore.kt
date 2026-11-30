package voice.core.audiobookshelf.address

import android.content.Context
import androidx.datastore.core.DataStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.Serializable
import voice.core.audiobookshelf.stats.voiceShelfJsonStore

@Serializable
internal data class StoredServerAddresses(
  val loginUrl: String? = null,
  val alternates: List<String> = emptyList(),
)

@SingleIn(AppScope::class)
internal class ServerAddressesStore(store: DataStore<StoredServerAddresses>) :
  DataStore<StoredServerAddresses> by store {

  @Inject
  constructor(
    context: Context,
  ) : this(
    voiceShelfJsonStore(
      context = context,
      fileName = "serverAddresses",
      serializer = StoredServerAddresses.serializer(),
      defaultValue = StoredServerAddresses(),
    ),
  )

  internal constructor() : this(EmptyStoredServerAddresses)
}

private object EmptyStoredServerAddresses : DataStore<StoredServerAddresses> {
  override val data: Flow<StoredServerAddresses> = flowOf(StoredServerAddresses())

  override suspend fun updateData(
    transform: suspend (t: StoredServerAddresses) -> StoredServerAddresses,
  ): StoredServerAddresses = transform(StoredServerAddresses())
}
