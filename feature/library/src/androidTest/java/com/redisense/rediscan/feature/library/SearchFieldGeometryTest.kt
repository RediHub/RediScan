package com.redisense.rediscan.feature.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchFieldGeometryTest {
    @get:Rule val compose = createComposeRule()

    @Test fun fieldAndSearchContentStayCenteredAtNormalAndLargeFonts() {
        var active by mutableStateOf(false)
        var fontScale by mutableStateOf(1f)
        var density = 1f
        compose.setContent {
            density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                MaterialTheme(colorScheme = darkColorScheme()) {
                    LibraryChrome {
                        Column(Modifier.width(360.dp).background(LibraryCanvas)) {
                            LibrarySearchInput(active, "", {}, { active = true }, { active = false })
                        }
                    }
                }
            }
        }

        for (scale in listOf(1f, 1.3f)) {
            for (isActive in listOf(false, true)) {
                compose.runOnIdle { fontScale = scale; active = isActive }
                compose.waitForIdle()

                val field = compose.onNodeWithTag("library-search-field").fetchSemanticsNode().boundsInRoot
                val action = compose.onNodeWithTag("library-search-leading-action", useUnmergedTree = true)
                    .fetchSemanticsNode().boundsInRoot
                val placeholder = compose.onNodeWithTag("library-search-placeholder", useUnmergedTree = true)
                    .fetchSemanticsNode().boundsInRoot
                val fieldHeightDp = field.height / density
                val contentCenterDeltaDp = kotlin.math.abs(action.center.y - placeholder.center.y) / density

                assertTrue("Search field height $fieldHeightDp dp at font $scale/active=$isActive",
                    kotlin.math.abs(fieldHeightDp - 48f) <= 1f)
                assertTrue("Search icon and placeholder centers differ by $contentCenterDeltaDp dp at font $scale/active=$isActive",
                    contentCenterDeltaDp <= 1.5f)
                assertTrue("Field must contain the search affordance", field.top <= action.top && field.bottom >= action.bottom)
            }
        }
    }
}
