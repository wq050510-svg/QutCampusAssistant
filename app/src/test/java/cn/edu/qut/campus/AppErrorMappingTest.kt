package cn.edu.qut.campus

import cn.edu.qut.campus.data.error.AppError
import cn.edu.qut.campus.data.error.toAppError
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

class AppErrorMappingTest {

    @Test
    fun `maps typed IO and SSL exceptions accurately`() {
        assertTrue(UnknownHostException("jxgl.qut.edu.cn").toAppError() is AppError.Network)
        assertTrue(ConnectException("Connection refused").toAppError() is AppError.Network)
        assertTrue(SocketTimeoutException("Read timed out").toAppError() is AppError.Timeout)
        assertTrue(InterruptedIOException("timeout").toAppError() is AppError.Timeout)
        assertTrue(SSLHandshakeException("cert invalid").toAppError() is AppError.SecureConnection)
        assertTrue(SSLException("tls error").toAppError() is AppError.SecureConnection)
    }

    @Test
    fun `security errors take priority over credential keyword matching`() {
        val encryptFail = IllegalStateException("密码加密失败，为保护密码已中止登录")
        assertTrue(encryptFail.toAppError() is AppError.SecureConnection)

        val unsafeRedirect = IllegalStateException("登录跳转目标不是受信任的安全连接，为保护账号已中止登录")
        assertTrue(unsafeRedirect.toAppError() is AppError.SecureConnection)

        val noPubKey = IllegalStateException("未获取到登录加密公钥，请稍后重试")
        assertTrue(noPubKey.toAppError() is AppError.SecureConnection)
    }

    @Test
    fun `server data missing takes priority over session expired`() {
        val missing = IllegalStateException("教务系统未返回课表数据，可能接口已调整或登录已过期")
        assertTrue(missing.toAppError() is AppError.ServerDataMissing)

        val badFormat = IllegalStateException("成绩数据格式错误")
        assertTrue(badFormat.toAppError() is AppError.ServerDataMissing)
    }

    @Test
    fun `maps session expired, invalid credentials, and unknown fallback`() {
        assertTrue(IllegalStateException("课表获取失败，教务系统会话可能已过期").toAppError() is AppError.SessionExpired)
        assertTrue(Exception("HTTP 401 unauthorized").toAppError() is AppError.SessionExpired)
        assertTrue(Exception("登录失败，请检查学号与密码是否正确").toAppError() is AppError.InvalidCredentials)
        assertTrue(Exception("统一身份认证失败，请检查账号密码").toAppError() is AppError.InvalidCredentials)
        assertTrue(RuntimeException("unexpected internal error").toAppError() is AppError.Unknown)
        assertTrue((null as Throwable?).toAppError() is AppError.Unknown)
    }
}
