package com.photobridge.engine.gpu

class GpuFailure(
    val code: Code,
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    enum class Code {
        EGL_INIT,
        CONTEXT_LOST,
        SHADER_COMPILE,
        GL_ERROR,
        FBO_INCOMPLETE,
        RESOURCE_BUDGET,
        UNSUPPORTED,
    }
}
