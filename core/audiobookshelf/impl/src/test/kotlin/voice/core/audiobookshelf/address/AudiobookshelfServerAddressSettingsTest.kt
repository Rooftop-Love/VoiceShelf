package voice.core.audiobookshelf.address

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import voice.core.audiobookshelf.AddAddressResult
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.http.AudiobookshelfHttp
import voice.core.audiobookshelf.login.ServerFinder

class AudiobookshelfServerAddressSettingsTest {

  private val loginServer = MockWebServer()
  private val alternateServer = MockWebServer()

  @Before
  fun setUp() {
    loginServer.start()
    alternateServer.start()
  }

  @After
  fun tearDown() {
    loginServer.close()
    alternateServer.close()
  }

  @Test
  fun `add succeeds and stores alternate when user id matches`() = runTest {
    alternateServer.dispatcher = serverDispatcher(userId = "u1")
    val loginUrl = loginServer.url("/").toString()
    val store = MemoryDataStore(StoredServerAddresses())
    val settings = settings(loginUrl = loginUrl, store = store)

    val result = settings.add(alternateServer.url("/").toString())

    assertEquals(AddAddressResult.Added, result)
    assertEquals(
      StoredServerAddresses(
        loginUrl = loginUrl,
        alternates = listOf(alternateServer.url("/").toString()),
      ),
      store.data.first(),
    )
  }

  @Test
  fun `add returns OtherServer when user id differs`() = runTest {
    alternateServer.dispatcher = serverDispatcher(userId = "u2")
    val loginUrl = loginServer.url("/").toString()
    val store = MemoryDataStore(StoredServerAddresses())
    val settings = settings(loginUrl = loginUrl, store = store)

    val result = settings.add(alternateServer.url("/").toString())

    assertEquals(AddAddressResult.OtherServer, result)
    assertEquals(StoredServerAddresses(), store.data.first())
  }

  @Test
  fun `add returns AlreadyAdded when sign-in address is entered`() = runTest {
    loginServer.dispatcher = serverDispatcher(userId = "u1")
    val loginUrl = loginServer.url("/").toString()
    val store = MemoryDataStore(StoredServerAddresses())
    val settings = settings(loginUrl = loginUrl, store = store)

    val result = settings.add(loginUrl)

    assertEquals(AddAddressResult.AlreadyAdded, result)
    assertEquals(StoredServerAddresses(), store.data.first())
  }

  private fun settings(
    loginUrl: String,
    store: MemoryDataStore<StoredServerAddresses>,
  ): AudiobookshelfServerAddressSettings {
    val accountStore =
      AccountStore(
        MemoryDataStore<Account?>(
          Account(
            serverUrl = loginUrl,
            userId = "u1",
            username = "paul",
            accessToken = "access",
            refreshToken = "refresh",
            libraryIds = listOf("lib1"),
            serverVersion = "2.37.1",
          ),
        ),
      )
    val addressStore = ServerAddressesStore(store)
    val client = OkHttpClient()
    val addresses = ServerAddresses(accountStore, addressStore, client)
    val http = AudiobookshelfHttp(accountStore, client, addresses)
    return AudiobookshelfServerAddressSettings(
      accountStore = accountStore,
      store = addressStore,
      serverAddresses = addresses,
      serverFinder = ServerFinder(http),
      http = http,
    )
  }

  private fun serverDispatcher(userId: String) =
    object : Dispatcher() {
      override fun dispatch(request: RecordedRequest): MockResponse {
        return when (request.url.encodedPath) {
          "/status" ->
            MockResponse(
              code = 200,
              body =
                """{"app":"audiobookshelf","serverVersion":"2.37.1","isInit":true,"authMethods":["local"]}""",
            )
          "/api/me" ->
            MockResponse(
              code = 200,
              body = """{"id":"$userId","username":"paul"}""",
            )
          "/ping" -> MockResponse(code = 200, body = """{"success":true}""")
          else -> MockResponse(code = 404)
        }
      }
    }
}
