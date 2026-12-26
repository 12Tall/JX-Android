package io.github.twelvetall.jx

import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner

class OfflineRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle?) {
        Releases.fetch = { "[]".toByteArray() }
        super.onCreate(arguments)
    }
}
