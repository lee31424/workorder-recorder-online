package com.heating.repair.ui.nav

import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.lifecycle.Lifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.heating.repair.ui.detail.TicketDetailScreen
import com.heating.repair.ui.imports.TicketImportScreen
import com.heating.repair.ui.list.TicketListScreen
import com.heating.repair.ui.settings.CommunitiesScreen
import com.heating.repair.ui.settings.SettingsScreen
import com.heating.repair.ui.stats.StatsScreen
import com.heating.repair.ui.sync.SyncScreen
import com.heating.repair.ui.trash.TrashScreen

object Routes {
    const val LIST = "list"
    const val IMPORT = "import?text={text}"
    const val DETAIL = "detail/{id}"
    const val SETTINGS = "settings"
    const val COMMUNITIES = "communities"
    const val TRASH = "trash"
    const val STATS = "stats"
    const val SYNC = "sync"

    fun importWithText(text: String): String = "import?text=" + Uri.encode(text)
    fun detail(id: String): String = "detail/$id"
}

/** 标题栏返回箭头 / 放弃未保存弹窗的「放弃」在 350ms 内重复点击只生效一次，防连续点击多弹一层 */
private const val BACK_DEBOUNCE_MS = 350L

/** 连续点击进入同一页 / 双击卡片时防重复入栈 */
private const val NAVIGATE_DEBOUNCE_MS = 500L

@Composable
fun AppNavHost(
    sharedText: String?,
    clipboardText: String? = null,
    onClipboardConsumed: () -> Unit = {}
) {
    val navController = rememberNavController()
    val consumedSharedText = remember { arrayOfNulls<String>(1) }
    val keyboardController = LocalSoftwareKeyboardController.current
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val lastBackAt = remember { longArrayOf(0L) }
    val lastNavigateAt = remember { longArrayOf(0L) }
    val imeVisibleState = rememberUpdatedState(imeVisible)
    val keyboardState = rememberUpdatedState(keyboardController)

    // 所有二级页面标题栏返回箭头、未保存确认里的「放弃」都走这个入口：
    // 键盘打开时先收起键盘；转场中不响应；350ms 内重复调用只生效一次。
    // 用 remember 包住，避免每次重组产生新的 lambda 导致 NavHost 重建导航图 / 页面重组。
    val handleBack: () -> Unit = remember(navController) {
        {
            if (imeVisibleState.value) {
                keyboardState.value?.hide()
            } else {
                val now = SystemClock.elapsedRealtime()
                val resumed = navController.currentBackStackEntry?.lifecycle?.currentState == Lifecycle.State.RESUMED
                if (now - lastBackAt[0] >= BACK_DEBOUNCE_MS && resumed) {
                    lastBackAt[0] = now
                    navController.popBackStack()
                }
            }
        }
    }

    // 进入二级页面统一防重复导航（双击卡片 / 快速连点按钮不会重复入栈）
    val navigateOnce: (String) -> Unit = remember(navController) {
        { route ->
            val now = SystemClock.elapsedRealtime()
            if (now - lastNavigateAt[0] >= NAVIGATE_DEBOUNCE_MS) {
                lastNavigateAt[0] = now
                navController.navigate(route)
            }
        }
    }

    NavHost(
        navController = navController,
        startDestination = Routes.LIST,
        // 进入二级页面：从右侧轻微滑入 + 淡入；返回：反方向滑出 + 淡出（Material 3 的 shared axis 感觉，短时长）
        enterTransition = {
            fadeIn(animationSpec = tween(220)) +
                slideInHorizontally(animationSpec = tween(220)) { fullWidth -> fullWidth / 12 }
        },
        exitTransition = {
            fadeOut(animationSpec = tween(160)) +
                slideOutHorizontally(animationSpec = tween(220)) { fullWidth -> -fullWidth / 24 }
        },
        popEnterTransition = {
            fadeIn(animationSpec = tween(200)) +
                slideInHorizontally(animationSpec = tween(200)) { fullWidth -> -fullWidth / 24 }
        },
        popExitTransition = {
            fadeOut(animationSpec = tween(160)) +
                slideOutHorizontally(animationSpec = tween(220)) { fullWidth -> fullWidth / 12 }
        }
    ) {

        composable(Routes.LIST) {
            TicketListScreen(
                onOpenTicket = { id -> navigateOnce(Routes.detail(id)) },
                onImport = { navigateOnce("import") },
                onSettings = { navigateOnce(Routes.SETTINGS) },
                onOpenTrash = { navigateOnce(Routes.TRASH) },
                onOpenStats = { navigateOnce(Routes.STATS) }
            )
        }

        composable(
            route = Routes.IMPORT,
            arguments = listOf(
                navArgument("text") {
                    type = NavType.StringType
                    defaultValue = ""
                }
            )
        ) { entry ->
            TicketImportScreen(
                initialText = entry.arguments?.getString("text").orEmpty(),
                fromShare = !sharedText.isNullOrBlank(),
                onBack = handleBack,
                onSaved = {
                    navController.popBackStack(Routes.LIST, inclusive = false)
                }
            )
        }

        composable(
            route = Routes.DETAIL,
            arguments = listOf(navArgument("id") { type = NavType.StringType })
        ) { entry ->
            TicketDetailScreen(
                ticketId = entry.arguments?.getString("id").orEmpty(),
                onBack = handleBack
            )
        }

        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = handleBack,
                onOpenCommunities = { navigateOnce(Routes.COMMUNITIES) },
                onOpenSync = { navigateOnce(Routes.SYNC) }
            )
        }

        composable(Routes.COMMUNITIES) {
            CommunitiesScreen(onBack = handleBack)
        }

        composable(Routes.TRASH) {
            TrashScreen(onBack = handleBack)
        }

        composable(Routes.STATS) {
            StatsScreen(
                onBack = handleBack,
                onOpenTicket = { id -> navigateOnce(Routes.detail(id)) }
            )
        }

        composable(Routes.SYNC) {
            SyncScreen(onBack = handleBack)
        }
    }

    // 键盘打开时，系统返回键 / 全面屏返回手势先收起键盘，不返回上一页。
    // 放在 NavHost 之后注册，优先级高于 NavHost 自己的返回回调；页面各自的 BackHandler 在键盘可见时禁用。
    BackHandler(enabled = imeVisible) {
        keyboardController?.hide()
    }

    // 从微信分享进来：直接跳到确认页
    LaunchedEffect(sharedText) {
        val text = sharedText
        if (!text.isNullOrBlank() && consumedSharedText[0] != text) {
            consumedSharedText[0] = text
            navigateOnce(Routes.importWithText(text))
        }
    }

    // 回到前台时剪贴板里出现「新的、像报修信息」的内容 → 弹确认页
    LaunchedEffect(clipboardText) {
        val text = clipboardText
        if (!text.isNullOrBlank()) {
            navigateOnce(Routes.importWithText(text))
            onClipboardConsumed()
        }
    }
}
