package voice.core.audiobookshelf.address

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import voice.core.audiobookshelf.AddAddressResult
import voice.core.audiobookshelf.FindServerResult
import voice.core.audiobookshelf.ServerAddressItem
import voice.core.audiobookshelf.ServerAddressSettings
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.api.AbsUser
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.login.ServerFinder
import voice.core.audiobookshelf.login.serverName

@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
@Inject
public class AudiobookshelfServerAddressSettings
internal constructor(
  private val accountStore: AccountStore,
  private val store: ServerAddressesStore,
  private val serverAddresses: ServerAddresses,
  private val serverFinder: ServerFinder,
  private val http: AudiobookshelfHttp,
) : ServerAddressSettings {

  override val addresses: Flow<List<ServerAddressItem>> =
    combine(
        accountStore.data,
        store.data,
        serverAddresses.activeUrlChanges,
      ) { account, stored, _ ->
        if (account == null) return@combine emptyList()
        val alts = if (stored.loginUrl == account.serverUrl) stored.alternates else emptyList()
        val activeUrl = serverAddresses.activeUrl(account)
        (listOf(account.serverUrl) + alts).map { url ->
          ServerAddressItem(
            url = url,
            name = serverName(url),
            isSignInAddress = url == account.serverUrl,
            inUse = url == activeUrl,
          )
        }
      }
      .distinctUntilChanged()

  override suspend fun add(address: String): AddAddressResult {
    val account = accountStore.data.first() ?: return AddAddressResult.NotFound
    val found =
      when (val result = serverFinder.find(address)) {
        is FindServerResult.Found -> result.server.url
        FindServerResult.CertificateNotTrusted -> return AddAddressResult.CertificateNotTrusted
        else -> return AddAddressResult.NotFound
      }
    val stored = store.data.first()
    val currentAlternates =
      if (stored.loginUrl == account.serverUrl) stored.alternates else emptyList()
    if (found == account.serverUrl || found in currentAlternates) {
      return AddAddressResult.AlreadyAdded
    }
    val user =
      try {
        http.withToken(found, account.accessToken).me()
      } catch (e: HttpException) {
        if (e.code() != 401) return AddAddressResult.NotFound
        refreshAndFetchMe(found, account) ?: return AddAddressResult.NotFound
      } catch (_: IOException) {
        return AddAddressResult.NotFound
      } catch (_: SerializationException) {
        return AddAddressResult.NotFound
      }
    if (user.id != account.userId) return AddAddressResult.OtherServer
    store.updateData { current ->
      val alts = if (current.loginUrl == account.serverUrl) current.alternates else emptyList()
      if (found in alts) current
      else StoredServerAddresses(loginUrl = account.serverUrl, alternates = alts + found)
    }
    serverAddresses.probeAsync()
    return AddAddressResult.Added
  }

  override suspend fun remove(url: String) {
    val account = accountStore.data.first() ?: return
    if (url == account.serverUrl) return
    val wasActive = serverAddresses.activeUrl(account) == url
    store.updateData { stored ->
      if (stored.loginUrl != account.serverUrl) stored
      else stored.copy(alternates = stored.alternates - url)
    }
    if (wasActive) {
      serverAddresses.probeAsync()
    }
  }

  private suspend fun refreshAndFetchMe(
    url: String,
    account: Account,
  ): AbsUser? {
    val refreshed =
      withContext(Dispatchers.IO) {
        try {
          http.api(url).refresh(account.refreshToken).execute()
        } catch (_: IOException) {
          null
        }
      } ?: return null
    val refreshedUser = refreshed.body()?.user
    val accessToken = refreshedUser?.accessToken
    val refreshToken = refreshedUser?.refreshToken
    if (!refreshed.isSuccessful || accessToken == null || refreshToken == null) return null
    accountStore.updateData { current ->
      if (current?.serverUrl == account.serverUrl && current.userId == account.userId) {
        current.copy(accessToken = accessToken, refreshToken = refreshToken, needsLogin = false)
      } else {
        current
      }
    }
    return try {
      http.withToken(url, accessToken).me()
    } catch (_: HttpException) {
      null
    } catch (_: IOException) {
      null
    } catch (_: SerializationException) {
      null
    }
  }
}
