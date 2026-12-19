package com.esp32remote.app.data

/**
 * Chinese text for the error answers of the cloud.
 *
 * The cloud reports a failure as an English `description`, sometimes with a numeric
 * `error_code`. Neither the codes nor the wordings are published, so the codes seen so far
 * are looked up first and the wording of the description is recognised by keyword otherwise.
 * The result is null when the description is not understood; the caller then keeps the
 * original text.
 */
internal object CloudErrors {

    /** Error codes of the public cloud, as seen in its answers. */
    private val byCode = mapOf(
        "101006" to "这个邮箱已经注册过，请直接登录",
        "101009" to "邮箱或密码不正确",
        "101015" to "账号还没有完成验证，请先查收验证邮件",
    )

    private val TOO_SHORT = Regex("not long|too short|length|at least \\d+ characters")

    /** Chinese for the answer [code] with [description]; null when neither is understood. */
    fun text(code: String?, description: String?): String? {
        byCode[code]?.let { return it }
        val words = description?.lowercase()?.trim()?.replace(Regex("\\s+"), " ")?.ifEmpty { null } ?: return null
        return passwordPolicy(words) ?: fromWording(words)
    }

    /** "Password did not conform with policy: Password must have uppercase characters" and the like. */
    private fun passwordPolicy(d: String): String? {
        if (!d.has("password", "passphrase")) return null
        val problems = buildList {
            if (TOO_SHORT.containsMatchIn(d)) add("太短")
            if (d.has("upper")) add("缺少大写字母")
            if (d.has("lower")) add("缺少小写字母")
            if (d.has("numeric", "digit", "number")) add("缺少数字")
            if (d.has("symbol", "special", "punctuation")) add("缺少符号")
        }
        return if (problems.isEmpty()) null else "密码不符合要求：" + problems.joinToString("，")
    }

    private fun fromWording(d: String): String? = when {
        d.has("password") && d.has("incorrect", "invalid", "wrong", "not match", "mismatch") -> "邮箱或密码不正确"
        d.has("not confirmed", "not verified", "unverified", "unconfirmed", "pending verification") ->
            "账号还没有完成验证，请先查收验证邮件"
        d.has("already exist", "already registered", "already in use") -> "这个邮箱已经注册过，请直接登录"
        d.has("user", "email", "account") && d.has("not found", "does not exist", "doesn't exist", "unknown") ->
            "这个邮箱还没有注册，请先注册"
        d.has("email", "e-mail") && d.has("invalid", "not valid", "format", "malformed", "should be") -> "邮箱格式不正确"
        d.has("code", "verification", "otp") && d.has("invalid", "incorrect", "wrong", "mismatch", "expired", "again") ->
            "验证码不正确或已过期，请检查后重试，或者重新获取"
        d.has("attempt limit", "too many", "limit exceeded", "throttl", "try after", "try later") -> "操作太频繁，请过几分钟再试"
        d.has("token") && d.has("expired", "invalid") -> "登录已过期，请重新登录"
        else -> null
    }

    private fun String.has(vararg words: String): Boolean = words.any { contains(it) }
}
