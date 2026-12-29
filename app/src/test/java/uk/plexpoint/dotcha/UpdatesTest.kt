package uk.plexpoint.dotcha

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.Context
import android.content.pm.PackageInstaller
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.coroutineScope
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
    private val feed = object : UpdateFeed {
        override fun latest(): ReleaseApk {
            requests++
            failure?.let { throw it }
            return release
        }
        override suspend fun download(apk: ReleaseApk, target: File, onProgress: (Int) -> Unit) {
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

    @Test fun firstLaunchChecksAndSchedulesBeforeOpeningSettings() = runBlocking {
        release = latest.copy(version = BuildConfig.VERSION_NAME)
        val state = coroutineScope {
            Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time }).also { it.foreground() }
        }
        assertTrue(state.enabled)
        assertEquals(1, requests)
        assertEquals(0, downloads)
        assertNotNull(jobs.getPendingJob(UPDATE_JOB))
        assertEquals(UpdatePhase.Current, state.phase)
        assertNull(state.automaticCheck())
    }

    @Test fun migratingDiscardsOldAccessAndClearsThePrivateFeedFailure() = runBlocking {
        val old = File(app.noBackupFilesDir, "release-access.bin")
        val untouched = File(app.noBackupFilesDir, "keep.txt")
        old.writeText("obsolete")
        untouched.writeText("unchanged")
        val prefs = app.getSharedPreferences("dotcha-updates", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("accessLost", true).putLong("attempt", time).apply()
        val state = Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time })
        assertFalse(old.exists())
        assertEquals("unchanged", untouched.readText())
        assertFalse(prefs.contains("accessLost"))
        state.automaticCheck()!!.join()
        assertEquals(1, downloads)
        assertEquals(1, committed)
        assertEquals(UpdatePhase.Installing, state.phase)
    }

    @Test fun existingOptOutSurvivesMigrationAndManualCheckRemainsAvailable() = runBlocking {
        val prefs = app.getSharedPreferences("dotcha-updates", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("automatic", false).putBoolean("accessLost", true).apply()
        val state = Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time })
        state.foreground()
        assertNull(state.automaticCheck())
        assertNull(jobs.getPendingJob(UPDATE_JOB))
        assertEquals(0, requests)
        state.checkNow()!!.join()
        assertEquals(UpdatePhase.Ready, state.phase)
        assertFalse(state.enabled)
        assertEquals(-1, committed)
    }

    @Test fun offlineFirstLaunchSchedulesWithoutAnySetupAndRetriesOnUnmeteredInternet() = runBlocking {
        unmetered = false
        val state = Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time })
        state.foreground()
        assertNotNull(jobs.getPendingJob(UPDATE_JOB))
        assertEquals(0, requests)
        assertEquals(UpdatePhase.Idle, state.phase)
        unmetered = true
        state.automaticCheck()!!.join()
        assertEquals(1, requests)
        assertEquals(1, committed)
    }

    @Test fun checksAnOlderAndCurrentBuildWithoutDownloadingEither() = runBlocking {
        val state = Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time })
        release = latest.copy(version = "1.0.0")
        state.checkNow()!!.join()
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
    }

    @Test fun verifiedReleaseDownloadsOnceSurvivesRelaunchAndWaitsUntilIdle() = runBlocking {
        active = true
        val first = Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time })
        first.automaticCheck()!!.join()
        assertEquals(UpdatePhase.Ready, first.phase)
        assertEquals(latest, first.pending)
        assertEquals(100, first.progress)
        assertEquals(1, validating)
        assertEquals(-1, committed)
        val second = Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time })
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
        stagingChange = { active = true }
        val state = Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time })
        state.automaticCheck()!!.join()
        assertEquals(1, abandon)
        assertEquals(-1, committed)
        assertEquals(UpdatePhase.Deferred, state.phase)
        assertEquals(latest, state.pending)
        state.automatic(false)
        assertNull(jobs.getPendingJob(UPDATE_JOB))
        assertNull(jobs.getPendingJob(IDLE_UPDATE_JOB))
    }

    @Test fun scheduledIdleCheckVerifiesTheReleaseIsStillLiveBeforeInstalling() = runBlocking {
        val state = Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time })
        state.checkNow()!!.join()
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
        val state = Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time })
        state.checkNow()!!.join()
        assertNull(state.automaticCheck())
        state.automaticCheck(idle = true)!!.join()
        assertEquals(1, committed)
        assertEquals(1, downloads)
        assertEquals(UpdatePhase.Installing, state.phase)
    }

    @Test fun switchingToMeteredDataCancelsAnAutomaticDownload() = runBlocking {
        downloadChange = { unmetered = false }
        val state = Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time })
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
        allow = false
        val state = Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time })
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
        invalid = true
        val state = Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time })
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

    @Test fun publicFeedRecoversWithoutLosingItsScheduleOrNeedingAnAccount() = runBlocking {
        unmetered = false
        val state = Updates(app, feed, installer, this, true, { unmetered }, { !active }, { time })
        state.foreground()
        unmetered = true
        failure = IOException()
        state.automaticCheck()!!.join()
        assertEquals(UpdatePhase.Offline, state.phase)
        assertEquals(0L, state.lastChecked)
        failure = ReleaseUnavailable()
        state.checkNow()!!.join()
        assertEquals(UpdatePhase.Unavailable, state.phase)
        assertNotNull(jobs.getPendingJob(UPDATE_JOB))
        failure = ReleaseRateLimited()
        state.checkNow()!!.join()
        assertEquals(UpdatePhase.RateLimited, state.phase)
        assertTrue(state.enabled)
        assertNotNull(jobs.getPendingJob(UPDATE_JOB))
        time += UPDATE_INTERVAL
        failure = null
        release = latest.copy(version = BuildConfig.VERSION_NAME)
        state.automaticCheck()!!.join()
        assertEquals(UpdatePhase.Current, state.phase)
        assertNotNull(jobs.getPendingJob(UPDATE_JOB))
    }

    @Test fun debugBuildCannotScheduleDownloadOrCommitPersonalReleases() = runBlocking {
        val state = Updates(app, feed, installer, this, false, { unmetered }, { !active }, { time })
        state.foreground()
        assertNull(state.checkNow())
        assertNull(state.automaticCheck())
        assertNull(state.installNow())
        assertEquals(0, requests)
        assertNull(jobs.getPendingJob(UPDATE_JOB))
    }
}
