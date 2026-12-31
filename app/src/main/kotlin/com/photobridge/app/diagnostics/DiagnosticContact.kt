package com.photobridge.app.diagnostics

data class DiagnosticContact(val contact: String = "") {
    fun text(): String? = contact.filterNot { it.isISOControl() }.trim().take(64)
        .takeIf { it.isNotEmpty() }?.let { "contact=$it" }
}
