package com.android.incallui

import ai.alphacompute.nativeapp.phone.AlphaInCallService

/**
 * Backward-compatible Telecom system-dialer binding shim when `com.android.server.telecom.resources`
 * leaves `string/incall_default_class` at AOSP's default `com.android.incallui.InCallServiceImpl`.
 */
class InCallServiceImpl : AlphaInCallService()
