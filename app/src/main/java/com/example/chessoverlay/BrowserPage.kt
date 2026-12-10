package com.example.chessoverlay

internal fun isReviewPath(path: String?): Boolean {
    val segments = path.orEmpty().trim('/').split('/')
    return segments.first() in setOf("analysis", "game-review", "review") ||
        (segments.first() == "game" && "review" in segments.drop(1))
}
