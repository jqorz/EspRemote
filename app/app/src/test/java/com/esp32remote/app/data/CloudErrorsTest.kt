package com.esp32remote.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CloudErrorsTest {

    @Test
    fun knownCodeWinsOverTheWording() {
        assertEquals("邮箱或密码不正确", CloudErrors.text("101009", "Incorrect user name or password"))
        assertEquals("这个邮箱已经注册过，请直接登录", CloudErrors.text("101006", null))
        assertEquals("账号还没有完成验证，请先查收验证邮件", CloudErrors.text("101015", "anything"))
    }

    @Test
    fun nothingToWorkWith() {
        assertNull(CloudErrors.text(null, null))
        assertNull(CloudErrors.text("999999", "   "))
        assertNull(CloudErrors.text("999999", "Something odd happened"))
    }

    @Test
    fun credentialsAndAccountState() {
        assertEquals("邮箱或密码不正确", CloudErrors.text(null, "Incorrect user name or password"))
        assertEquals("账号还没有完成验证，请先查收验证邮件", CloudErrors.text(null, "User is not confirmed."))
        assertEquals("这个邮箱已经注册过，请直接登录", CloudErrors.text(null, "User already exists"))
        assertEquals("这个邮箱还没有注册，请先注册", CloudErrors.text(null, "User does not exist."))
        assertEquals("邮箱格式不正确", CloudErrors.text(null, "Username should be an email"))
        assertEquals("邮箱格式不正确", CloudErrors.text(null, "Invalid email address format."))
    }

    @Test
    fun codesAndLimits() {
        assertEquals(
            "验证码不正确或已过期，请检查后重试，或者重新获取",
            CloudErrors.text(null, "Invalid verification code provided, please try again."),
        )
        assertEquals("操作太频繁，请过几分钟再试", CloudErrors.text(null, "Attempt limit exceeded, please try after some time."))
        assertEquals("登录已过期，请重新登录", CloudErrors.text(null, "The refresh token has expired"))
    }

    @Test
    fun passwordPolicy() {
        assertEquals("密码不符合要求：太短", CloudErrors.text(null, "Password not long enough"))
        assertEquals(
            "密码不符合要求：缺少大写字母",
            CloudErrors.text(null, "Password did not conform with policy: Password must have uppercase characters"),
        )
        assertEquals(
            "密码不符合要求：缺少大写字母，缺少数字",
            CloudErrors.text(null, "Password must contain at least one uppercase letter and one number"),
        )
        assertEquals("密码不符合要求：缺少小写字母，缺少符号", CloudErrors.text(null, "Password must be 8 characters with lower case and symbols"))
        // A password problem whose details are not understood is left to the caller.
        assertNull(CloudErrors.text(null, "Password rejected by the server"))
    }

    @Test
    fun wordingIsCaseInsensitive() {
        assertEquals("邮箱或密码不正确", CloudErrors.text("101999", "INCORRECT   User Name or\nPassword"))
    }
}
