package com.example

object Constants {
    const val GEMINI_API_KEY = "AIzaSyC19MC4lXTBhfqdPlFXoC4bjKFBYq5krn0"
    const val GEMINI_MODEL = "gemini-2.5-flash"
    const val GEMINI_ENDPOINT =
        "https://generativelanguage.googleapis.com/v1beta/models/$GEMINI_MODEL:generateContent?key=$GEMINI_API_KEY"
}
