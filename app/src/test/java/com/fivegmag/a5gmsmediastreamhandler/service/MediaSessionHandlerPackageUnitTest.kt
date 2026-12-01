package com.fivegmag.a5gmsmediastreamhandler.service

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Implementation choice (TS 26.512 does not say how the Media Session Handler is packaged): the own package when the Messenger service is in it, else the standalone package */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MediaSessionHandlerPackageUnitTest {
    private val host = "org.example.ott"

    private fun context(serviceInPackage: Boolean): Context {
        val packageManager = mockk<PackageManager>()
        val component = ComponentName(host, MediaSessionHandlerPackage.SERVICE_CLASS)
        if (serviceInPackage) every { packageManager.getServiceInfo(component, 0) } returns ServiceInfo()
        else every { packageManager.getServiceInfo(component, 0) } throws PackageManager.NameNotFoundException()
        val context = mockk<Context>()
        every { context.packageName } returns host
        every { context.packageManager } returns packageManager
        return context
    }

    @Test
    fun anEmbeddedMediaSessionHandlerIsAddressedInTheOwnPackage() {
        assertTrue(MediaSessionHandlerPackage.isEmbedded(context(true)))
        assertEquals(host, MediaSessionHandlerPackage.resolve(context(true)))
    }

    @Test
    fun withoutTheServiceInTheOwnPackageTheStandaloneApplicationIsAddressed() {
        assertFalse(MediaSessionHandlerPackage.isEmbedded(context(false)))
        assertEquals("com.fivegmag.a5gmsmediasessionhandler", MediaSessionHandlerPackage.resolve(context(false)))
    }

    @Test
    fun anExplicitPackageOverridesBoth() {
        assertEquals("org.example.other", MediaSessionHandlerPackage.resolve(context(true), "org.example.other"))
        assertEquals(MediaSessionHandlerPackage.STANDALONE_PACKAGE, MediaSessionHandlerPackage.resolve(context(true), MediaSessionHandlerPackage.STANDALONE_PACKAGE))
    }

    @Test
    fun anEmptyExplicitPackageIsNoOverride() {
        assertEquals(host, MediaSessionHandlerPackage.resolve(context(true), ""))
    }
}
