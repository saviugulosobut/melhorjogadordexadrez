package com.example.chessoverlay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserPageTest {
    @Test fun pausesTheLocalEngineOnReviewAndAnalysisPages() {
        for (path in listOf("/analysis", "/analysis/game/live/123", "/game/computer/123/review/",
            "/game-review/123", "/review")) {
            assertTrue(path, isReviewPath(path))
        }
    }

    @Test fun keepsTheLocalEngineAvailableDuringPlay() {
        for (path in listOf(null, "/", "/play/computer", "/game/live/123", "/analysis-tools")) {
            assertFalse(path, isReviewPath(path))
        }
    }
}
