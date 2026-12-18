package io.manyu.reader

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.byValue
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType

// Unlike rememberTextFieldState, do not put credentials into saved instance state.
@Composable
internal fun rememberSecretInput() = remember { TextFieldState() }

internal fun TextFieldState.clearSecret() {
    clearText()
    undoState.clearHistory()
}

@Composable
internal fun SecretField(
    state: TextFieldState,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    maxLength: Int? = null,
    pin: Boolean = false,
    onDone: (() -> Unit)? = null,
) {
    val filter = remember(pin, maxLength) {
        when {
            pin -> InputTransformation.byValue { _, text -> text.filter { it in '0'..'9' }.take(4) }
            maxLength != null -> InputTransformation.byValue { _, text -> text.take(maxLength) }
            else -> null
        }
    }
    OutlinedSecureTextField(
        state = state,
        label = { Text(label) },
        modifier = modifier,
        enabled = enabled,
        inputTransformation = filter,
        textObfuscationMode = TextObfuscationMode.Hidden,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (pin) KeyboardType.NumberPassword else KeyboardType.Password,
            imeAction = if (pin || onDone != null) ImeAction.Done else ImeAction.Default,
            autoCorrectEnabled = false,
        ),
        onKeyboardAction = onDone?.let { submit -> KeyboardActionHandler { submit() } },
    )
}
