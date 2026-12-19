package com.esp32remote.app.ui.auth

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.esp32remote.app.data.RainMakerApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONException

/** What the sign in screen is currently asking for. */
enum class AuthMode { SIGN_IN, SIGN_UP, VERIFY, RESET }

data class AuthUiState(
    val mode: AuthMode = AuthMode.SIGN_IN,
    val email: String = "",
    val password: String = "",
    /** Verification code from the mail, for VERIFY and RESET. */
    val code: String = "",
    /** Replacement password, for RESET. */
    val newPassword: String = "",
    val busy: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
) {
    val emailValid: Boolean get() = email.trim().contains('@') && email.trim().contains('.')
    val canSubmit: Boolean
        get() = !busy && when (mode) {
            AuthMode.SIGN_IN -> emailValid && password.isNotEmpty()
            AuthMode.SIGN_UP -> emailValid && password.length >= 8
            AuthMode.VERIFY -> code.length == CODE_LENGTH
            AuthMode.RESET -> code.length == CODE_LENGTH && newPassword.length >= 8
        }
}

/** Length of the verification codes the RainMaker cloud mails. */
private const val CODE_LENGTH = 6

class AuthViewModel(private val api: RainMakerApi) : ViewModel() {

    private val _ui = MutableStateFlow(AuthUiState())
    val ui: StateFlow<AuthUiState> = _ui.asStateFlow()

    /** Emitted once the user is signed in. */
    private val _signedIn = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val signedIn: SharedFlow<Unit> = _signedIn

    /** Password typed during sign up; reused to sign in as soon as the account is verified. */
    private var pendingPassword = ""

    fun setMode(mode: AuthMode) = _ui.update { it.copy(mode = mode, error = null, notice = null) }

    fun setEmail(value: String) = _ui.update { it.copy(email = value, error = null, notice = null) }

    fun setPassword(value: String) = _ui.update { it.copy(password = value, error = null, notice = null) }

    fun setCode(value: String) = _ui.update {
        it.copy(code = value.filter { c -> c.isDigit() }.take(CODE_LENGTH), error = null, notice = null)
    }

    fun setNewPassword(value: String) = _ui.update { it.copy(newPassword = value, error = null, notice = null) }

    fun dismissNotice() = _ui.update { it.copy(notice = null) }

    fun signIn() {
        launch {
            api.login(ui.value.email, ui.value.password)
            _signedIn.tryEmit(Unit)
        }
    }

    /** Creates the account and asks for the verification code. */
    fun signUp() {
        launch {
            val state = ui.value
            api.signUp(state.email, state.password)
            pendingPassword = state.password
            _ui.update { it.copy(mode = AuthMode.VERIFY, code = "", notice = "验证码已发送到 ${it.email.trim()}") }
        }
    }

    /** Confirms the account with the code and signs in right away. */
    fun verify() {
        launch {
            api.confirmSignUp(ui.value.email, ui.value.code)
            api.login(ui.value.email, pendingPassword)
            _signedIn.tryEmit(Unit)
        }
    }

    /** Asks the cloud to mail a code for a forgotten password and switches to the reset form. */
    fun forgotPassword() {
        launch {
            api.forgotPassword(ui.value.email)
            _ui.update {
                it.copy(mode = AuthMode.RESET, code = "", newPassword = "", notice = "验证码已发送到 ${it.email.trim()}")
            }
        }
    }

    fun resetPassword() {
        launch {
            api.resetPassword(ui.value.email, ui.value.code, ui.value.newPassword)
            _ui.update {
                it.copy(mode = AuthMode.SIGN_IN, password = "", code = "", newPassword = "", notice = "密码已重置，请用新密码登录")
            }
        }
    }

    private fun launch(action: suspend () -> Unit) {
        if (_ui.value.busy) return
        _ui.update { it.copy(busy = true, error = null, notice = null) }
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(error = describe(e)) }
            } finally {
                _ui.update { it.copy(busy = false) }
            }
        }
    }

    private fun describe(e: Exception): String = when (e) {
        is JSONException -> "云端返回的数据不完整，请重试"
        else -> e.message ?: "操作失败，请重试"
    }
}
