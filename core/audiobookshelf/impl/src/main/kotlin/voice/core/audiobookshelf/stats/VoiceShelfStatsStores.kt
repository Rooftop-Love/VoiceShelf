package voice.core.audiobookshelf.stats

import android.content.Context
import android.os.Build
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlin.math.roundToLong
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.PreferencesStore
import voice.core.audiobookshelf.api.DeviceInfo
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.common.AppInfoProvider

internal val Account.accountKey: String
  get() = "$serverUrl|$userId"

@Serializable
internal data class AbsStatsCache(
  val accountKey: String = "",
  val sessions: Map<String, CachedAbsSession> = emptyMap(),
  val finishedBooks: List<CachedFinishedBook> = emptyList(),
  val fullSyncCompleted: Boolean = false,
  val lastFullSyncAtMillis: Long = 0L,
  val lastServerTotal: Int = 0,
  val lastMaxUpdatedAtMillis: Long = 0L,
)

@Serializable
internal data class CachedAbsSession(
  val id: String,
  val libraryItemId: String? = null,
  val title: String? = null,
  val startedAtMillis: Long,
  val endedAtMillis: Long,
  val listenedMillis: Long,
  val updatedAtMillis: Long,
  val utcOffsetSeconds: Int? = null,
  val reachedEnd: Boolean = false,
)

@Serializable
internal data class CachedFinishedBook(
  val libraryItemId: String,
  val finishedAtMillis: Long,
)

@Serializable
internal data class PendingLocalSession(
  val id: String,
  val accountKey: String,
  val libraryItemId: String,
  val libraryId: String? = null,
  val displayTitle: String? = null,
  val displayAuthor: String? = null,
  val durationSeconds: Double,
  val startTimeSeconds: Double,
  val currentTimeSeconds: Double,
  val timeListeningSeconds: Double,
  val startedAtMillis: Long,
  val updatedAtMillis: Long,
  val date: String,
  val dayOfWeek: String,
  val utcOffsetSeconds: Int,
  val reachedEnd: Boolean = false,
)

@SingleIn(AppScope::class)
internal class AbsListeningStatsStore(store: DataStore<AbsStatsCache>) :
  DataStore<AbsStatsCache> by store {

  @Inject
  constructor(
    context: Context,
  ) : this(
    voiceShelfJsonStore(
      context = context,
      fileName = "abs_listening_stats",
      serializer = AbsStatsCache.serializer(),
      defaultValue = AbsStatsCache(),
    ),
  )
}

@SingleIn(AppScope::class)
internal class PendingSessionsStore(store: DataStore<List<PendingLocalSession>>) :
  DataStore<List<PendingLocalSession>> by store {

  @Inject
  constructor(
    context: Context,
  ) : this(
    voiceShelfJsonStore(
      context = context,
      fileName = "abs_pending_sessions",
      serializer = ListSerializer(PendingLocalSession.serializer()),
      defaultValue = emptyList(),
    ),
  )
}

internal fun <T> voiceShelfJsonStore(
  context: Context,
  fileName: String,
  serializer: KSerializer<T>,
  defaultValue: T,
): DataStore<T> {
  return DataStoreFactory.create(
    corruptionHandler = ReplaceFileCorruptionHandler { defaultValue },
    serializer =
      object : Serializer<T> {
        override val defaultValue: T = defaultValue

        override suspend fun readFrom(input: InputStream): T {
          return try {
            audiobookshelfJson.decodeFromString(serializer, input.readBytes().decodeToString())
          } catch (e: SerializationException) {
            throw CorruptionException("Could not read $fileName", e)
          }
        }

        override suspend fun writeTo(
          t: T,
          output: OutputStream,
        ) {
          output.write(audiobookshelfJson.encodeToString(serializer, t).encodeToByteArray())
        }
      },
  ) {
    File(context.filesDir, "voiceshelf/$fileName.json")
  }
}

internal suspend fun PreferencesStore.getOrCreateDeviceId(): String {
  val stored = data.first().deviceId
  if (stored != null) return stored
  return updateData { preferences ->
    if (preferences.deviceId != null) preferences
    else preferences.copy(deviceId = Uuid.random().toString())
  }
    .deviceId!!
}

internal fun PendingLocalSession.toCachedSession(): CachedAbsSession {
  val listenedMillis = (timeListeningSeconds * 1000.0).roundToLong().coerceAtLeast(1L)
  val startMs = startedAtMillis.coerceAtLeast(1L)
  val endMs = updatedAtMillis.coerceAtLeast(startMs + listenedMillis)
  return CachedAbsSession(
    id = id,
    libraryItemId = libraryItemId,
    title = displayTitle?.takeIf { it.isNotBlank() },
    startedAtMillis = startMs,
    endedAtMillis = endMs,
    listenedMillis = listenedMillis,
    updatedAtMillis = maxOf(updatedAtMillis, endMs),
    utcOffsetSeconds = utcOffsetSeconds,
    reachedEnd = reachedEnd,
  )
}

internal fun voiceShelfDeviceInfo(
  appInfoProvider: AppInfoProvider,
  deviceId: String,
): DeviceInfo =
  DeviceInfo(
    clientName = "VoiceShelf",
    clientVersion = appInfoProvider.versionName,
    manufacturer = Build.MANUFACTURER.orEmpty(),
    model = Build.MODEL.orEmpty(),
    sdkVersion = Build.VERSION.SDK_INT,
    deviceId = deviceId,
  )
