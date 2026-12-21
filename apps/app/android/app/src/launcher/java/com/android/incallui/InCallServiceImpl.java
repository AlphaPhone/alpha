package com.android.incallui;

import ai.alphacompute.alphaphone.AlphaInCallService;

/**
 * Backward-compatible Telecom system-dialer binding shim.
 *
 * When {@code config_defaultDialer} names Alpha and {@code com.android.server.telecom.resources}
 * leaves {@code string/incall_default_class} at AOSP's default
 * {@code com.android.incallui.InCallServiceImpl}, Telecom's {@code InCallController} only binds a
 * service with this exact class name. Declared disabled in the manifest and enabled solely by
 * {@code AlphaTelephonyRoles} on admitted Alpha images alongside {@link AlphaInCallService}.
 */
public final class InCallServiceImpl extends AlphaInCallService {}
