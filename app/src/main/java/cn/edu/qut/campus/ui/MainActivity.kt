package cn.edu.qut.campus.ui

import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.edu.qut.campus.QutApplication
import cn.edu.qut.campus.R
import cn.edu.qut.campus.ui.screens.LoginScreen
import cn.edu.qut.campus.ui.screens.MainScreen
import cn.edu.qut.campus.ui.theme.QutCampusAssistantTheme

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        // 应用内选了深色（或跟随系统且系统为深色）时先套用深色窗口主题，
        // 避免「系统浅色 + 应用内深色」这一组合下启动首帧闪白
        val initialDarkModeOption = QutApplication.instance.preferences.darkModeOption
        val systemInNight = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val initialIsDark = initialDarkModeOption == 2 || (initialDarkModeOption == 0 && systemInNight)
        if (initialIsDark) {
            setTheme(R.style.Theme_QutCampusAssistant_Dark)
        }

        super.onCreate(savedInstanceState)
        applyEdgeToEdgeForTheme(initialIsDark)

        setContent {
            val app = QutApplication.instance
            val repository = remember { app.repository }
            val darkModeOption by app.preferences.darkModeFlow.collectAsStateWithLifecycle()
            val systemInDark = isSystemInDarkTheme()
            val isDark = when (darkModeOption) {
                1 -> false
                2 -> true
                else -> systemInDark
            }

            // 主题切换时实时同步状态栏与导航栏图标明暗对比度
            DisposableEffect(isDark) {
                applyEdgeToEdgeForTheme(isDark)
                onDispose {}
            }

            QutCampusAssistantTheme(darkTheme = isDark) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    var isLoggedIn by rememberSaveable {
                        mutableStateOf(app.preferences.isLoggedIn)
                    }
                    var sessionVersion by rememberSaveable {
                        mutableIntStateOf(0)
                    }

                    if (isLoggedIn) {
                        key(sessionVersion) {
                            MainScreen(
                                repository = repository,
                                onLogout = {
                                    // 退出登录时彻底销毁当前会话的 ViewModel，防止多账号切换时残留旧数据/同步状态
                                    viewModelStore.clear()
                                    sessionVersion++
                                    isLoggedIn = false
                                }
                            )
                        }
                    } else {
                        LoginScreen(
                            repository = repository,
                            onLoginSuccess = { isLoggedIn = true }
                        )
                    }
                }
            }
        }
    }

    private fun applyEdgeToEdgeForTheme(isDark: Boolean) {
        val barStyle = if (isDark) {
            SystemBarStyle.dark(Color.TRANSPARENT)
        } else {
            SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        }
        enableEdgeToEdge(
            statusBarStyle = barStyle,
            navigationBarStyle = barStyle
        )
    }
}
