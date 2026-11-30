package voice.core.audiobookshelf.download

import android.content.Context
import androidx.datastore.core.DataStore
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import voice.core.audiobookshelf.stats.voiceShelfJsonStore

@SingleIn(AppScope::class)
internal class PartialDownloadsStore(store: DataStore<Set<String>>) :
  DataStore<Set<String>> by store {

  @Inject
  constructor(
    context: Context,
  ) : this(
    voiceShelfJsonStore(
      context = context,
      fileName = "partialDownloads",
      serializer = SetSerializer(String.serializer()),
      defaultValue = emptySet(),
    ),
  )
}
