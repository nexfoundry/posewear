package com.posewear.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PoseWearScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun splash_screen() {
        composeRule.setContent {
            MaterialTheme {
                SplashScreen()
            }
        }
        composeRule.onRoot().captureRoboImage()
    }

    @Test
    fun error_screen() {
        composeRule.setContent {
            MaterialTheme {
                ErrorScreen(onRetry = {})
            }
        }
        composeRule.onRoot().captureRoboImage()
    }
}
