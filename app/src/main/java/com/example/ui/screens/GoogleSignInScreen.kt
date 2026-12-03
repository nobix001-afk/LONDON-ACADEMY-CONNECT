package com.example.ui.screens

import androidx.compose.runtime.Composable

@Composable
fun GoogleSignInScreen(
    externalErrorMessage: String? = null,
    onClearExternalError: () -> Unit = {},
    onSignedIn: () -> Unit = {}
) {
    LoginScreen(
        externalErrorMessage = externalErrorMessage,
        onClearExternalError = onClearExternalError,
        onSignedIn = onSignedIn
    )
}
