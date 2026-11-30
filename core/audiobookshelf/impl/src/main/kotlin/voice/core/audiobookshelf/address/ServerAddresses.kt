package voice.core.audiobookshelf.address

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.audiobookshelfJson
import voice.core.audiobookshelf.login.isLocalHost
import voice.core.logging.api.Logger

private val PROBE_COOLDOWN = 5.seconds

@SingleIn(AppScope::class)
@Inject
internal class ServerAddresses(
  private val accountStore: AccountStore,
  private val store: ServerAddressesStore,
  okHttpClient: OkHttpClient,
) {

  internal constructor(
    accountStore: AccountStore,
    okHttpClient: OkHttpClient,
  ) : this(accountStore, ServerAddressesStore(), okHttpClient)

  private data class Active(
    val loginUrl: String,
    val url: String,
  )

  private val probeClient = okHttpClient.newBuilder().callTimeout(3, TimeUnit.SECONDS).build()

  private val scope =
    CoroutineScope(
      SupervisorJob() +
        Dispatchers.IO +
        CoroutineExceptionHandler { _, throwable ->
          Logger.w(throwable, "Probing server addresses failed")
        },
    )
  private val mutex = Mutex()
  private val active = MutableStateFlow<Active?>(null)
  private var lastProbeMark: TimeMark? = null

  fun activeUrl(account: Account): String {
    return active.value?.takeIf { it.loginUrl == account.serverUrl }?.url ?: account.serverUrl
  }

  val activeUrlChanges: Flow<String?> = active.map { it?.url }.distinctUntilChanged()

  suspend fun alternates(account: Account): List<String> {
    val stored = store.data.first()
    return if (stored.loginUrl == account.serverUrl) stored.alternates else emptyList()
  }

  fun isKnownUrl(
    url: String,
    account: Account,
  ): Boolean {
    if (url.startsWith(account.serverUrl)) return true
    val current = active.value?.takeIf { it.loginUrl == account.serverUrl }?.url
    if (current != null && url.startsWith(current)) return true
    val stored = runBlocking { store.data.first() }
    return stored.loginUrl == account.serverUrl && stored.alternates.any { url.startsWith(it) }
  }

  suspend fun probe(force: Boolean = true): String? = mutex.withLock {
    val account = accountStore.data.first()?.takeUnless { it.needsLogin } ?: return@withLock null
    val loginUrl = account.serverUrl
    if (!force && lastProbeMark?.let { it.elapsedNow() < PROBE_COOLDOWN } == true) {
      return@withLock activeUrl(account)
    }
    val alts = alternates(account)
    if (alts.isEmpty()) {
      active.value = Active(loginUrl, loginUrl)
      lastProbeMark = TimeSource.Monotonic.markNow()
      return@withLock loginUrl
    }
    val candidates = listOf(loginUrl) + alts
    val reachable = coroutineScope {
      candidates.map { url -> async(Dispatchers.IO) { url to ping(url) } }.awaitAll()
    }
      .filter { it.second }
      .mapTo(mutableSetOf()) { it.first }
    lastProbeMark = TimeSource.Monotonic.markNow()
    val picked = pickAddress(candidates, reachable) ?: return@withLock null
    active.value = Active(loginUrl, picked)
    picked
  }

  private suspend fun probeQuietly() {
    @Suppress("RETURN_VALUE_NOT_USED") probe()
  }

  fun probeAsync() {
    scope.launch { probeQuietly() }
  }

  fun probeBlocking(): String? = runBlocking { probe(force = false) }

  private fun ping(url: String): Boolean {
    val request = Request.Builder().url("${url}ping").get().build()
    return try {
      probeClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) return false
        val body = response.body.string()
        audiobookshelfJson.decodeFromString<PingResponse>(body).success
      }
    } catch (_: IOException) {
      false
    } catch (_: SerializationException) {
      false
    }
  }
}

@Serializable private data class PingResponse(val success: Boolean = false)

internal fun pickAddress(
  candidates: List<String>,
  reachable: Set<String>,
): String? {
  val available = candidates.filter { it in reachable }
  return available.firstOrNull { url ->
    url.toHttpUrlOrNull()?.host?.let(::isLocalHost) == true
  } ?: available.firstOrNull()
}

internal fun rewrite(
  url: String,
  loginUrl: String,
  activeUrl: String,
): String {
  if (activeUrl == loginUrl || !url.startsWith(loginUrl)) return url
  return activeUrl + url.removePrefix(loginUrl)
}
