package voice.core.audiobookshelf.address

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Before
import voice.core.audiobookshelf.MemoryDataStore
import voice.core.audiobookshelf.account.Account
import voice.core.audiobookshelf.account.AccountStore
import voice.core.audiobookshelf.http.AudiobookshelfHttp

class ServerAddressesTest {

  private val server = MockWebServer()

  @Before
  fun setUp() {
    server.start()
  }

  @After
  fun tearDown() {
    server.close()
  }

  @Test
  fun `pickAddress prefers local over external`() {
    val candidates = listOf("https://abs.example.com/", "http://192.168.1.10:13378/")
    val picked = pickAddress(candidates, candidates.toSet())
    assertEquals("http://192.168.1.10:13378/", picked)
  }

  @Test
  fun `pickAddress picks external when only external is reachable`() {
    val candidates = listOf("http://192.168.1.10:13378/", "https://abs.example.com/")
    val picked = pickAddress(candidates, setOf("https://abs.example.com/"))
    assertEquals("https://abs.example.com/", picked)
  }

  @Test
  fun `pickAddress returns null when none reachable`() {
    val candidates = listOf("http://192.168.1.10:13378/", "https://abs.example.com/")
    assertNull(pickAddress(candidates, emptySet()))
  }

  @Test
  fun `pickAddress keeps list order for two external addresses`() {
    val candidates = listOf("https://abs1.example.com/", "https://abs2.example.com/")
    val picked = pickAddress(candidates, candidates.toSet())
    assertEquals("https://abs1.example.com/", picked)
  }

  @Test
  fun `rewrite returns unchanged url when active equals login`() {
    val login = "https://abs.example.com/"
    val url = "https://abs.example.com/api/me"
    assertEquals(url, rewrite(url, login, login))
  }

  @Test
  fun `rewrite returns unchanged url when prefix does not match`() {
    val url = "https://other.example.com/api/me"
    assertEquals(url, rewrite(url, "https://abs.example.com/", "http://192.168.1.10:13378/"))
  }

  @Test
  fun `probe switches to reachable alternate when login port is dead`() = runTest {
    server.enqueue(MockResponse(code = 200, body = """{"success":true}"""))
    val loginUrl = "http://127.0.0.1:1/"
    val alternateUrl = server.url("/").toString()
    val account = account(serverUrl = loginUrl)
    val addresses =
      ServerAddresses(
        accountStore = AccountStore(MemoryDataStore<Account?>(account)),
        store =
          ServerAddressesStore(
            MemoryDataStore(
              StoredServerAddresses(loginUrl = loginUrl, alternates = listOf(alternateUrl)),
            ),
          ),
        okHttpClient = OkHttpClient(),
      )

    val picked = addresses.probe()

    assertEquals(alternateUrl, picked)
    assertEquals(alternateUrl, addresses.activeUrl(account))
  }

  @Test
  fun `probe ignores 200 html response from captive portal`() = runTest {
    server.enqueue(
      MockResponse(
        code = 200,
        headers = headersOf("Content-Type", "text/html"),
        body = "<html>Sign in</html>",
      ),
    )
    val loginUrl = "http://127.0.0.1:1/"
    val alternateUrl = server.url("/").toString()
    val account = account(serverUrl = loginUrl)
    val addresses =
      ServerAddresses(
        accountStore = AccountStore(MemoryDataStore<Account?>(account)),
        store =
          ServerAddressesStore(
            MemoryDataStore(
              StoredServerAddresses(loginUrl = loginUrl, alternates = listOf(alternateUrl)),
            ),
          ),
        okHttpClient = OkHttpClient(),
      )

    assertNull(addresses.probe())
    assertEquals(loginUrl, addresses.activeUrl(account))
  }

  @Test
  fun `authenticated api fails over to reachable alternate with bearer token`() = runTest {
    server.dispatcher =
      object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
          return when (request.url.encodedPath) {
            "/ping" -> MockResponse(code = 200, body = """{"success":true}""")
            "/api/me" -> MockResponse(code = 200, body = """{"id":"u1","username":"paul"}""")
            else -> MockResponse(code = 404)
          }
        }
      }
    val loginUrl = "http://127.0.0.1:1/"
    val alternateUrl = server.url("/").toString()
    val account = account(serverUrl = loginUrl)
    val accountStore = AccountStore(MemoryDataStore<Account?>(account))
    val addresses =
      ServerAddresses(
        accountStore = accountStore,
        store =
          ServerAddressesStore(
            MemoryDataStore(
              StoredServerAddresses(loginUrl = loginUrl, alternates = listOf(alternateUrl)),
            ),
          ),
        okHttpClient = OkHttpClient(),
      )
    val http = AudiobookshelfHttp(accountStore, OkHttpClient(), addresses)

    val user = http.authenticatedApi(loginUrl).me()

    assertEquals("u1", user.id)
    val pingRequest = server.takeRequest()
    assertEquals("/ping", pingRequest.url.encodedPath)
    val meRequest = server.takeRequest()
    assertEquals("/api/me", meRequest.url.encodedPath)
    assertEquals("Bearer token-123", meRequest.headers["Authorization"])
  }

  private fun account(serverUrl: String) =
    Account(
      serverUrl = serverUrl,
      userId = "u1",
      username = "paul",
      accessToken = "token-123",
      refreshToken = "refresh-123",
      libraryIds = listOf("lib1"),
      serverVersion = "2.37.1",
    )
}
