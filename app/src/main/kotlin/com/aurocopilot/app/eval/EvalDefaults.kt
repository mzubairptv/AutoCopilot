package com.aurocopilot.app.eval

import com.aurocopilot.app.engine.LocalAsrServerInference

/** The defaults the evaluation tools share. Each tool still takes its own command-line override. */
internal object EvalDefaults {
    const val ASR_BASE_URL: String = LocalAsrServerInference.DEFAULT_BASE_URL
    const val SLM_BASE_URL: String = "http://127.0.0.1:8082"
    const val ASR_MODEL: String = "ggml-small-urdu-cs-round4-q5_1"
}
