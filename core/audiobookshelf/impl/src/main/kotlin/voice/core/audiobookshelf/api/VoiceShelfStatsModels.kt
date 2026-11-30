package voice.core.audiobookshelf.api

import kotlinx.serialization.Serializable

internal const val PLAY_METHOD_LOCAL: Int = 3

@Serializable
internal data class ListeningSessionsResponse(
  val total: Int = 0,
  val numPages: Int = 0,
  val page: Int = 0,
  val itemsPerPage: Int = 0,
  val sessions: List<AbsListeningSession> = emptyList(),
)

@Serializable
internal data class AbsListeningSession(
  val id: String,
  val libraryItemId: String? = null,
  val episodeId: String? = null,
  val mediaType: String? = null,
  val displayTitle: String? = null,
  val displayAuthor: String? = null,
  val mediaMetadata: AbsSessionMetadata? = null,
  val timeListening: Double = 0.0,
  val startTime: Double = 0.0,
  val currentTime: Double = 0.0,
  val duration: Double = 0.0,
  val startedAt: Long = 0L,
  val updatedAt: Long = 0L,
  val date: String? = null,
)

@Serializable
internal data class AbsSessionMetadata(
  val title: String? = null,
)

@Serializable
internal data class LocalSessionRequest(
  val id: String,
  val libraryItemId: String,
  val libraryId: String? = null,
  val episodeId: String? = null,
  val mediaType: String = "book",
  val displayTitle: String? = null,
  val displayAuthor: String? = null,
  val duration: Double,
  val playMethod: Int = PLAY_METHOD_LOCAL,
  val mediaPlayer: String = "VoiceShelf",
  val startTime: Double,
  val currentTime: Double,
  val timeListening: Double,
  val startedAt: Long,
  val updatedAt: Long,
  val date: String,
  val dayOfWeek: String,
  val deviceInfo: DeviceInfo? = null,
)

@Serializable
internal data class LocalSessionsBatchRequest(
  val sessions: List<LocalSessionRequest>,
  val deviceInfo: DeviceInfo,
)

@Serializable
internal data class LocalSessionsBatchResponse(
  val results: List<LocalSessionSyncResult> = emptyList(),
)

@Serializable
internal data class LocalSessionSyncResult(
  val id: String,
  val success: Boolean = false,
  val progressSynced: Boolean = false,
  val error: String? = null,
)
