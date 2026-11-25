package de.marcely.notifsyncer.carapps

import android.content.ComponentName
import android.media.MediaMetadata
import android.media.session.MediaController
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The browse ladder against fake media apps ([FakeMediaServices], in the test APK): full
 * library, the "recent" fallback for apps that refuse strangers, refusal, paging, search on an
 * app without it, and playing an item through the browse connection's session.
 */
@RunWith(AndroidJUnit4::class)
class MediaBrowseBridgeTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val appContext = instrumentation.targetContext.applicationContext
    private val fakePackage = instrumentation.context.packageName
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val images = MediaImages(appContext) { true }
    private var bridge: MediaBrowseBridge? = null

    private fun bridgeFor(fake: String): MediaBrowseBridge =
        MediaBrowseBridge(appContext, scope, images) {
            ComponentName(fakePackage, "de.marcely.notifsyncer.carapps.FakeMediaServices\$$fake")
        }.also { bridge = it }

    private fun MediaBrowseBridge.load(parentId: String?, query: String? = null, offset: Int = 0): MediaBrowseBridge.Result {
        val latch = CountDownLatch(1)
        var result: MediaBrowseBridge.Result? = null
        instrumentation.runOnMainSync {
            browse(fakePackage, parentId, query, offset) {
                result = it
                latch.countDown()
            }
        }
        assertTrue("No answer from the fake media app", latch.await(30, TimeUnit.SECONDS))
        return result!!
    }

    @After
    fun tearDown() {
        bridge?.let { instrumentation.runOnMainSync { it.release() } }
        scope.cancel()
    }

    @Test
    fun browsesTheFullLibrary() {
        val root = bridgeFor("Open").load(parentId = null)
        assertNull(root.error)
        assertFalse(root.recentOnly)
        assertEquals(listOf("songs", "podcasts"), root.items.map { it.mediaId })
        assertTrue(root.items.all { it.browsable })
    }

    @Test
    fun longListsComeInPages() {
        val bridge = bridgeFor("Open")
        val first = bridge.load(parentId = FakeMediaServices.SONGS)
        assertEquals(100, first.items.size)
        assertTrue(first.hasMore)
        assertEquals("song0", first.items.first().mediaId)

        val rest = bridge.load(parentId = FakeMediaServices.SONGS, offset = 100)
        assertEquals(FakeMediaServices.SONG_COUNT - 100, rest.items.size)
        assertEquals(100, rest.offset)
        assertFalse(rest.hasMore)
        assertEquals("song100", rest.items.first().mediaId)
    }

    @Test
    fun appsThatRefuseStrangersStillShareRecentItems() {
        val root = bridgeFor("RecentOnly").load(parentId = null)
        assertNull(root.error)
        assertTrue(root.recentOnly)
        assertEquals(listOf("song7"), root.items.map { it.mediaId })
    }

    @Test
    fun anEmptyLibraryFallsBackToRecentItems() {
        val root = bridgeFor("EmptyForStrangers").load(parentId = null)
        assertNull(root.error)
        assertTrue(root.recentOnly)
        assertEquals(listOf("song7"), root.items.map { it.mediaId })
    }

    @Test
    fun anAlwaysEmptyLibrarySaysWhy() {
        val root = bridgeFor("AlwaysEmpty").load(parentId = null)
        assertTrue(root.items.isEmpty())
        assertTrue("Expected an explanation, got ${root.error}", root.error?.contains("only shows its library") == true)
    }

    @Test
    fun aClosedAppSaysWhy() {
        val root = bridgeFor("Closed").load(parentId = null)
        assertNotNull(root.error)
        assertTrue(root.items.isEmpty())
    }

    @Test
    fun searchWithoutSupportFailsCleanly() {
        val result = bridgeFor("Open").load(parentId = null, query = "jazz")
        assertNotNull(result.error)
    }

    @Test
    fun playsAnItemThroughTheBrowseSession() {
        val bridge = bridgeFor("Open")
        assertNull(bridge.load(parentId = null).error)

        var token: android.media.session.MediaSession.Token? = null
        instrumentation.runOnMainSync { token = bridge.sessionToken(fakePackage) }
        assertNotNull("The browse connection should expose the app's session", token)

        val failures = mutableListOf<String>()
        val media = MediaBridge(
            context = appContext,
            scope = scope,
            onStates = {},
            onFailure = { _, reason -> synchronized(failures) { failures += reason } },
            images = images,
            browseSession = { pkg -> bridge.sessionToken(pkg) }
        )
        instrumentation.runOnMainSync { media.execute(fakePackage, MediaCommandType.PLAY_ITEM, mediaId = "song3") }

        val controller = MediaController(appContext, token!!)
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var title: String? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            title = controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            if (title == "played:song3") break
            SystemClock.sleep(100)
        }
        assertEquals("played:song3", title)
        instrumentation.runOnMainSync { media.release() }
    }
}
