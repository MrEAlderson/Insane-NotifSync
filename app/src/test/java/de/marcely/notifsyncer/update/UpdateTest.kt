package de.marcely.notifsyncer.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateTest {
    private val dispatcher = UnconfinedTestDispatcher()

    private var checkOnOpen = true
    private var latest: () -> AppRelease? = { null }
    private var fetches = 0
    private var now = 0L

    private class FakeInstaller : UpdateInstaller {
        var allowed = true
        var downloadFails = false
        val installed = mutableListOf<String>()
        override suspend fun canInstall() = allowed
        override suspend fun download(release: AppRelease, onProgress: (Float) -> Unit): File {
            if (downloadFails) throw IOException("offline")
            return File("update.apk")
        }

        override suspend fun install(apk: File, version: String) {
            installed += version
        }
    }

    private val installer = FakeInstaller()
    private val newer = AppRelease("999.0", "", "https://example.invalid/app.apk", 1)

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun viewModel() =
        UpdateViewModel("1.0", ::checkOnOpen, { fetches++; latest() }, installer, dispatcher, { now })

    @Test
    fun comparesVersionsByNumber() {
        assertTrue(UpdateChecker.isNewer("1.10", "1.9"))
        assertTrue(UpdateChecker.isNewer("v1.0.1", "1.0"))
        assertFalse(UpdateChecker.isNewer("1.0.0", "1.0"))
        assertFalse(UpdateChecker.isNewer("0.9", "1.0"))
        assertFalse(UpdateChecker.isNewer("nightly", "1.0"))
    }

    private val release = """{"tag_name":"v1.1",
        "body":"## Download\r\n| Device | File |\r\n| FYT | arm |\r\n\r\n## Changes\r\n* Add thing (abc1234)\r\n\r\n**Full Changelog**: https://x",
        "assets":[{"name":"mapping.txt","browser_download_url":"https://x/m"},
        {"name":"InsaneNotifSync-v1.1-arm64.apk","size":4,"browser_download_url":"https://x/arm64.apk"},
        {"name":"InsaneNotifSync-v1.1-arm.apk","size":5,"digest":"sha256:AB12","browser_download_url":"https://x/arm.apk"}]}"""

    @Test
    fun parsesGitHubRelease() {
        val release = UpdateChecker.parse(release, "arm")!!
        assertEquals("1.1", release.version)
        assertEquals("Changes\n• Add thing", release.notes)
        assertEquals("https://x/arm.apk", release.apkUrl)
        assertEquals("ab12", release.apkSha256)
    }

    @Test
    fun staysWithTheInstalledVariant() {
        assertEquals("https://x/arm64.apk", UpdateChecker.parse(release, "arm64")!!.apkUrl)
        assertNull(UpdateChecker.parse(release, "x86"))
    }

    @Test
    fun releaseWithoutApkIsIgnored() {
        assertNull(UpdateChecker.parse("""{"tag_name":"v2","body":null,"assets":[]}""", "arm"))
    }

    /** The updater finds an APK by the name the workflow gives it. */
    @Test
    fun workflowPublishesEveryVariant() {
        val flavors = Regex("""create\("(\w+)"\) \{\s+dimension = "abi"""")
            .findAll(File("build.gradle.kts").readText()).map { it.groupValues[1] }.toList()
        val workflow = File("../.github/workflows/build.yml").readText()
        assertEquals(listOf("arm", "arm64", "x86"), flavors)
        for (flavor in flavors) assertTrue(flavor, "InsaneNotifSync-\$VERSION-$flavor.apk#" in workflow)
    }

    @Test
    fun automaticCheckStaysSilentWhenItFails() {
        latest = { throw IOException("offline") }
        val viewModel = viewModel()
        viewModel.checkOnOpen()
        assertEquals(UpdatePhase.IDLE, viewModel.uiState.value.phase)
        assertFalse(viewModel.uiState.value.isDialogVisible)
    }

    @Test
    fun automaticCheckStaysSilentWhenUpToDate() {
        val viewModel = viewModel()
        viewModel.checkOnOpen()
        assertEquals(UpdatePhase.IDLE, viewModel.uiState.value.phase)
        assertFalse(viewModel.uiState.value.isDialogVisible)
    }

    @Test
    fun manualCheckReportsTheOutcome() {
        val viewModel = viewModel()
        viewModel.checkNow()
        assertEquals(UpdatePhase.UP_TO_DATE, viewModel.uiState.value.phase)

        latest = { throw IOException("offline") }
        viewModel.checkNow()
        assertEquals(UpdatePhase.CHECK_FAILED, viewModel.uiState.value.phase)
    }

    @Test
    fun foundUpdateOpensTheDialog() {
        latest = { newer }
        val viewModel = viewModel()
        viewModel.checkOnOpen()
        assertTrue(viewModel.uiState.value.isDialogVisible)
        assertEquals(newer, viewModel.uiState.value.release)
    }

    @Test
    fun disabledSettingOnlyStopsTheAutomaticCheck() {
        val viewModel = viewModel()
        viewModel.setCheckOnOpenEnabled(false)
        assertFalse(checkOnOpen)
        viewModel.checkOnOpen()
        assertEquals(0, fetches)
        viewModel.checkNow()
        assertEquals(1, fetches)
    }

    @Test
    fun reopeningSoonDoesNotAskAgain() {
        val viewModel = viewModel()
        viewModel.checkOnOpen()
        viewModel.checkOnOpen()
        assertEquals(1, fetches)
        now += 2 * 60 * 60_000L
        viewModel.checkOnOpen()
        assertEquals(2, fetches)
    }

    @Test
    fun installsAfterDownloading() {
        latest = { newer }
        val viewModel = viewModel()
        viewModel.checkNow()
        viewModel.installUpdate()
        assertEquals(listOf("999.0"), installer.installed)
        assertEquals(UpdatePhase.INSTALLING, viewModel.uiState.value.phase)
    }

    @Test
    fun asksForPermissionBeforeInstalling() {
        latest = { newer }
        installer.allowed = false
        val viewModel = viewModel()
        viewModel.checkNow()
        viewModel.installUpdate()
        assertEquals(UpdatePhase.NEEDS_PERMISSION, viewModel.uiState.value.phase)
        assertTrue(installer.installed.isEmpty())
    }

    @Test
    fun failedDownloadIsReported() {
        latest = { newer }
        installer.downloadFails = true
        val viewModel = viewModel()
        viewModel.checkNow()
        viewModel.installUpdate()
        assertEquals(UpdatePhase.INSTALL_FAILED, viewModel.uiState.value.phase)
    }
}
