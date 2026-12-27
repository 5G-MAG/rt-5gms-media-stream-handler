package com.fivegmag.a5gmsmediastreamhandler

import android.content.ComponentName
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.media3.common.util.UnstableApi
import com.fivegmag.a5gmsmediastreamhandler.service.IncomingMessageHandler
import com.fivegmag.a5gmsmediastreamhandler.service.MediaSessionHandlerPackage
import com.fivegmag.a5gmsmediastreamhandler.service.OutgoingMessageHandler
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * A Media Stream Handler as the application embeds it, with a stand-in for the Media Session Handler at reference point M11d: what the Media Stream
 * Handler sends to the Media Session Handler is collected in [received], and the messages that the Media Session Handler would send are given to the
 * Media Stream Handler with [send]. The classes are the real ones (MediaSessionHandlerAdapter, its message handlers and controllers); only the
 * binder of the Media Session Handler service is replaced by the Messenger of a Handler.
 */
@UnstableApi
class MediaSessionHandlerHarness {
    val adapter = MediaSessionHandlerAdapter()
    val received = ArrayList<Message>()

    private fun field(name: String): Any = MediaSessionHandlerAdapter::class.java.getDeclaredField(name).also { it.isAccessible = true }.get(adapter)!!

    val incoming: IncomingMessageHandler get() = field("incomingMessageHandler") as IncomingMessageHandler
    val outgoing: OutgoingMessageHandler get() = field("outgoingMessageHandler") as OutgoingMessageHandler

    fun start(): MediaSessionHandlerHarness {
        val application = RuntimeEnvironment.getApplication()
        val mediaSessionHandler = Messenger(Handler(Looper.getMainLooper()) { message -> received.add(Message.obtain(message)); true })
        // the service of the standalone Media Session Handler is bound to this binder, as the platform would bind it
        shadowOf(application).setComponentNameAndServiceForBindService(
            ComponentName(MediaSessionHandlerPackage.STANDALONE_PACKAGE, MediaSessionHandlerPackage.SERVICE_CLASS), mediaSessionHandler.binder
        )
        adapter.initialize(application) {}
        shadowOf(Looper.getMainLooper()).idle()
        received.clear()
        return this
    }

    fun send(messageType: Int, bundle: Bundle = Bundle()) {
        val message = Message.obtain(null, messageType)
        message.data = bundle
        incoming.getIncomingMessenger().send(message)
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** The messages of one type that the Media Stream Handler has sent to the Media Session Handler so far */
    fun sent(messageType: Int): List<Bundle> {
        shadowOf(Looper.getMainLooper()).idle()
        return received.filter { it.what == messageType }.map { it.data }
    }

    /** The order in which the Media Session Handler receives the messages */
    fun sentTypes(): List<Int> {
        shadowOf(Looper.getMainLooper()).idle()
        return received.map { it.what }
    }

    /** What attach() leaves in the Media Player of the Media Stream Handler when it was given a manifest: the player itself is not created in this harness */
    fun attached(manifestUrl: String) {
        val player = adapter.getExoPlayerAdapter()
        player.javaClass.getDeclaredField("activeManifestUrl").also { it.isAccessible = true }.set(player, manifestUrl)
        player.javaClass.getDeclaredField("activeMediaItem").also { it.isAccessible = true }.set(player, androidx.media3.common.MediaItem.fromUri(manifestUrl))
    }

    /** A Media3 player that is not the real one: what needs a player (the position, the display) reads its defaults */
    fun withPlayer(): MediaSessionHandlerHarness {
        val player = adapter.getExoPlayerAdapter()
        player.javaClass.getDeclaredField("playerInstance").also { it.isAccessible = true }
            .set(player, io.mockk.mockk<androidx.media3.exoplayer.ExoPlayer>(relaxed = true))
        player.javaClass.getDeclaredField("playerView").also { it.isAccessible = true }
            .set(player, io.mockk.mockk<androidx.media3.ui.PlayerView>(relaxed = true))
        player.javaClass.getDeclaredField("context").also { it.isAccessible = true }.set(player, RuntimeEnvironment.getApplication())
        return this
    }

    /** The real Media3 player, as the application initializes it with its player view: media is requested over the network (a MockWebServer in the tests) */
    fun withRealPlayer(): MediaSessionHandlerHarness {
        adapter.getExoPlayerAdapter().initialize(io.mockk.mockk<androidx.media3.ui.PlayerView>(relaxed = true), RuntimeEnvironment.getApplication())
        realPlayer = true
        return this
    }

    private var realPlayer = false

    fun stop() {
        adapter.reset()
        if (realPlayer) runCatching { adapter.getExoPlayerAdapter().destroy() }
    }
}
