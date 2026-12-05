package com.chessbridge.mobile.ui

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.chessbridge.mobile.data.BoardStateRepository
import com.chessbridge.mobile.data.BridgeMode
import com.chessbridge.mobile.mode.shizuku.ShizukuController
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModeBootstrapperTest {

    @Test
    fun shizukuControllerStartsWithoutCrashing() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val shizuku = ShizukuController(
                    appContext = activity.applicationContext,
                    onAccessibilityReady = {},
                    onNeedAccessibilityFallback = {},
                    onBinderDead = {}
                )
                shizuku.register()
                shizuku.startMode()
                assertEquals(BridgeMode.SHIZUKU_ACCESSIBILITY, BoardStateRepository.activeMode.value)
                shizuku.unregister()
            }
        }
    }
}
