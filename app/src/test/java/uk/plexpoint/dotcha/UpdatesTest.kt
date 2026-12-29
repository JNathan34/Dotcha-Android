package uk.plexpoint.dotcha

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Context
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class UpdatesTest {
    private val app get() = ApplicationProvider.getApplicationContext<DotchaApp>()
    private val jobs get() = app.getSystemService(JobScheduler::class.java)
    private val sample = ByteArray(128) { it.toByte() }
    private val latest = ReleaseApk("2.0.0", 501, sample.size.toLong(),
        MessageDigest.getInstance("SHA-256").digest(sample).toHexString())
    private val token = "github_pat_" + "t".repeat(64)
    private var allow = true
    private var active = false
    private var unmetered = true
    private var time = 1000L
    private var release = latest
    private var failure: IOException? = null
    private var requests = 0
    private var downloads = 0
    private var validating = 0
    private var staged = 0
    private var committed = -1
    private var abandon = -1
    private var stagingChange: () -> Unit = {}
    private var downloadChange: () -> Unit = {}
    private var invalid = false
    private val access = object : UpdateAccess {
        var saved = ""
        override val connected get() = saved.isNotEmpty()
        override fun read() = saved
        override fun save(value: String) { saved = value }
        override fun forget() { saved = "" }
    }
    private val feed = object : UpdateFeed {
        override fun latest(token: String): ReleaseApk {
            requests++
            failure?.let { throw it }
            if (token != this@UpdatesTest.token) throw AccessRequired()
            return release
        }
        override suspend fun download(apk: ReleaseApk, token: String, target: File, onProgress: (Int) -> Unit) {
            downloads++
            downloadChange()
            copyVerified(sample.inputStream(), apk, target, onProgress)
        }
    }
    private val installer = object : UpdateInstaller {
        override fun permitted() = allow
        override fun validate(file: File, apk: ReleaseApk) {
            validating++
            assertArrayEquals(sample, file.readBytes())
            if (invalid) throw InvalidRelease()
        }
        override suspend fun stage(file: File, apk: ReleaseApk): Int {
            validate(file, apk)
            stagingChange()
            return ++staged
        }
        override fun commit(id: Int) { committed = id }
        override fun abandon(id: Int) { abandon = id }
    }

    @Test fun initialAccessDoesNotRunAJobOrWriteAnUnverifiedToken() = runBlocking {
        val state = Updates(app, feed, access, installer, this, true, { unmetered }, { !active }, { time })
        state.foreground()
        assertNull(jobs.getPendingJob(UPDATE_JOB))
        assertNull(state.automaticCheck())
        assertEquals(0, requests)
        assertNull(state.connect("unrelated credential"))
        state.connect("github_pat_" + "x".repeat(70))!!.join()
        assertEquals(UpdatePhase.Access, state.phase)
        assertFalse(access.connected)
        assertNull(jobs.getPendingJob(UPDATE_JOB))
        assertEquals(-1, committed)
    }

    @Test fun checksAnOlderAndCurrentBuildWithoutDownloadingEither() = runBlocking {
        val state = Updates(app, feed, access, installer, this, true, { unmetered }, { !active }, { time })
        release = latest.copy(version = "1.0.0")
        state.connect(token)!!.join()
        assertTrue(access.connected)
        assertTrue(state.enabled)
        assertEquals(UpdatePhase.Current, state.phase)
        val job = jobs.getPendingJob(UPDATE_JOB)!!
        assertEquals(UPDATE_INTERVAL, job.intervalMillis)
        assertTrue(job.isPersisted)
        assertTrue(job.isRequireStorageNotLow)
        @Suppress("DEPRECATION")
        assertEquals(JobInfo.NETWORK_TYPE_UNMETERED, job.networkType)
        assertNull(state.automaticCheck())
        time += UPDATE_INTERVAL
        unmetered = false
        assertNull(state.automaticCheck())
        release = latest.copy(version = BuildConfig.VERSION_NAME)
        state.checkNow()!!.join()
        assertEquals(0, downloads)
        assertEquals(2, requests)
        state.automatic(false)
        assertNull(jobs.getPendingJob(UPDATE_JOB))
        assertNull(state.automaticCheck())
        state.forget()
        assertFalse(access.connected)
        assertEquals(UpdatePhase.Setup, state.phase)
    }

    @Test fun verifiedReleaseDownloadsOnceSurvivesRelaunchAndWaitsUntilIdle() = runBlocking {
        access.save(token)
        active = true
        val first = Updates(app, feed, access, installer, this, true, { unmetered }, { !active }, { time })
        first.automaticCheck()!!.join()
        assertEquals(UpdatePhase.Ready, first.phase)
        assertEquals(latest, first.pending)
        assertEquals(100, first.progress)
        assertEquals(1, validating)
        assertEquals(-1, committed)
        val second = Updates(app, feed, access, installer, this, true, { unmetered }, { !active }, { time })
        assertEquals(latest, second.pending)
        active = false
        time += UPDATE_INTERVAL
        second.automaticCheck()!!.join()
        assertEquals(1, downloads)
        assertEquals(2, validating)
        assertEquals(1, committed)
        assertEquals(UpdatePhase.Installing, second.phase)
        second.result(555, PackageInstaller.STATUS_SUCCESS, null)
        assertEquals(UpdatePhase.Installing, second.phase)
        second.result(committed, PackageInstaller.STATUS_SUCCESS, null)
        assertEquals(UpdatePhase.Current, second.phase)
        assertNull(second.pending)
        assertFalse(File(app.noBackupFilesDir, "release.apk").exists())
    }

    @Test fun activationDuringStagingAbandonsTheUncommittedSession() = runBlocking {
        access.save(token)
        stagingChange = { active = true }
        val state = Updates(app, feed, access, installer, this, true, { unmetered }, { !active }, { time })
        state.automaticCheck()!!.join()
        assertEquals(1, abandon)
        assertEquals(-1, committed)
        assertEquals(UpdatePhase.Deferred, state.phase)
        assertEquals(latest, state.pending)
        state.forget()
        assertFalse(File(app.noBackupFilesDir, "release.apk").exists())
        assertNull(jobs.getPendingJob(UPDATE_JOB))
    }

    @Test fun scheduledIdleCheckVerifiesTheReleaseIsStillLiveBeforeInstalling() = runBlocking {
        val state = Updates(app, feed, access, installer, this, true, { unmetered }, { !active }, { time })
        state.connect(token)!!.join()
        assertEquals(UpdatePhase.Ready, state.phase)
        assertTrue(jobs.getPendingJob(IDLE_UPDATE_JOB)!!.isRequireDeviceIdle)
        active = true
        assertNull(state.automaticCheck(idle = true))
        active = false
        release = latest.copy(version = BuildConfig.VERSION_NAME)
        state.automaticCheck(idle = true)!!.join()
        assertEquals(2, requests)
        assertEquals(1, downloads)
        assertEquals(-1, committed)
        assertNull(state.pending)
        assertEquals(UpdatePhase.Current, state.phase)
    }

    @Test fun appWaitsForIdleAndReusesTheVerifiedDownloadBeforeTheNextPeriod() = runBlocking {
        val state = Updates(app, feed, access, installer, this, true, { unmetered }, { !active }, { time })
        state.connect(token)!!.join()
        assertNull(state.automaticCheck())
        state.automaticCheck(idle = true)!!.join()
        assertEquals(1, committed)
        assertEquals(1, downloads)
        assertEquals(UpdatePhase.Installing, state.phase)
    }

    @Test fun switchingToMeteredDataCancelsAnAutomaticDownload() = runBlocking {
        access.save(token)
        downloadChange = { unmetered = false }
        val state = Updates(app, feed, access, installer, this, true, { unmetered }, { !active }, { time })
        state.automaticCheck()!!.join()
        assertEquals(UpdatePhase.Offline, state.phase)
        assertNull(state.pending)
        assertFalse(File(app.noBackupFilesDir, "release.part.apk").exists())
        assertEquals(-1, committed)
        state.checkNow()!!.join()
        assertEquals(UpdatePhase.Ready, state.phase)
        state.automatic(false)
        assertNull(jobs.getPendingJob(IDLE_UPDATE_JOB))
        assertNull(state.automaticCheck(idle = true))
    }

    @Test fun missingPermissionAndAndroidConfirmationNeverCauseRepeatedInstallPrompts() = runBlocking {
        access.save(token)
        allow = false
        val state = Updates(app, feed, access, installer, this, true, { unmetered }, { !active }, { time })
        state.automaticCheck()!!.join()
        assertEquals(UpdatePhase.Ready, state.phase)
        assertEquals(0, staged)
        allow = true
        time += UPDATE_INTERVAL
        state.automaticCheck()!!.join()
        state.result(committed, PackageInstaller.STATUS_PENDING_USER_ACTION, null)
        assertEquals(UpdatePhase.Approval, state.phase)
        assertEquals(committed, abandon)
        time += UPDATE_INTERVAL
        state.automaticCheck()!!.join()
        assertEquals(1, staged)
        state.installNow()!!.join()
        assertEquals(2, committed)
        state.result(committed, PackageInstaller.STATUS_FAILURE_ABORTED, null)
        assertEquals(UpdatePhase.Approval, state.phase)
        assertEquals(latest, state.pending)
        time += UPDATE_INTERVAL
        state.automaticCheck()!!.join()
        assertEquals(2, staged)
    }

    @Test fun invalidPackageOrDigestCanNeverReachTheInstaller() = runBlocking {
        access.save(token)
        invalid = true
        val state = Updates(app, feed, access, installer, this, true, { unmetered }, { !active }, { time })
        state.automaticCheck()!!.join()
        assertEquals(UpdatePhase.Invalid, state.phase)
        assertNull(state.pending)
        invalid = false
        release = latest.copy(sha256 = "0".repeat(64))
        state.checkNow()!!.join()
        assertEquals(UpdatePhase.Invalid, state.phase)
        assertNull(state.pending)
        assertEquals(-1, committed)
        assertFalse(File(app.noBackupFilesDir, "release.part.apk").exists())
    }

    @Test fun transportFailureExpirationAndRecoveryRemainDistinct() = runBlocking {
        access.save(token)
        val state = Updates(app, feed, access, installer, this, true, { unmetered }, { !active }, { time })
        failure = IOException()
        state.automaticCheck()!!.join()
        assertEquals(UpdatePhase.Offline, state.phase)
        assertEquals(0L, state.lastChecked)
        failure = AccessRequired()
        state.checkNow()!!.join()
        assertEquals(UpdatePhase.Access, state.phase)
        assertNull(jobs.getPendingJob(UPDATE_JOB))
        time += UPDATE_INTERVAL
        assertNull(state.automaticCheck())
        failure = null
        release = latest.copy(version = BuildConfig.VERSION_NAME)
        state.connect(token)!!.join()
        assertEquals(UpdatePhase.Current, state.phase)
        assertNotNull(jobs.getPendingJob(UPDATE_JOB))
    }

    @Test fun debugBuildCannotScheduleDownloadOrCommitPersonalReleases() = runBlocking {
        access.save(token)
        val state = Updates(app, feed, access, installer, this, false, { unmetered }, { !active }, { time })
        state.foreground()
        assertNull(state.checkNow())
        assertNull(state.automaticCheck())
        assertNull(state.installNow())
        assertEquals(0, requests)
        assertNull(jobs.getPendingJob(UPDATE_JOB))
    }
}
