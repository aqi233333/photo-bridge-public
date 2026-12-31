package com.photobridge.engine.raw

object SonyShift {
    init { System.loadLibrary("photobridge_raw") }
    external fun merge(paths: Array<String>, destination: String, progress: RawProgress)
}
