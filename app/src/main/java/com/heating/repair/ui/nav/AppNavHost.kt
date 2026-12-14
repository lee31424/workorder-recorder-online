package com.heating.repair.ui.nav

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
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

@Composable
fun AppNavHost(
    sharedText: String?,
    clipboardText: String? = null,
    onClipboardConsumed: () -> Unit = {}
) {
    val navController = rememberNavController()
    val consumedSharedText = remember { arrayOfNulls<String>(1) }

    NavHost(navController = navController, startDestination = Routes.LIST) {

        composable(Routes.LIST) {
            TicketListScreen(
                onOpenTicket = { id -> navController.navigate(Routes.detail(id)) },
                onImport = { navController.navigate("import") },
                onSettings = { navController.navigate(Routes.SETTINGS) },
                onOpenTrash = { navController.navigate(Routes.TRASH) },
                onOpenStats = { navController.navigate(Routes.STATS) }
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
                onBack = { navController.popBackStack() },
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
                onBack = { navController.popBackStack() }
            )
        }

        composable(Routes.SETTINGS) {
            SettingsScreen(
                onBack = { navController.popBackStack() },
                onOpenCommunities = { navController.navigate(Routes.COMMUNITIES) },
                onOpenSync = { navController.navigate(Routes.SYNC) }
            )
        }

        composable(Routes.COMMUNITIES) {
            CommunitiesScreen(onBack = { navController.popBackStack() })
        }

        composable(Routes.TRASH) {
            TrashScreen(onBack = { navController.popBackStack() })
        }

        composable(Routes.STATS) {
            StatsScreen(
                onBack = { navController.popBackStack() },
                onOpenTicket = { id -> navController.navigate(Routes.detail(id)) }
            )
        }

        composable(Routes.SYNC) {
            SyncScreen(onBack = { navController.popBackStack() })
        }
    }

    // 从微信分享进来：直接跳到确认页
    LaunchedEffect(sharedText) {
        val text = sharedText
        if (!text.isNullOrBlank() && consumedSharedText[0] != text) {
            consumedSharedText[0] = text
            navController.navigate(Routes.importWithText(text))
        }
    }

    // 回到前台时剪贴板里出现「新的、像报修信息」的内容 → 弹确认页
    LaunchedEffect(clipboardText) {
        val text = clipboardText
        if (!text.isNullOrBlank()) {
            navController.navigate(Routes.importWithText(text))
            onClipboardConsumed()
        }
    }
}
