package com.ytmkmp.auth

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

@Composable
expect fun WebAuthDialog(
    onAuthSuccess: (AuthSession) -> Unit,
    onDismiss: () -> Unit,
)

@Composable
fun FallbackCookieInputCard(
    statusHint: String? = null,
    onAuthSuccess: (AuthSession) -> Unit,
    onBackToWebView: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    var rawInput by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth().padding(16.dp),
    ) {
        Column(
            modifier = Modifier
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = "Dán Cookie dự phòng",
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = statusHint
                    ?: "Dán chuỗi cookie (SAPISID, SID, HSID, SSID, APISID, __Secure-3PAPISID) hoặc toàn bộ Request Headers từ music.youtube.com.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = rawInput,
                onValueChange = {
                    rawInput = it
                    errorText = null
                },
                label = { Text("Cookie / Headers") },
                placeholder = { Text("SAPISID=...; __Secure-3PAPISID=...; SID=...") },
                minLines = 5,
                maxLines = 8,
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth(),
            )
            if (errorText != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = errorText!!,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (onBackToWebView != null) {
                    OutlinedButton(
                        onClick = onBackToWebView,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text("Mở WebView")
                    }
                }
                Spacer(modifier = Modifier.weight(1f))
                OutlinedButton(
                    onClick = onDismiss,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text("Đóng")
                }
                Button(
                    shape = RoundedCornerShape(6.dp),
                    onClick = {
                        val parsed = parseCookieInput(rawInput)
                        if (parsed == null) {
                            errorText = "Không tìm thấy SAPISID / __Secure-3PAPISID hợp lệ trong cookie."
                        } else {
                            onAuthSuccess(parsed)
                        }
                    },
                ) {
                    Text("Lưu Cookie")
                }
            }
        }
    }
}
