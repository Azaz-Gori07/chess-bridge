package com.chessbridge.mobile.engine

object StockfishJni {
    init {
        System.loadLibrary("stockfish_jni")
    }

    external fun nativeStart(binaryDir: String): Boolean
    external fun nativeSendCommand(cmd: String): Boolean
    external fun nativeReadLine(timeoutMs: Long): String?
    external fun nativeStop()
}
