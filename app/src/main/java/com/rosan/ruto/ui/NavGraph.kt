package com.rosan.ruto.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.rosan.ruto.dot.DotShareController
import com.rosan.ruto.ui.compose.ConversationListScreen
import com.rosan.ruto.ui.compose.ConversationScreen
import com.rosan.ruto.ui.compose.DotBridgeScreen
import com.rosan.ruto.ui.compose.GuideScreen
import com.rosan.ruto.ui.compose.HomeScreen
import com.rosan.ruto.ui.compose.LlmModelListScreen
import com.rosan.ruto.ui.compose.MultiTaskPreviewScreen
import com.rosan.ruto.ui.compose.ScreenListScreen
import com.rosan.ruto.ui.compose.SplashScreen

@Composable
fun NavGraph(openDot: Boolean = false, previewId: String? = null, consumeDotRequest: () -> Unit = {}) {
    val navController = rememberNavController()
    val insets = WindowInsets.safeContent

    NavHost(
        navController = navController,
        modifier = Modifier.fillMaxSize(),
        startDestination = Destinations.SPLASH
    ) {
        composable(Destinations.SPLASH) {
            SplashScreen(navController, insets.asPaddingValues())
        }
        composable(Destinations.GUIDE) {
            GuideScreen(navController, insets.asPaddingValues())
        }
        composable(Destinations.HOME) {
            HomeScreen(navController, insets)
        }
        composable(Destinations.SCREEN_LIST) {
            ScreenListScreen(navController, insets)
        }
        composable(Destinations.CONVERSATION_LIST) {
            ConversationListScreen(navController, insets)
        }
        composable("dot-bridge") {
            DotBridgeScreen(onClose = { navController.popBackStack() }) { id ->
                navController.navigate("${Destinations.MULTI_TASK_PREVIEW}/shared/$id") { launchSingleTop = true }
            }
        }
        composable(Destinations.LLM_MODEL_LIST) {
            LlmModelListScreen(navController, insets)
        }
        composable(
            route = "${Destinations.CONVERSATION}/{conversationId}",
            arguments = listOf(
                navArgument("conversationId") { type = NavType.LongType }
            )
        ) { backStackEntry ->
            val conversationId = backStackEntry.arguments?.getLong("conversationId") ?: 0
            ConversationScreen(navController, insets, conversationId)
        }
        composable("${Destinations.MULTI_TASK_PREVIEW}/shared/{id}") { entry ->
            val id = entry.arguments?.getString("id").orEmpty()
            MultiTaskPreviewScreen(emptyList(), previewId = id) {
                if (navController.currentBackStackEntry === entry) navController.popBackStack()
            }
        }
        composable(
            route = "${Destinations.MULTI_TASK_PREVIEW}/{displayIds}",
            arguments = listOf(
                navArgument("displayIds") { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val displayIds = backStackEntry.arguments?.getString("displayIds")?.split(",")
                ?.mapNotNull { it.toIntOrNull() } ?: emptyList()
            MultiTaskPreviewScreen(displayIds) { navController.popBackStack() }
        }
    }
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val route = navBackStackEntry?.destination?.route
    LaunchedEffect(openDot, previewId, route) {
        if (route == null || route == Destinations.SPLASH || route == Destinations.GUIDE) return@LaunchedEffect
        if (previewId != null) {
            consumeDotRequest()
            if (DotShareController.preview.value?.id == previewId) {
                navController.navigate("${Destinations.MULTI_TASK_PREVIEW}/shared/$previewId") { launchSingleTop = true }
            }
        } else if (openDot) {
            consumeDotRequest()
            if (route != "dot-bridge") navController.navigate("dot-bridge") { launchSingleTop = true }
        }
    }
    val lifecycleCurrentState by navBackStackEntry?.lifecycle?.currentStateAsState() ?: remember {
        mutableStateOf(Lifecycle.State.INITIALIZED)
    }

    if (lifecycleCurrentState != Lifecycle.State.RESUMED) {
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent()
                                .changes.forEach { it.consume() }
                        }
                    }
                }
        )
    }
}
