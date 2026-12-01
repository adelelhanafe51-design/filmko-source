package com.filmko.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.MutableStateFlow

/** 6 ضغطات: خانة كلمة سر فقط، من غير أي نص. */
object Rescue { val show = MutableStateFlow(false) }

@Composable
fun RescueDialog(onDismiss: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var pass by remember { mutableStateOf("") }
    var open by remember { mutableStateOf(false) }
    if (open) { EmergencyDialog(pre = true) { open = false; onDismiss() }; return }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        androidx.compose.material3.Surface(Modifier.fillMaxWidth(), color = C.BG, shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp)) {
            androidx.compose.material3.OutlinedTextField(
                value = pass, onValueChange = { pass = it },
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                singleLine = true,
                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Password,
                    imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = {
                    if (DbSwitch.emergencyOk(ctx, pass) == null) open = true else pass = ""
                })
            )
        }
    }
}
