package com.personal.folio.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material.icons.outlined.RssFeed
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.personal.folio.ui.components.EditorialHairline
import com.personal.folio.ui.screens.ArticleDetailScreen
import com.personal.folio.ui.screens.BriefingScreen
import com.personal.folio.ui.screens.FeedScreen
import com.personal.folio.ui.screens.SettingsScreen
import com.personal.folio.ui.screens.SourcesScreen
import com.personal.folio.ui.theme.FolioEditorialTheme
import com.personal.folio.ui.theme.FolioTheme
import com.personal.folio.ui.viewmodel.AppViewModel
import com.personal.folio.ui.viewmodel.FeedFilter

enum class FolioTab(
    val route: String,
    val label: String,
    val icon: ImageVector
) {
    BRIEFING("tab_briefing", "简报", Icons.Outlined.Newspaper),
    FEED("tab_feed", "信息流", Icons.Outlined.DynamicFeed),
    SOURCES("tab_sources", "订阅源", Icons.Outlined.RssFeed),
    SETTINGS("tab_settings", "设置", Icons.Outlined.Tune)
}

@Composable
fun FolioApp(
    appViewModel: AppViewModel = hiltViewModel()
) {
    val prefs by appViewModel.preferences.collectAsStateWithLifecycle()
    val systemInDark = isSystemInDarkTheme()
    val effectiveThemeMode = prefs.resolveEffectiveThemeMode(systemInDark)

    FolioEditorialTheme(
        themeMode = effectiveThemeMode,
        fontSizeSp = prefs.fontSizeSp
    ) {
        val navController = rememberNavController()
        val colors = FolioTheme.colors
        val backStackEntry by navController.currentBackStackEntryAsState()
        val currentRoute = backStackEntry?.destination?.route
        val isTopLevelTab = FolioTab.entries.any { it.route == currentRoute }
        var feedTabReselectTick by remember { mutableIntStateOf(0) }
        var pendingFeedFilter by remember { mutableStateOf<FeedFilter?>(null) }

        fun navigateTab(tab: FolioTab) {
            if (currentRoute == tab.route) {
                if (tab == FolioTab.FEED) {
                    feedTabReselectTick += 1
                }
                return
            }
            navController.navigate(tab.route) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }

        Scaffold(
            containerColor = colors.background,
            bottomBar = {
                if (isTopLevelTab) {
                    Column {
                        EditorialHairline()
                        NavigationBar(
                            containerColor = colors.background,
                            tonalElevation = 0.dp
                        ) {
                            FolioTab.entries.forEach { tab ->
                                val selected = currentRoute == tab.route
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { navigateTab(tab) },
                                    modifier = Modifier.testTag("nav_${tab.name}"),
                                    icon = {
                                        Icon(
                                            imageVector = tab.icon,
                                            contentDescription = tab.label
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = tab.label,
                                            fontFamily = FontFamily.SansSerif,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            fontSize = 11.5.sp
                                        )
                                    },
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = colors.accent,
                                        selectedTextColor = colors.accent,
                                        unselectedIconColor = colors.textMuted,
                                        unselectedTextColor = colors.textMuted,
                                        indicatorColor = colors.accent.copy(alpha = 0.12f)
                                    )
                                )
                            }
                        }
                    }
                }
            }
        ) { innerPadding ->
            NavHost(
                navController = navController,
                startDestination = FolioTab.BRIEFING.route,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                enterTransition = { EnterTransition.None },
                exitTransition = { ExitTransition.None },
                popEnterTransition = { EnterTransition.None },
                popExitTransition = { ExitTransition.None }
            ) {
                composable(FolioTab.BRIEFING.route) {
                    BriefingScreen(
                        onOpenArticle = { id -> navController.navigate("article/$id") }
                    )
                }
                composable(FolioTab.FEED.route) {
                    FeedScreen(
                        onOpenArticle = { id -> navController.navigate("article/$id") },
                        onNavigateToSources = { navigateTab(FolioTab.SOURCES) },
                        tabReselectTick = feedTabReselectTick,
                        pendingFilter = pendingFeedFilter,
                        onPendingFilterConsumed = { pendingFeedFilter = null }
                    )
                }
                composable(FolioTab.SOURCES.route) {
                    SourcesScreen(
                        onOpenFeedArticles = { feedId, feedTitle ->
                            pendingFeedFilter = FeedFilter.Source(feedId, feedTitle)
                            navigateTab(FolioTab.FEED)
                        }
                    )
                }
                composable(FolioTab.SETTINGS.route) {
                    SettingsScreen()
                }
                composable(
                    route = "article/{articleId}",
                    arguments = listOf(navArgument("articleId") { type = NavType.LongType }),
                    enterTransition = {
                        slideInHorizontally(
                            animationSpec = tween(durationMillis = 220, easing = FastOutSlowInEasing),
                            initialOffsetX = { it }
                        )
                    },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = {
                        slideOutHorizontally(
                            animationSpec = tween(durationMillis = 200, easing = FastOutSlowInEasing),
                            targetOffsetX = { it }
                        )
                    }
                ) { entry ->
                    val articleId = entry.arguments?.getLong("articleId") ?: return@composable
                    ArticleDetailScreen(
                        articleId = articleId,
                        onBack = { navController.popBackStack() }
                    )
                }
            }
        }
    }
}
