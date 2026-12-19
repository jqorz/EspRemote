@file:OptIn(ExperimentalMaterial3Api::class)

package com.esp32remote.app.ui.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.esp32remote.app.R
import com.esp32remote.app.data.RainMakerApi

/** Email + password sign in, sign up with a mailed verification code, and password reset. */
@Composable
fun AuthScreen(
    api: RainMakerApi,
    onSignedIn: () -> Unit,
    viewModel: AuthViewModel = viewModel { AuthViewModel(api) },
) {
    val state by viewModel.ui.collectAsStateWithLifecycle()

    LaunchedEffect(viewModel) {
        viewModel.signedIn.collect { onSignedIn() }
    }

    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Text("ESP", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onPrimary)
            }
            Spacer(Modifier.height(12.dp))
            Text("ESP Remote", style = MaterialTheme.typography.headlineMedium)
            Text(
                "ESP RainMaker 远程控制",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(28.dp))

            when (state.mode) {
                AuthMode.SIGN_IN -> {
                    Heading("登录")
                    EmailField(state.email, viewModel::setEmail)
                    Spacer(Modifier.height(12.dp))
                    PasswordField("密码", state.password, viewModel::setPassword, onDone = viewModel::signIn)
                    FormFooter(state, "登录", viewModel::signIn)
                    TextButton(onClick = { viewModel.setMode(AuthMode.SIGN_UP) }) { Text("没有账号？注册") }
                    TextButton(onClick = viewModel::forgotPassword) { Text("忘记密码？") }
                }

                AuthMode.SIGN_UP -> {
                    Heading("注册")
                    EmailField(state.email, viewModel::setEmail)
                    Spacer(Modifier.height(12.dp))
                    PasswordField("密码（至少 8 位）", state.password, viewModel::setPassword, onDone = viewModel::signUp)
                    FormFooter(state, "注册", viewModel::signUp)
                    TextButton(onClick = { viewModel.setMode(AuthMode.SIGN_IN) }) { Text("返回登录") }
                }

                AuthMode.VERIFY -> {
                    Heading("输入验证码")
                    CodeField(state.code, viewModel::setCode, onDone = viewModel::verify)
                    FormFooter(state, "验证并登录", viewModel::verify)
                    TextButton(onClick = { viewModel.setMode(AuthMode.SIGN_IN) }) { Text("返回登录") }
                }

                AuthMode.RESET -> {
                    Heading("重置密码")
                    CodeField(state.code, viewModel::setCode)
                    Spacer(Modifier.height(12.dp))
                    PasswordField("新密码（至少 8 位）", state.newPassword, viewModel::setNewPassword, onDone = viewModel::resetPassword)
                    FormFooter(state, "重置密码", viewModel::resetPassword)
                    TextButton(onClick = { viewModel.setMode(AuthMode.SIGN_IN) }) { Text("返回登录") }
                }
            }
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleLarge,
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
    )
}

/** Submit button of a form, with the progress line and the messages below it. */
@Composable
private fun FormFooter(state: AuthUiState, button: String, onClick: () -> Unit) {
    Spacer(Modifier.height(20.dp))
    Button(onClick = onClick, enabled = state.canSubmit, modifier = Modifier.fillMaxWidth()) {
        Text(button)
    }
    if (state.busy) {
        Spacer(Modifier.height(8.dp))
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
    Message(state.notice, MaterialTheme.colorScheme.primary)
    Message(state.error, MaterialTheme.colorScheme.error)
}

@Composable
private fun Message(text: String?, color: Color) {
    if (text != null) {
        Text(
            text,
            color = color,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }
}

@Composable
private fun EmailField(value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text("邮箱") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun PasswordField(label: String, value: String, onChange: (String) -> Unit, onDone: () -> Unit) {
    var show by rememberSaveable { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        // A visible password is ordinary text, but the keyboard must not "correct" it.
        keyboardOptions = KeyboardOptions(
            keyboardType = if (show) KeyboardType.Text else KeyboardType.Password,
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        trailingIcon = {
            IconButton(onClick = { show = !show }) {
                Icon(
                    painterResource(if (show) R.drawable.ic_eye_off else R.drawable.ic_eye),
                    contentDescription = if (show) "隐藏密码" else "显示密码",
                )
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun CodeField(value: String, onChange: (String) -> Unit, onDone: () -> Unit = {}) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text("6 位验证码") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = Modifier.fillMaxWidth(),
    )
}
