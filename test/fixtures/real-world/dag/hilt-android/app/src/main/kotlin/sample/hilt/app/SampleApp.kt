package sample.hilt.app

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

/** Hilt が Hilt_SampleApp を作り、Gradle plugin が親クラスを差し替える。 */
@HiltAndroidApp
class SampleApp : Application()
