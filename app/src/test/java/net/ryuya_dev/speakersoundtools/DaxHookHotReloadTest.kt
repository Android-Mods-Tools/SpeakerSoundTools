package net.ryuya_dev.speakersoundtools

import android.content.SharedPreferences
import io.github.libxposed.api.XposedInterface.HookHandle
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DaxHookHotReloadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val released = mutableListOf<Int>()
    private val requestedPrefs = mutableListOf<String>()
    private val preferences = proxy<SharedPreferences> { name, args ->
        when (name) {
            "getLong", "getBoolean", "getString" -> args?.get(1)
            "registerOnSharedPreferenceChangeListener", "unregisterOnSharedPreferenceChangeListener" -> null
            else -> error("想定外の設定操作です: $name")
        }
    }
    private val hook = DaxHook().apply {
        processNameProvider = { DOLBY_UI }
        isolatedProcessProvider = { false }
        remotePreferencesProvider = { name ->
            requestedPrefs.add(name)
            preferences
        }
    }
    private val loader = object : ClassLoader(null) {
        val requestedClasses = mutableListOf<String>()

        override fun loadClass(name: String): Class<*> {
            requestedClasses.add(name)
            throw ClassNotFoundException(name)
        }
    }

    @After
    fun shutdownWorkers() {
        hook.currentHealthSchedulerForTest()?.let {
            it.shutdownNow()
            assertTrue(it.awaitTermination(5, TimeUnit.SECONDS))
        }
        assertTrue(DexFeatureCache.shutdownBackgroundScanner())
        DexFeatureCache.resetBackgroundScannerForTest()
    }

    private inline fun <reified T : Any> proxy(crossinline call: (String, Array<out Any?>?) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            call(method.name, args)
        } as T

    private fun reloaded(state: Any?, failFirstUnhook: Boolean = false): HotReloadedParam {
        val handles = List(3) { index ->
            proxy<HookHandle> { name, _ ->
                check(name == "unhook")
                released.add(index)
                if (failFirstUnhook && index == 0) error("最初の解除に失敗しました")
                null
            }
        }
        return proxy { name, _ ->
            when (name) {
                "getOldHookHandles" -> handles
                "getSavedInstanceState" -> state
                else -> error("想定外の復元操作です: $name")
            }
        }
    }

    private fun reloading(save: (Any?) -> Unit = {}): HotReloadingParam = proxy { name, args ->
        check(name == "setSavedInstanceState")
        save(args?.single())
        null
    }

    @Test
    fun missingLoaderStillReleasesAllOldHooks() {
        hook.onHotReloaded(reloaded(null))

        assertEquals(listOf(0, 1, 2), released)
        assertTrue(requestedPrefs.isEmpty())
        assertNull(hook.currentHealthSchedulerForTest())
    }

    @Test
    fun unavailableConfigReleasesAllOldHooksBeforeClassLookup() {
        hook.remotePreferencesProvider = { name ->
            requestedPrefs.add(name)
            if (name == CONFIG) error("設定を開けません")
            preferences
        }
        hook.onHotReloaded(reloaded(arrayOf(loader, null, null, 0L, tempFolder.root.path)))

        assertTrue(CONFIG in requestedPrefs)
        assertTrue(loader.requestedClasses.isEmpty())
        assertEquals(listOf(0, 1, 2), released)
    }

    @Test
    fun failedFirstInstallWithoutApkReleasesAllOldHooksWithoutStartingScanner() {
        hook.onHotReloaded(reloaded(arrayOf(loader, null, null, 0L, tempFolder.root.path)))

        assertEquals(listOf(DexFeatureCache.defaultSpeakerToggle().providerClass), loader.requestedClasses)
        assertNull(DexFeatureCache.currentBackgroundScannerForTest())
        assertEquals(listOf(0, 1, 2), released)
    }

    @Test
    fun legacyLoaderWaitsForStorageBeforeCheckingCrashGuard() {
        hook.onHotReloaded(reloaded(loader))
        assertFalse(CONFIG in requestedPrefs)
        assertTrue(loader.requestedClasses.isEmpty())
        assertEquals(listOf(0, 1, 2), released)
        val scheduler = checkNotNull(hook.currentHealthSchedulerForTest())
        assertTrue(hook.onHotReloading(reloading()))
        assertTrue(scheduler.isTerminated)
    }

    @Test
    fun failedInstallWithCachedSymbolsTriesDefaultsAndRescans() {
        val dataDir = tempFolder.root.path
        val storage = checkNotNull(CrashGuard.hostStorageDir(dataDir, null))
        val target = DexFeatureCache.ApkTarget("base.apk", listOf("split.apk"), 42L)
        val fingerprint = DexFeatureCache.buildFingerprint(target)
        val cache = writeCache(fingerprint, storage)
        var scans = 0
        hook.mainThreadPoster = { it.run() }
        hook.dexScan = {
            scans++
            DexFeatureCache.ScanMaps(
                DexFeatureCache.speakerKeys.associateWith { it } + ("providerClass" to "rescanned.Provider"),
                DexFeatureCache.profileKeys.associateWith { it },
            )
        }
        val state = arrayOf(loader, target.sourceDir, target.splitSourceDirs.toTypedArray(), 42L, dataDir, null)
        hook.onHotReloaded(reloaded(state))

        val scanner = checkNotNull(DexFeatureCache.currentBackgroundScannerForTest())
        scanner.submit {}.get(5, TimeUnit.SECONDS)
        assertEquals(1, scans)
        assertEquals(
            listOf("cached.Provider", DexFeatureCache.defaultSpeakerToggle().providerClass, "rescanned.Provider"),
            loader.requestedClasses,
        )
        val refreshed = checkNotNull(DexFeatureCache.readBundleFromFile(cache, fingerprint))
        assertEquals("rescanned.Provider", refreshed.speakerToggle.providerClass)
        assertEquals(listOf(0, 1, 2), released)
    }

    @Test
    fun blockedCrashGuardReleasesOldHooksWithoutOpeningConfig() {
        checkBlockedReload(pendingExitPid = 0)
    }

    @Test
    fun provisionalCrashGuardBlockReleasesOldHooksWithoutOpeningConfig() {
        checkBlockedReload(pendingExitPid = 1234)
    }

    private fun checkBlockedReload(pendingExitPid: Int) {
        val dataDir = tempFolder.root.path
        val file = File(CrashGuard.hostStorageDir(dataDir, null), CrashGuard.STATE_FILE_NAME)
        val blocked = CrashGuard.State(
            moduleVersion = BuildConfig.VERSION_CODE,
            osFingerprint = CrashGuard.safeBuildFingerprint(),
            blocked = true,
            strikes = CrashGuard.MAX_STRIKES,
            pendingExitPid = pendingExitPid,
            provisionalStrikeAdded = pendingExitPid > 0,
        )
        assertTrue(CrashGuard.writeState(file, blocked))
        hook.onHotReloaded(reloaded(arrayOf(loader, null, null, 0L, dataDir)))

        assertEquals(pendingExitPid, CrashGuard.readState(file).pendingExitPid)
        assertFalse(CONFIG in requestedPrefs)
        assertEquals(listOf(0, 1, 2), released)
        assertTrue(hook.onHotReloading(reloading()))
    }

    @Test
    fun throwingLegacyCleanupStillReleasesAllOldHooks() {
        val failure = IllegalStateException("旧セッションの停止に失敗しました")
        var attempted = false
        val state = arrayOf(loader, null, null, 0L, tempFolder.root.path, null, Runnable {
            attempted = true
            throw failure
        })
        hook.onHotReloaded(reloaded(state))
        assertTrue(attempted)
        assertTrue(CONFIG in requestedPrefs)
        assertEquals(listOf(DexFeatureCache.defaultSpeakerToggle().providerClass), loader.requestedClasses)
        assertEquals(listOf(0, 1, 2), released)
    }

    @Test
    fun legacyServiceReleasesRemainingHooksBeforePostingSuppressionRelease() {
        hook.processNameProvider = { "com.dolby.daxservice" }
        val releaseSuppression = Runnable { error("メインスレッドへの投稿前に実行されました") }
        val posted = mutableListOf<Runnable>()
        hook.mainThreadPoster = { task ->
            assertEquals(listOf(0, 1, 2), released)
            posted.add(task)
        }
        hook.onHotReloaded(reloaded(arrayOf(null, null, releaseSuppression), failFirstUnhook = true))

        assertSame(releaseSuppression, posted.single())
        assertEquals(listOf(0, 1, 2), released)
        assertTrue(requestedPrefs.isEmpty())
    }

    @Test
    fun legacyServiceWithoutLoaderCanRetireAndCannotRestartScheduler() {
        hook.processNameProvider = { "com.dolby.daxservice" }
        val scheduler = checkNotNull(hook.ensureHealthSchedulerForTest())
        assertTrue(hook.onHotReloading(reloading { error("旧サービスの退避情報は不要です") }))
        assertTrue(scheduler.isTerminated)
        assertNull(hook.ensureHealthSchedulerForTest())
    }

    @Test
    fun successfulRetirementSavesCompatibleStateAndShutsDownBothWorkers() {
        hook.seedLoadedStateForTest(loader)
        assertNull(hook.currentHealthSchedulerForTest())
        val scheduler = checkNotNull(hook.ensureHealthSchedulerForTest())
        assertTrue(scheduler.allowsCoreThreadTimeOut())
        assertEquals(30L, scheduler.getKeepAliveTime(TimeUnit.SECONDS))
        assertTrue(scheduler.removeOnCancelPolicy)
        assertFalse(scheduler.executeExistingDelayedTasksAfterShutdownPolicy)
        assertFalse(scheduler.continueExistingPeriodicTasksAfterShutdownPolicy)
        val scanner = DexFeatureCache.obtainBackgroundScannerForTest()

        // 実行中の処理が割り込まれることまで確認し、通常のシャットダウンと区別する。
        val started = CountDownLatch(1)
        val worker = scheduler.submit<Thread> {
            started.countDown()
            try {
                CountDownLatch(1).await(5, TimeUnit.SECONDS)
                error("割り込みが届きませんでした")
            } catch (_: InterruptedException) {
                Thread.currentThread()
            }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        var saved: Any? = null
        assertTrue(hook.onHotReloading(reloading { saved = it }))

        val state = saved as Array<*>
        assertEquals(6, state.size)
        assertSame(loader, state.first())
        assertTrue(state[1] is String && state[3] is Long && state[4] is String && state[5] is String)
        assertEquals(Array<String>::class.java, state[2]?.javaClass)
        assertFalse(state.any { it is Runnable })
        assertTrue(hook.hotReloadGateForTest().isFullyRetired)
        assertTrue(scheduler.isTerminated)
        val interrupted = worker.get(5, TimeUnit.SECONDS)
        assertEquals("SpeakerSoundTools-Health", interrupted.name)
        assertTrue(interrupted.isDaemon)
        assertNull(hook.currentHealthSchedulerForTest())
        assertNull(hook.ensureHealthSchedulerForTest())
        assertTrue(scanner.isTerminated)
        assertNull(DexFeatureCache.currentBackgroundScannerForTest())
    }

    @Test
    fun scannerIgnoringInterruptRejectsRetirementUntilItStops() = verifyRetirementTimeout(scannerBusy = true)

    @Test
    fun healthTaskIgnoringInterruptRejectsRetirementUntilItStops() = verifyRetirementTimeout(scannerBusy = false)

    private fun verifyRetirementTimeout(scannerBusy: Boolean) {
        hook.seedLoadedStateForTest(loader)
        val scheduler = checkNotNull(hook.ensureHealthSchedulerForTest())
        val scanner = DexFeatureCache.obtainBackgroundScannerForTest()
        val busy = if (scannerBusy) scanner else scheduler
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        busy.execute {
            started.countDown()
            while (release.count > 0) {
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) break
                } catch (_: InterruptedException) {
                    // 割り込みが届いてもネイティブ処理が続く場合を再現する。
                }
            }
        }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertFalse(hook.onHotReloading(reloading()))
            assertFalse(hook.hotReloadGateForTest().isFullyRetired)
            assertTrue(busy.isShutdown)
            assertFalse(busy.isTerminated)
            assertNull(hook.ensureHealthSchedulerForTest())
        } finally {
            release.countDown()
        }
        var retryState: Any? = null
        assertTrue(hook.onHotReloading(reloading { retryState = it }))
        assertSame(loader, (retryState as Array<*>).first())
        assertTrue(scheduler.isTerminated)
        assertTrue(scanner.isTerminated)
        assertTrue(hook.hotReloadGateForTest().isFullyRetired)
    }

    @Test
    fun resetListenerRestartsSameProcessOnlyForNewEpoch() {
        var epoch = 14L
        var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
        val remote = proxy<SharedPreferences> { name, args ->
            when (name) {
                "getLong" -> epoch
                "registerOnSharedPreferenceChangeListener" -> {
                    listener = args?.first() as SharedPreferences.OnSharedPreferenceChangeListener
                    null
                }
                "unregisterOnSharedPreferenceChangeListener" -> {
                    assertSame(listener, args?.first())
                    listener = null
                    null
                }
                else -> error("想定外の設定操作です")
            }
        }
        hook.remotePreferencesProvider = { name ->
            requestedPrefs.add(name)
            if (name == CrashGuard.PREFS_NAME) remote else preferences
        }
        hook.mainThreadPoster = { it.run() }
        val file = checkNotNull(CrashGuard.hostStateFile(tempFolder.root.path, null))
        val blocked = CrashGuard.State(
            moduleVersion = BuildConfig.VERSION_CODE, osFingerprint = CrashGuard.safeBuildFingerprint(),
            blocked = true, strikes = CrashGuard.MAX_STRIKES, resetEpoch = epoch,
        )
        assertTrue(CrashGuard.writeState(file, blocked))
        hook.onHotReloaded(reloaded(arrayOf(loader, null, null, 0L, tempFolder.root.path)))
        val registered = checkNotNull(listener)
        registered.onSharedPreferenceChanged(remote, CrashGuard.KEY_RESET_EPOCH)
        assertFalse(CONFIG in requestedPrefs)
        epoch++
        registered.onSharedPreferenceChanged(remote, CrashGuard.KEY_RESET_EPOCH)
        assertNull(listener)
        assertFalse(CrashGuard.readState(file).blocked)
        assertEquals(epoch, CrashGuard.readState(file).resetEpoch)
        assertTrue(hook.onHotReloading(reloading()))
        epoch++
        registered.onSharedPreferenceChanged(remote, CrashGuard.KEY_RESET_EPOCH)
        assertEquals(1, requestedPrefs.count { it == CONFIG })
    }

    @Test
    fun listenerRemovalIsRequiredAndRetried() {
        var attempts = 0
        val remote = proxy<SharedPreferences> { name, _ ->
            when (name) {
                "getLong" -> 0L
                "registerOnSharedPreferenceChangeListener" -> null
                "unregisterOnSharedPreferenceChangeListener" -> {
                    if (++attempts == 1) error("解除に失敗しました")
                    null
                }
                else -> error("想定外の設定操作です")
            }
        }
        hook.remotePreferencesProvider = { remote }
        val file = checkNotNull(CrashGuard.hostStateFile(tempFolder.root.path, null))
        val state = CrashGuard.State(
            moduleVersion = BuildConfig.VERSION_CODE, osFingerprint = CrashGuard.safeBuildFingerprint(),
            blocked = true, strikes = CrashGuard.MAX_STRIKES,
        )
        assertTrue(CrashGuard.writeState(file, state))
        hook.onHotReloaded(reloaded(arrayOf(loader, null, null, 0L, tempFolder.root.path)))
        assertFalse(hook.onHotReloading(reloading()))
        assertTrue(hook.onHotReloading(reloading()))
        assertEquals(2, attempts)
    }

    @Test
    fun runningHookRejectsRetirementUntilItFinishes() {
        hook.seedLoadedStateForTest(loader)
        val scheduler = checkNotNull(hook.ensureHealthSchedulerForTest())
        val gate = hook.hotReloadGateForTest()
        var saves = 0
        val param = reloading { saves++ }
        val retired = gate.runOrBypass({ error("まだ退避していません") }) {
            val request = FutureTask { hook.onHotReloading(param) }
            thread(isDaemon = true) { request.run() }
            request.get(5, TimeUnit.SECONDS)
        }

        assertFalse(retired)
        assertEquals(0, saves)
        assertFalse(gate.isRetired)
        assertFalse(scheduler.isShutdown)
        assertSame(scheduler, hook.ensureHealthSchedulerForTest())
        assertTrue(hook.onHotReloading(param))
        assertEquals(1, saves)
        assertTrue(scheduler.isTerminated)
    }

    @Test
    fun failedSaveKeepsWorkersActiveForRetry() {
        hook.seedLoadedStateForTest(loader)
        val scheduler = checkNotNull(hook.ensureHealthSchedulerForTest())
        val scanner = DexFeatureCache.obtainBackgroundScannerForTest()
        assertThrows(IllegalStateException::class.java) {
            hook.onHotReloading(reloading { error("保存に失敗しました") })
        }
        assertFalse(hook.hotReloadGateForTest().isRetired)
        assertFalse(scheduler.isShutdown)
        assertFalse(scanner.isShutdown)
        assertTrue(hook.onHotReloading(reloading()))
        assertTrue(scheduler.isTerminated)
        assertTrue(scanner.isTerminated)
    }

    private fun writeCache(fingerprint: String, directory: File = tempFolder.root): File {
        val file = File(directory, DexFeatureCache.CACHE_FILE_NAME)
        val written = DexFeatureCache.writeBundleToFile(
            file,
            fingerprint,
            DexFeatureCache.speakerKeys.associateWith { it } + ("providerClass" to "cached.Provider"),
            DexFeatureCache.profileKeys.associateWith { it } + ("presetsClass" to "cached.Presets"),
        )
        assertTrue(written)
        return file
    }

    @Test
    fun scannerShutdownDiscardsQueuedScanAndAllowsSameFingerprintOnNewWorker() {
        val target = DexFeatureCache.ApkTarget("base.apk")
        val fingerprint = DexFeatureCache.buildFingerprint(target)
        val file = writeCache(fingerprint)
        val first = DexFeatureCache.obtainBackgroundScannerForTest()
        assertTrue(first.allowsCoreThreadTimeOut())
        assertEquals(30L, first.getKeepAliveTime(TimeUnit.SECONDS))
        assertEquals(1, first.corePoolSize)
        assertEquals(1, first.maximumPoolSize)

        // 先行処理でワーカーを占有し、同じ指紋の重複排除と未実行分の破棄を確認する。
        val started = CountDownLatch(1)
        val blocker = CountDownLatch(1)
        first.execute {
            started.countDown()
            try {
                blocker.await(5, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val discarded = CompletableFuture<DexFeatureCache.ResolvedFeatures>()
        repeat(2) {
            DexFeatureCache.resolveAllInBackground(target, file, fingerprint) { discarded.complete(it) }
        }
        assertEquals(1, first.queue.size)
        assertTrue(DexFeatureCache.shutdownBackgroundScanner())
        assertTrue(first.isTerminated)
        DexFeatureCache.resolveAllInBackground(target, file, fingerprint) { discarded.complete(it) }
        assertFalse(discarded.isDone)
        assertNull(DexFeatureCache.currentBackgroundScannerForTest())
        DexFeatureCache.resetBackgroundScannerForTest()

        val result = CompletableFuture<DexFeatureCache.ResolvedFeatures>()
        DexFeatureCache.resolveAllInBackground(target, file, fingerprint) { result.complete(it) }
        val resolved = result.get(5, TimeUnit.SECONDS)
        assertTrue(resolved.fromCache)
        assertEquals("cached.Provider", resolved.speakerToggle.providerClass)
        assertEquals("cached.Presets", resolved.advancedProfiles.presetsClass)
        val next = checkNotNull(DexFeatureCache.currentBackgroundScannerForTest())
        assertNotSame(first, next)
        val worker = next.submit<Thread> { Thread.currentThread() }.get(5, TimeUnit.SECONDS)
        assertEquals("SpeakerSoundTools-DexKit", worker.name)
        assertTrue(worker.isDaemon)
    }

    @Test
    fun rebuiltSessionReceivesPendingScanWithoutDuplicatingWork() {
        val target = DexFeatureCache.ApkTarget("base.apk")
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stale = CompletableFuture<DexFeatureCache.ResolvedFeatures>()
        val latest = CompletableFuture<DexFeatureCache.ResolvedFeatures>()
        DexFeatureCache.resolveAllInBackground(target, null, scan = {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            DexFeatureCache.ScanMaps(
                DexFeatureCache.speakerKeys.associateWith { it },
                DexFeatureCache.profileKeys.associateWith { it },
            )
        }) { stale.complete(it) }
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            DexFeatureCache.resolveAllInBackground(target, null, scan = {
                error("同じ指紋の解析が重複しました")
            }) { latest.complete(it) }
        } finally {
            release.countDown()
        }
        assertFalse(latest.get(5, TimeUnit.SECONDS).fromCache)
        assertFalse(stale.isDone)
    }

    @Test
    fun rejectedScanCanRetrySameFingerprint() {
        val target = DexFeatureCache.ApkTarget("base.apk")
        val fingerprint = DexFeatureCache.buildFingerprint(target)
        val file = writeCache(fingerprint)
        val scanner = DexFeatureCache.obtainBackgroundScannerForTest()
        val factory = scanner.threadFactory
        scanner.threadFactory = ThreadFactory { throw RejectedExecutionException("登録を拒否しました") }
        val result = CompletableFuture<DexFeatureCache.ResolvedFeatures>()
        DexFeatureCache.resolveAllInBackground(target, file, fingerprint) {
            result.completeExceptionally(AssertionError("拒否された解析から通知されました"))
        }
        scanner.threadFactory = factory
        DexFeatureCache.resolveAllInBackground(target, file, fingerprint) { result.complete(it) }
        assertTrue(result.get(5, TimeUnit.SECONDS).fromCache)
    }

    @Test
    fun ineligiblePackagesNeverLoadUiOrCreateScheduler() {
        fun checkExcluded(processName: String, isolated: Boolean = false, first: Boolean = true) {
            hook.processNameProvider = { processName }
            hook.isolatedProcessProvider = { isolated }
            val param = proxy<PackageReadyParam> { name, _ ->
                when (name) {
                    "getPackageName" -> DOLBY_UI
                    "isFirstPackage" -> first
                    else -> error("対象外のプロセスでホスト情報が参照されました: $name")
                }
            }
            hook.onPackageReady(param)
            assertFalse(hook.onHotReloading(reloading { error("対象外のローダーが保存されました") }))
            assertNull(hook.currentHealthSchedulerForTest())
            assertTrue(requestedPrefs.isEmpty())
        }
        checkExcluded("$DOLBY_UI:remote")
        checkExcluded(DOLBY_UI, isolated = true)
        checkExcluded(DOLBY_UI, first = false)
    }
}
