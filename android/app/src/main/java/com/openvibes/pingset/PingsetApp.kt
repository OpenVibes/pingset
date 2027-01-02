package com.openvibes.pingset

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.SvgDecoder
import coil.decode.VideoFrameDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.openvibes.pingset.data.Feature
import com.openvibes.pingset.data.Phase
import com.openvibes.pingset.data.PingsetStore
import com.openvibes.pingset.data.may
import com.openvibes.pingset.data.setForeground
import com.openvibes.pingset.service.ConnectionService
import com.openvibes.pingset.service.FeedSync
import com.openvibes.pingset.service.FeedWorker
import com.openvibes.pingset.service.Notifier
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class PingsetApp : Application(), ImageLoaderFactory {
    lateinit var store: PingsetStore
        private set
    lateinit var notifier: Notifier
        private set
    lateinit var feedSync: FeedSync
        private set

    override fun onCreate() {
        super.onCreate()
        store = PingsetStore(this)
        notifier = Notifier(this, store)
        notifier.start()
        feedSync = FeedSync(this, store, notifier)
        watchSession()

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                store.setForeground(true)
                // Chats may have come back while Android didn't let the service start.
                if (staysConnected() && !ConnectionService.running) ConnectionService.sync(this@PingsetApp, true)
            }
            override fun onStop(owner: LifecycleOwner) = store.setForeground(false)
        })

        // Start/stop the "Stay connected" service to match the switch, the sign-in state and the right to chat.
        store.scope.launch {
            combine(store.phase, store.prefsStore.prefs, store.me) { _, _, _ -> staysConnected() }.distinctUntilChanged()
                .collect { enabled -> ConnectionService.sync(this@PingsetApp, enabled) }
        }
        store.scope.launch {
            store.me.map { it.may(Feature.CHAT) }.distinctUntilChanged().collect { if (!it) notifier.quiet() }
        }
    }

    private fun staysConnected() = store.phase.value == Phase.SignedIn && store.prefsStore.prefs.value.stayConnected && store.mayChat

    /** Signed in: background feed check and feed cursor. Signed out: both undone, shown notifications forgotten. */
    private fun watchSession() {
        var last: Phase? = null
        store.scope.launch {
            store.phase.collect { phase ->
                when (phase) {
                    Phase.SignedIn -> {
                        FeedWorker.schedule(this@PingsetApp)
                        launch { runCatching { feedSync.prime() } }
                    }
                    Phase.SignedOut -> if (last == Phase.SignedIn) {
                        FeedWorker.cancel(this@PingsetApp)
                        feedSync.reset()
                        notifier.reset()
                    }
                    Phase.Booting -> {}
                }
                last = phase
            }
        }
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .okHttpClient(store.http)
        .components {
            add(SvgDecoder.Factory())
            add(VideoFrameDecoder.Factory())
        }
        .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.22).build() }
        .diskCache { DiskCache.Builder().directory(cacheDir.resolve("images")).maxSizeBytes(256L * 1024 * 1024).build() }
        .crossfade(true)
        .respectCacheHeaders(false)
        .build()
}
