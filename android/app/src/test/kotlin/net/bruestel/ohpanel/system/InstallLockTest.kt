package net.bruestel.ohpanel.system

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.concurrent.thread

class InstallLockTest {
    @After fun free() = InstallLock.release()

    @Test fun `one at a time, the other told what holds it`() {
        assertNull(InstallLock.take(InstallLock.APP))
        assertEquals(InstallLock.APP, InstallLock.take(InstallLock.UPDATE))
        InstallLock.release()
        assertNull(InstallLock.take(InstallLock.UPDATE))
    }

    @Test fun `a restart waits for the install, and holds what comes after`() {
        InstallLock.take(InstallLock.APP)
        val restart = thread { InstallLock.await(InstallLock.RESTART) }
        restart.join(200)
        assertEquals(InstallLock.APP, InstallLock.take(InstallLock.UPDATE))
        InstallLock.release()
        restart.join(3000)
        assertFalse(restart.isAlive)
        assertEquals(InstallLock.RESTART, InstallLock.take(InstallLock.APP))
    }
}
