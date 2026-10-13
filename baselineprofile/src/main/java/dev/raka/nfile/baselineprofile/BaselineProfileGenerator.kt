package dev.raka.nfile.baselineprofile

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Run: ANDROID_SERIAL=<device> ./gradlew :app:generateReleaseBaselineProfile. Uninstall any differently signed nFile first. */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
    @get:Rule
    val rule = BaselineProfileRule()

    @Test
    fun generate() = rule.collect(packageName = "dev.raka.nfile", includeInStartupProfile = true) {
        // Reinstall drops grants; without them the run only profiles onboarding.
        device.executeShellCommand("appops set $packageName MANAGE_EXTERNAL_STORAGE allow")
        device.executeShellCommand("pm grant $packageName android.permission.POST_NOTIFICATIONS")
        pressHome()
        startActivityAndWait()
        device.wait(Until.hasObject(By.text("Lokasi")), 5_000)
        device.findObject(By.text("Penyimpanan internal"))?.click()
        device.wait(Until.hasObject(By.text("Android")), 5_000)
        device.findObject(By.scrollable(true))?.let { list ->
            list.fling(Direction.DOWN)
            list.fling(Direction.UP)
        }
        device.findObject(By.text("Download"))?.click()
        device.waitForIdle()
        device.pressBack()
        device.findObject(By.text("Beranda"))?.click()
        device.waitForIdle()
    }
}
