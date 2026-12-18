package com.aimbuddy.ui.license

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aimbuddy.R
import com.aimbuddy.license.LicenseError
import com.aimbuddy.license.LicensePlan
import com.aimbuddy.license.LicenseStatus
import com.aimbuddy.license.LicenseVerifier
import com.aimbuddy.ui.components.PillButton
import com.aimbuddy.ui.components.screenPadding
import com.aimbuddy.ui.theme.AppTheme
import com.aimbuddy.ui.theme.Space
import java.text.DateFormat
import java.util.Date

/**
 * The activation gate: shown instead of the app while no license or trial is active, and opened
 * from Settings while one is active so another key can extend it.
 */
@Composable
fun ActivationScreen(
    status: LicenseStatus,
    canDismiss: Boolean,
    onActivate: (String) -> LicenseError?,
    onStartTrial: () -> LicenseError?,
    onDone: () -> Unit,
) {
    val palette = AppTheme.palette
    val clipboard = LocalClipboardManager.current
    // While a license is active this screen was opened from Settings, so Back returns to the app.
    BackHandler(enabled = canDismiss, onBack = onDone)
    var keyInput by rememberSaveable { mutableStateOf("") }
    var keyError by remember { mutableStateOf<LicenseError?>(null) }
    var trialError by remember { mutableStateOf<LicenseError?>(null) }

    val gradient = if (palette.isDark) {
        listOf(Color(0xFF24103F), Color(0xFF12081F), palette.background)
    } else {
        listOf(Color(0xFFE9DDFF), Color(0xFFF6F2FC), palette.background)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(gradient))
            .padding(screenPadding()),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(84.dp)
                    .clip(RoundedCornerShape(26.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF8B5CF6), Color(0xFF4C1D95)))),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "K",
                    style = MaterialTheme.typography.displayLarge,
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                )
            }
            Spacer(Modifier.height(Space.l))
            Text(
                text = "KERNOX",
                style = MaterialTheme.typography.headlineLarge,
                color = palette.text,
                letterSpacing = 6.sp,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(Space.s))
            Text(
                text = stringResource(if (status.active) R.string.license_active_title else R.string.license_title),
                style = MaterialTheme.typography.titleLarge,
                color = palette.accent,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Space.xs))
            Text(
                text = stringResource(if (status.active) R.string.license_active_subtitle else R.string.license_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textDim,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Space.l))

            // Scrolls sideways on narrow phones so all four plan badges stay readable.
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
            ) {
                LicensePlan.entries.forEach { plan -> PlanChip(plan.label) }
            }
            Spacer(Modifier.height(Space.xl))

            if (status.active) {
                ActiveCard(status)
                Spacer(Modifier.height(Space.l))
                Text(
                    text = stringResource(R.string.license_add_key),
                    style = MaterialTheme.typography.titleMedium,
                    color = palette.text,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(Space.s))
            } else if (status.trialUsed) {
                Text(
                    text = stringResource(R.string.license_trial_used),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.warning,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(Space.l))
            }

            OutlinedTextField(
                value = keyInput,
                onValueChange = {
                    keyInput = it
                    keyError = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.license_key_label)) },
                placeholder = { Text("KX1.XXXX.XXXX") },
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 0.4.sp,
                ),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii,
                ),
                isError = keyError != null,
                minLines = 2,
                maxLines = 4,
            )
            if (keyError != null) {
                Spacer(Modifier.height(Space.xs))
                Text(
                    text = errorText(keyError!!),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.danger,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(Space.s))
            PillButton(
                text = stringResource(R.string.license_paste_button),
                onClick = {
                    val pasted = clipboard.getText()?.text.orEmpty()
                    val cleaned = LicenseVerifier.cleanInput(pasted)
                    if (cleaned.isNotEmpty()) {
                        keyInput = cleaned
                        keyError = null
                    } else {
                        keyError = LicenseError.EMPTY
                    }
                },
                container = palette.raised,
                content = palette.text,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(Space.xs))
            Text(
                text = stringResource(R.string.license_paste_hint),
                style = MaterialTheme.typography.bodySmall,
                color = palette.textDim,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(Space.m))
            PillButton(
                text = stringResource(if (status.active) R.string.license_add_key_button else R.string.license_activate),
                onClick = {
                    val error = onActivate(keyInput)
                    if (error == null) {
                        keyInput = ""
                        keyError = null
                        onDone()
                    } else {
                        keyError = error
                    }
                },
                enabled = keyInput.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            )

            if (!status.active && !status.trialUsed) {
                Spacer(Modifier.height(Space.m))
                PillButton(
                    text = stringResource(R.string.license_trial_button),
                    onClick = {
                        val error = onStartTrial()
                        trialError = error
                    },
                    container = palette.raised,
                    content = palette.text,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (trialError != null) {
                    Spacer(Modifier.height(Space.xs))
                    Text(
                        text = errorText(trialError!!),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.danger,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(Space.s))
                Text(
                    text = stringResource(R.string.license_trial_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textDim,
                    textAlign = TextAlign.Center,
                )
            }

            if (canDismiss) {
                Spacer(Modifier.height(Space.l))
                PillButton(
                    text = stringResource(R.string.license_back),
                    onClick = onDone,
                    container = palette.raised,
                    content = palette.text,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(Space.xl))
            Text(
                text = stringResource(R.string.about_based_on),
                style = MaterialTheme.typography.bodySmall,
                color = palette.textDim,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PlanChip(label: String) {
    val palette = AppTheme.palette
    Box(
        modifier = Modifier
            .clip(MaterialTheme.shapes.extraLarge)
            .background(palette.accent.copy(alpha = if (palette.isDark) 0.18f else 0.12f))
            .padding(horizontal = Space.m, vertical = Space.xs),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = palette.accent,
        )
    }
}

@Composable
private fun ActiveCard(status: LicenseStatus) {
    val palette = AppTheme.palette
    val plan = status.plan ?: return
    val expires = remember(status.expiresAtMillis) {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(status.expiresAtMillis))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(palette.surface)
            .padding(Space.l),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Text(
            text = plan.label,
            style = MaterialTheme.typography.titleMedium,
            color = palette.accent,
        )
        if (status.isLifetime) {
            Text(
                text = stringResource(R.string.license_lifetime_detail),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.text,
            )
            Text(
                text = stringResource(R.string.license_never_expires),
                style = MaterialTheme.typography.bodySmall,
                color = palette.textDim,
            )
        } else {
            Text(
                text = stringResource(R.string.license_active_detail, expires),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.text,
            )
            Text(
                text = stringResource(R.string.license_days_left, status.daysLeft()),
                style = MaterialTheme.typography.bodySmall,
                color = palette.textDim,
            )
        }
    }
}

@Composable
private fun errorText(error: LicenseError): String = stringResource(
    when (error) {
        LicenseError.EMPTY -> R.string.license_error_empty
        LicenseError.MALFORMED,
        LicenseError.UNSUPPORTED_VERSION,
        LicenseError.UNKNOWN_PLAN -> R.string.license_error_invalid
        LicenseError.BAD_SIGNATURE -> R.string.license_error_signature
        LicenseError.INCOMPLETE -> R.string.license_error_incomplete
        LicenseError.KEY_EXPIRED -> R.string.license_error_expired
        LicenseError.TRIAL_USED -> R.string.license_error_trial_used
    }
)
