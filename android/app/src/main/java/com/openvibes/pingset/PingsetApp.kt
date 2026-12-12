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
import com.openvibes.pingset.data.Phase
import com.openvibes.pingset.data.PingsetStore
import com.openvibes.pingset.data.setForeground
import com.openvibes.pingset.service.ConnectionService
import com.openvibes.pingset.service.Notifier
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class PingsetApp : Application(), ImageLoaderFactory {
    lateinit var store: PingsetStore
        private set
    lateinit var notifier: Notifier
        private set

    override fun onCreate() {
        super.onCreate()
        store = PingsetStore(this)
        notifier = Notifier(this, store)
        notifier.start()

        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = store.setForeground(true)
            override fun onStop(owner: LifecycleOwner) = store.setForeground(false)
        })

        // Start/stop the "Stay connected" service to match the switch and the sign-in state.
        store.scope.launch {
            combine(store.phase, store.prefsStore.prefs) { phase, prefs -> phase == Phase.SignedIn && prefs.stayConnected }
                .collect { enabled -> ConnectionService.sync(this@PingsetApp, enabled) }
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
